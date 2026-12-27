#!/usr/bin/env python3
"""
Kashif Shield — Open Public Databases Harvester & Autonomous Local AI Filter Engine.

Aggregates legitimate public internet directories (OpenStreetMap Overpass API,
curated official hotlines, and user-provided authorized CSV/JSON/SQLite datasets),
applies an autonomous local AI cleaning/classification/deduplication/time-decay filter,
and emits:
  1) output/filtered_master_dataset.json  (for Cloudflare D1 Admin Upload)
  2) output/kashif_seed.db                (compact SQLite offline seed DB for Android APK)
"""

import csv
import json
import math
import os
import re
import sqlite3
import time
import urllib.parse
import urllib.request
from dataclasses import dataclass, asdict
from pathlib import Path
from typing import Dict, List, Optional, Tuple

BASE_DIR = Path(__file__).resolve().parent
INPUT_DIR = BASE_DIR / "input_datasets"
OUTPUT_DIR = BASE_DIR / "output"
SEED_HOTLINES = BASE_DIR / "seed_egypt_arab_hotlines.json"

# Arabic diacritics and normalization maps
ARABIC_DIACRITICS = re.compile(r"[\u0617-\u061A\u064B-\u0652\u0640]")
NON_PRINTABLE = re.compile(r"[\x00-\x1f\x7f-\x9f]+")
MULTI_SPACE = re.compile(r"\s+")

# Junk / low-signal contact labels to reject or downgrade
JUNK_PATTERNS = [
    re.compile(r"^[\d\W_]+$"),
    re.compile(r"^(رقم|تليفون|موبايل|هاتف|غير معروف|مجهول|unknown|no name|test|aaa+|xxx+)$", re.I),
    re.compile(r"(شرموط|عرص|خو[لأ]|متناك|وسخ|زباله|حرامي|كلب|حيوان|fuck|shit|bitch|asshole)", re.I),
]

# Semantic classification weights (Arabic + English)
CATEGORY_KEYWORDS: Dict[str, List[str]] = {
    "emergency": ["نجده", "اسعاف", "مطافي", "حمايه مدنيه", "مرور", "طوارئ", "شرطه", "مباحث", "police", "ambulance", "emergency", "fire"],
    "bank": ["بنك", "مصرف", "انستاباي", "فوري", "فاليو", "تامين", "تمويل", "قرض", "bank", "instapay", "fawry", "cib", "qnb", "hsbc", "nbe", "atm", "credit"],
    "medical": ["صيدليه", "صيدليات", "مستشفي", "عياده", "دكتور", "معمل", "تحاليل", "اشعه", "طب", "اسنان", "pharmacy", "hospital", "clinic", "doctor", "lab", "medical", "dental"],
    "delivery": ["شحن", "توصيل", "مندوب", "ارامكس", "بوسطه", "دي اتش ال", "فيديكس", "بريد", "delivery", "courier", "aramex", "bosta", "dhl", "fedex", "express", "shipping"],
    "telecom": ["فودافون", "اورنج", "اتصالات", "المصريه للاتصالات", "زين", "موبايلي", "vodafone", "orange", "etisalat", "telecom", "stc", "zain", "we care"],
    "government": ["وزاره", "محافظه", "حكوم", "شكاوي", "حمايه المستهلك", "كهرباء", "مياه", "غاز", "تنظيم الاتصالات", "بريد", "ministry", "government", "ntra", "authority"],
    "scam": ["نصاب", "احتيال", "نصب", "منتحل", "محتال", "حظر", "سبام", "ازعاج", "scam", "fraud", "spam", "phishing", "fake bank"],
    "business": ["مطعم", "كافيه", "فندق", "شركه", "محل", "سوبر ماركت", "مول", "اجهزه", "عقارات", "طيران", "restaurant", "cafe", "hotel", "company", "store", "shop", "market", "mall", "group"],
}

EGYPT_CARRIER_PREFIXES = {
    "+2010": ("فودافون مصر", "Vodafone Egypt"),
    "+2011": ("إي آند (اتصالات) مصر", "e& Egypt"),
    "+2012": ("أورنج مصر", "Orange Egypt"),
    "+2015": ("المصرية للاتصالات WE", "WE Egypt"),
}

EGYPT_LANDLINE_AREAS = {
    "+202": "القاهرة والجيزة",
    "+203": "الإسكندرية",
    "+2040": "الغربية",
    "+2045": "البحيرة",
    "+2046": "مطروح",
    "+2047": "كفر الشيخ",
    "+2048": "المنوفية",
    "+2050": "الدقهلية",
    "+2055": "الشرقية",
    "+2057": "دمياط",
    "+2062": "السويس",
    "+2064": "الإسماعيلية",
    "+2065": "البحر الأحمر",
    "+2066": "بورسعيد",
    "+2068": "شمال سيناء",
    "+2069": "جنوب سيناء",
    "+2082": "بني سويف",
    "+2084": "الفيوم",
    "+2086": "المنيا",
    "+2088": "أسيوط",
    "+2092": "الوادي الجديد",
    "+2093": "سوهاج",
    "+2095": "الأقصر",
    "+2096": "قنا",
    "+2097": "أسوان",
}


def normalize_arabic(text: str) -> str:
    if not text:
        return ""
    s = ARABIC_DIACRITICS.sub("", text)
    s = s.replace("أ", "ا").replace("إ", "ا").replace("آ", "ا")
    s = s.replace("ة", "ه").replace("ى", "ي")
    return s.lower().strip()


def clean_display_name(name: str) -> str:
    if not name:
        return ""
    s = NON_PRINTABLE.sub(" ", str(name)).strip()
    s = MULTI_SPACE.sub(" ", s)
    # Strip trailing/leading decorative punctuation
    s = s.strip(" -_|•*~.,;:/\\")
    return s[:96]


def is_junk_or_profane(name: str) -> bool:
    if not name or len(name.strip()) < 2:
        return True
    norm = normalize_arabic(name)
    for pat in JUNK_PATTERNS:
        if pat.search(norm):
            return True
    return False


def normalize_phone(raw: str, default_country: str = "EG") -> Optional[Tuple[str, str]]:
    """Normalize raw phone into E.164 or official short-code hotline. Returns (normalized_phone, country)."""
    if not raw:
        return None
    # Keep first number if multiple separated by ; / ,
    primary = re.split(r"[;/,]", str(raw))[0].strip()
    # Convert Arabic-Indic digits to ASCII
    arabic_digits = str.maketrans("٠١٢٣٤٥٦٧٨٩۰۱۲۳۴۵۶۷۸۹", "01234567890123456789")
    primary = primary.translate(arabic_digits)
    cleaned = re.sub(r"[^\d+]", "", primary)
    if not cleaned:
        return None

    # Official short codes / hotlines (3 to 6 digits)
    digits_only = cleaned.lstrip("+")
    if 3 <= len(digits_only) <= 6:
        if cleaned.startswith("+"):
            return (cleaned, infer_country_from_e164(cleaned))
        return (f"{default_country}:{digits_only}" if default_country != "EG" else digits_only, default_country)

    if cleaned.startswith("00"):
        cleaned = "+" + cleaned[2:]

    if cleaned.startswith("+"):
        if len(cleaned) < 7 or len(cleaned) > 16:
            return None
        country = infer_country_from_e164(cleaned)
        return (cleaned, country)

    # Local number handling by default country
    if default_country == "EG":
        if digits_only.startswith("20") and len(digits_only) >= 10:
            return ("+" + digits_only, "EG")
        if digits_only.startswith("0") and len(digits_only) in (9, 10, 11):
            return ("+20" + digits_only[1:], "EG")
        if digits_only.startswith(("10", "11", "12", "15")) and len(digits_only) == 10:
            return ("+20" + digits_only, "EG")
    elif default_country == "SA":
        if digits_only.startswith("966"):
            return ("+" + digits_only, "SA")
        if digits_only.startswith("0") and len(digits_only) in (9, 10):
            return ("+966" + digits_only[1:], "SA")
    elif default_country == "AE":
        if digits_only.startswith("971"):
            return ("+" + digits_only, "AE")
        if digits_only.startswith("0") and len(digits_only) in (9, 10):
            return ("+971" + digits_only[1:], "AE")

    if len(digits_only) >= 8:
        return ("+" + digits_only, infer_country_from_e164("+" + digits_only))
    return None


def infer_country_from_e164(e164: str) -> str:
    prefix_map = [
        ("+20", "EG"), ("+966", "SA"), ("+971", "AE"), ("+965", "KW"),
        ("+962", "JO"), ("+974", "QA"), ("+973", "BH"), ("+968", "OM"),
        ("+961", "LB"), ("+964", "IQ"), ("+212", "MA"), ("+213", "DZ"),
        ("+216", "TN"), ("+218", "LY"), ("+249", "SD"), ("+1", "US"),
        ("+44", "GB"),
    ]
    for pref, cc in prefix_map:
        if e164.startswith(pref):
            return cc
    return "INTL"


def infer_carrier_and_city(phone: str, existing_city: str = "") -> Tuple[str, str]:
    carrier = ""
    city = existing_city
    for pref, (ar_c, _) in EGYPT_CARRIER_PREFIXES.items():
        if phone.startswith(pref):
            carrier = ar_c
            if not city:
                city = "مصر"
            break
    if not carrier and phone.startswith("+20"):
        for pref, area in EGYPT_LANDLINE_AREAS.items():
            if phone.startswith(pref):
                carrier = "أرضي - المصرية للاتصالات"
                if not city:
                    city = area
                break
    return carrier, city


def classify_category_ai(name_ar: str, name_en: str, hint_category: str = "") -> Tuple[str, int]:
    """Autonomous Local AI semantic classifier + scam anomaly scorer."""
    if hint_category in CATEGORY_KEYWORDS:
        base_cat = hint_category
    else:
        combined = normalize_arabic(f"{name_ar} {name_en}")
        best_cat = "business"
        best_hits = 0
        for cat, kws in CATEGORY_KEYWORDS.items():
            hits = sum(1 for kw in kws if kw in combined)
            if hits > best_hits:
                best_hits = hits
                best_cat = cat
        base_cat = best_cat if best_hits > 0 else "personal"

    spam_score = 90 if base_cat == "scam" else 0
    return base_cat, spam_score


def detect_impersonation_anomaly(phone: str, category: str, verified: bool) -> int:
    """AI anomaly detector: personal mobile numbers claiming to be banks are high scam risk!"""
    if verified:
        return 0
    if category == "bank" and phone.startswith(("+2010", "+2011", "+2012", "+2015")):
        return 85
    return 0


@dataclass
class FilteredRecord:
    phone: str
    country: str
    name_ar: str
    name_en: str
    category: str
    carrier: str
    city: str
    address: str
    website: str
    email: str
    verified: bool
    trust_score: float
    spam_score: int
    source: str
    tags: List[str]
    updated_at: int


class LocalAiDatabaseFilter:
    """
    Autonomous Local AI Filter that merges records from multiple internet & local databases,
    resolves naming conflicts using Time-Decay Weighted Consensus, filters profanity/junk,
    deduplicates entries, and flags bank-impersonation anomalies.
    """

    def __init__(self, decay_lambda: float = 0.002):
        self.decay_lambda = decay_lambda
        self.buckets: Dict[str, List[dict]] = {}
        self.stats = {
            "raw_ingested": 0,
            "rejected_invalid_phone": 0,
            "rejected_junk_or_profane": 0,
            "merged_duplicates": 0,
            "impersonation_flagged": 0,
            "final_clean_records": 0,
        }

    def ingest_raw(self, raw: dict, default_country: str = "EG"):
        self.stats["raw_ingested"] += 1
        norm_res = normalize_phone(raw.get("phone", ""), raw.get("country") or default_country)
        if not norm_res:
            self.stats["rejected_invalid_phone"] += 1
            return

        phone, country = norm_res
        name_ar = clean_display_name(raw.get("name_ar") or raw.get("name") or "")
        name_en = clean_display_name(raw.get("name_en") or "")

        if is_junk_or_profane(name_ar) and is_junk_or_profane(name_en):
            self.stats["rejected_junk_or_profane"] += 1
            return

        if not name_ar:
            name_ar = name_en
        if not name_en:
            name_en = name_ar

        raw_copy = {
            "phone": phone,
            "country": country,
            "name_ar": name_ar,
            "name_en": name_en,
            "category": raw.get("category", ""),
            "city": clean_display_name(raw.get("city", "")),
            "address": clean_display_name(raw.get("address", "")),
            "website": str(raw.get("website", "")).strip()[:160],
            "email": str(raw.get("email", "")).strip()[:120],
            "verified": bool(raw.get("verified", False)),
            "trust_score": float(raw.get("trust_score", 0.7)),
            "spam_score": int(raw.get("spam_score", 0)),
            "source": str(raw.get("source", "open_public")),
            "timestamp": int(raw.get("timestamp", time.time())),
        }

        if phone in self.buckets:
            self.stats["merged_duplicates"] += 1
        self.buckets.setdefault(phone, []).append(raw_copy)

    def resolve_all(self) -> List[FilteredRecord]:
        now = int(time.time())
        results: List[FilteredRecord] = []

        for phone, candidates in self.buckets.items():
            # Time-Decay Weighted Consensus: Score = sum(w_i * R_i * exp(-lambda * age_days))
            name_scores: Dict[str, float] = {}
            best_candidate = candidates[0]
            best_cand_weight = -1.0
            all_tags = set()
            max_spam = 0
            verified = False

            for c in candidates:
                age_days = max(0.0, (now - c["timestamp"]) / 86400.0)
                source_weight = 2.0 if c["verified"] else 1.0
                weight = source_weight * c["trust_score"] * math.exp(-self.decay_lambda * age_days)
                key = normalize_arabic(c["name_ar"])
                name_scores[key] = name_scores.get(key, 0.0) + weight
                if weight > best_cand_weight:
                    best_cand_weight = weight
                    best_candidate = c
                if c["name_ar"]:
                    all_tags.add(c["name_ar"])
                if c["name_en"] and c["name_en"] != c["name_ar"]:
                    all_tags.add(c["name_en"])
                max_spam = max(max_spam, c["spam_score"])
                verified = verified or c["verified"]

            category, ai_spam = classify_category_ai(
                best_candidate["name_ar"], best_candidate["name_en"], best_candidate["category"]
            )
            anomaly_spam = detect_impersonation_anomaly(phone, category, verified)
            if anomaly_spam > 0:
                self.stats["impersonation_flagged"] += 1

            final_spam = min(100, max(max_spam, ai_spam, anomaly_spam))
            if anomaly_spam >= 80:
                category = "scam"

            carrier, city = infer_carrier_and_city(phone, best_candidate["city"])

            results.append(
                FilteredRecord(
                    phone=phone,
                    country=best_candidate["country"],
                    name_ar=best_candidate["name_ar"],
                    name_en=best_candidate["name_en"],
                    category=category,
                    carrier=carrier,
                    city=city,
                    address=best_candidate["address"],
                    website=best_candidate["website"],
                    email=best_candidate["email"],
                    verified=verified,
                    trust_score=round(min(1.0, best_candidate["trust_score"]), 3),
                    spam_score=final_spam,
                    source=best_candidate["source"],
                    tags=sorted(list(all_tags))[:8],
                    updated_at=now,
                )
            )

        self.stats["final_clean_records"] = len(results)
        return sorted(results, key=lambda r: (not r.verified, r.phone))


def fetch_osm_public_businesses(area_iso: str, limit: int = 350) -> List[dict]:
    """
    Fetches 100% public commercial business phone numbers (hospitals, pharmacies, banks,
    restaurants, hotels, shops) from OpenStreetMap Overpass API (ODbL open data).
    Gracefully returns [] if network is unavailable or rate-limited.
    """
    query = f"""
    [out:json][timeout:18];
    area["ISO3166-1"="{area_iso}"][admin_level=2]->.searchArea;
    (
      node["phone"]["name"](area.searchArea);
      node["contact:phone"]["name"](area.searchArea);
    );
    out body {limit};
    """
    url = "https://overpass-api.de/api/interpreter"
    data = urllib.parse.urlencode({"data": query}).encode("utf-8")
    req = urllib.request.Request(
        url,
        data=data,
        headers={"User-Agent": "KashifShield-OpenDataHarvester/1.0 (+https://kashifshield.pages.dev)"},
    )
    try:
        with urllib.request.urlopen(req, timeout=20) as resp:
            payload = json.loads(resp.read().decode("utf-8"))
        records = []
        for el in payload.get("elements", []):
            tags = el.get("tags", {})
            phone = tags.get("phone") or tags.get("contact:phone")
            name_ar = tags.get("name:ar") or tags.get("name") or ""
            name_en = tags.get("name:en") or tags.get("name") or ""
            amenity = tags.get("amenity") or tags.get("shop") or tags.get("tourism") or ""
            cat_hint = ""
            if amenity in ("pharmacy", "hospital", "clinic", "doctors", "dentist"):
                cat_hint = "medical"
            elif amenity in ("bank", "atm"):
                cat_hint = "bank"
            elif amenity in ("police", "fire_station"):
                cat_hint = "emergency"
            elif amenity in ("post_office",):
                cat_hint = "delivery"
            elif amenity:
                cat_hint = "business"

            city = tags.get("addr:city") or tags.get("addr:state") or ""
            street = tags.get("addr:street") or ""
            records.append(
                {
                    "phone": phone,
                    "country": area_iso,
                    "name_ar": name_ar,
                    "name_en": name_en,
                    "category": cat_hint,
                    "city": city,
                    "address": street,
                    "website": tags.get("website") or tags.get("contact:website") or "",
                    "email": tags.get("email") or tags.get("contact:email") or "",
                    "verified": False,
                    "trust_score": 0.85,
                    "source": f"osm_public_{area_iso.lower()}",
                }
            )
        return records
    except Exception as exc:
        print(f"[OSM Harvester] Skipping {area_iso} (offline or rate-limited): {exc}")
        return []


def load_local_input_datasets(ai_filter: LocalAiDatabaseFilter):
    """Ingest any authorized CSV/JSON/SQLite datasets placed in data-pipeline/input_datasets/."""
    INPUT_DIR.mkdir(parents=True, exist_ok=True)
    for fpath in sorted(INPUT_DIR.iterdir()):
        if fpath.suffix.lower() == ".json":
            try:
                rows = json.loads(fpath.read_text(encoding="utf-8"))
                if isinstance(rows, list):
                    for r in rows:
                        if isinstance(r, dict):
                            r.setdefault("source", f"local_json_{fpath.stem}")
                            ai_filter.ingest_raw(r)
            except Exception as e:
                print(f"[Input JSON] Failed {fpath.name}: {e}")
        elif fpath.suffix.lower() == ".csv":
            try:
                with fpath.open("r", encoding="utf-8-sig", newline="") as f:
                    reader = csv.DictReader(f)
                    for row in reader:
                        row.setdefault("source", f"local_csv_{fpath.stem}")
                        ai_filter.ingest_raw(row)
            except Exception as e:
                print(f"[Input CSV] Failed {fpath.name}: {e}")


def export_sqlite_seed(records: List[FilteredRecord], db_path: Path):
    """Generates the ultra-compact indexed SQLite DB embedded inside Android assets/."""
    if db_path.exists():
        db_path.unlink()
    conn = sqlite3.connect(str(db_path))
    cur = conn.cursor()
    cur.execute(
        """
        CREATE TABLE seed_callers (
            phone TEXT PRIMARY KEY,
            country TEXT NOT NULL,
            name_ar TEXT NOT NULL,
            name_en TEXT NOT NULL,
            category TEXT NOT NULL,
            carrier TEXT NOT NULL,
            city TEXT NOT NULL,
            address TEXT NOT NULL,
            website TEXT NOT NULL,
            email TEXT NOT NULL,
            verified INTEGER NOT NULL,
            trust_score REAL NOT NULL,
            spam_score INTEGER NOT NULL,
            source TEXT NOT NULL,
            tags_json TEXT NOT NULL,
            updated_at INTEGER NOT NULL
        )
        """
    )
    cur.execute("CREATE INDEX idx_seed_category ON seed_callers(category)")
    cur.execute("CREATE INDEX idx_seed_spam ON seed_callers(spam_score)")

    cur.executemany(
        """
        INSERT OR REPLACE INTO seed_callers VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)
        """,
        [
            (
                r.phone, r.country, r.name_ar, r.name_en, r.category,
                r.carrier, r.city, r.address, r.website, r.email,
                1 if r.verified else 0, r.trust_score, r.spam_score,
                r.source, json.dumps(r.tags, ensure_ascii=False), r.updated_at,
            )
            for r in records
        ],
    )
    conn.commit()
    cur.execute("VACUUM")
    conn.close()


def main():
    OUTPUT_DIR.mkdir(parents=True, exist_ok=True)
    ai_filter = LocalAiDatabaseFilter()

    # 1) Curated verified Egypt & Arab public hotlines/banks/hospitals
    if SEED_HOTLINES.exists():
        hotlines = json.loads(SEED_HOTLINES.read_text(encoding="utf-8"))
        for row in hotlines:
            ai_filter.ingest_raw(row, default_country=row.get("country", "EG"))
        print(f"[Seed] Loaded {len(hotlines)} verified Egypt/Arab official public records.")

    # 2) OpenStreetMap public directories (Egypt, KSA, UAE)
    if os.environ.get("SKIP_OSM_LIVE", "0") != "1":
        for iso in ("EG", "SA", "AE"):
            osm_rows = fetch_osm_public_businesses(iso, limit=250)
            print(f"[OSM {iso}] Harvested {len(osm_rows)} public directory records.")
            for row in osm_rows:
                ai_filter.ingest_raw(row, default_country=iso)

    # 3) Any user-supplied authorized datasets in input_datasets/
    load_local_input_datasets(ai_filter)

    # 4) Run Autonomous Local AI Filter
    clean_records = ai_filter.resolve_all()
    print("[Autonomous Local AI Filter Stats]", json.dumps(ai_filter.stats, indent=2))

    # 5) Export JSON (for Cloudflare D1 upload) + compact SQLite DB (for Android offline assets)
    json_out = OUTPUT_DIR / "filtered_master_dataset.json"
    json_out.write_text(
        json.dumps([asdict(r) for r in clean_records], ensure_ascii=False, indent=2),
        encoding="utf-8",
    )
    db_out = OUTPUT_DIR / "kashif_seed.db"
    export_sqlite_seed(clean_records, db_out)
    print(f"[Output] Wrote {len(clean_records)} clean records to:\n  - {json_out}\n  - {db_out} ({db_out.stat().st_size} bytes)")


if __name__ == "__main__":
    main()
