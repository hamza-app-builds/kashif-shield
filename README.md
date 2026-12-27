# 🛡️ كاشف شيلد — Kashif Shield v2.0.0

منظومة متكاملة **مجانية التشغيل بالكامل على Cloudflare (\$0)** تجمع بين:
1. **تطبيق أندرويد كامل متكامل v2.0.0 (`android-app/`)**:
   - **كاشف المتصل الأوفلاين/السحابي (`CallScreeningService`) + 108 سجل رسمي لمصر والوطن العربي أوفلاين من أول ثانية** + سجل مكالماتك الحقيقي (`CallLog`) مدمجاً معه **أيقونة النوتس 📝** وزر واتساب ومشاركة الملخص.
   - **محرك تسجيل المكالمات ثنائي الطرف المقاوم للصمت وتسجيل الطرف الواحد (`AudioSignalDspEngine` + `SmartCallRecorder` + `OemRecorderWatcher`)**:
     - التقاط خام 16kHz PCM مباشر بصيغة WAV جاهزة لنماذج `Whisper.cpp` و `Sherpa-ONNX`.
     - **تعطيل إلغاء الصدى (`AcousticEchoCanceler`)** الذي كان يمسح صوت المتصل الآخر، مع **مضخّم تكيّفي `+18 dB AGC`** للصوت المنخفض للطرف الثاني.
     - **كشف الصمت اللحظي كل 200ms والتبديل التلقائي لمصدر الصوت** خلال 2.5 ثانية وحفظ أفضل مصدر لنوع هاتفك + **معالج معايرة الصوت** + **مراقب مسجل النظام المدمج لسامسونج وشاومي وأوبو (OEM Sync)** + وضع **Zero-Audio** لحذف الصوت فوراً بعد التلخيص.
   - **مدير نماذج الذكاء الاصطناعي المحلية (`OnDeviceAiModelManager`)**: يكتشف رام هاتفك ويختار الفئة المناسبة (`Lite` / `Whisper عربي` / `Qwen 1B GGUF`) مجاناً 100%.
   - **كاشف المحتالين بالذكاء الاصطناعي (4 طبقات) + فخ الـ OTP اللحظي**.
   - **درع الحماية العائلية (`FamilyGuardianForegroundService`)**: يعمل في الخلفية حتى والشاشة مقفولة بإنذار طوارئ فوري وزر **قطع المكالمة وحظر النصاب عن بُعد (`TelecomManager.endCall()`)** + الدرع التلقائي لكبار السن.
   - **محاسب المصاريف ومنظم الـ SMS أوفلاين**: مسح رسائل آخر 30 يوم من صندوقك الوارد + **رسم بياني تفاعلي للدخل والمصاريف (`FinanceChartView`)** + **قفل البصمة (`BiometricPrompt`)**.
   - **الفلتر الآلي المحلي بالذكاء الاصطناعي لقواعد البيانات الخارجية** + **التحديث الذاتي (OTA)** خارج جوجل بلاي.
2. **خادم Cloudflare Workers + D1 + KV + R2 (`backend/`)**: مجاني بالكامل مع **مصادقة الأجهزة (`HMAC-SHA256`)**، **Rate Limiting** ضد سحب البيانات، و**بوت تيليجرام الفيروسي المجاني (`/api/v1/telegram/webhook`)**.
3. **متجر Cloudflare Pages الرسمي + لوحة رفع قواعد البيانات (`storefront/`)**.
4. **محرك تجميع البيانات المفتوحة والفلتر المحلي (`data-pipeline/`)**.

---

## هيكل المشروع

```text
kashif-shield/
├── android-app/          # كود الأندرويد الكامل + build_apk.sh + ملف الـ APK الموقّع
├── backend/              # Cloudflare Workers + D1 + KV + R2 API + اختبارات آلية
├── storefront/public/    # موقع متجر Cloudflare Pages + لوحة رفع قواعد البيانات
└── data-pipeline/        # محرك جمع البيانات المفتوحة وتوليد kashif_seed.db
```

---

## خطوات النشر المجاني 100% على Cloudflare (5 دقائق)

### 1) نشر الـ Backend (Cloudflare Workers + D1 + KV + R2)
```bash
cd backend
npx wrangler login
npx wrangler d1 create kashif-shield-db
npx wrangler kv namespace create LOOKUP_CACHE
npx wrangler r2 bucket create kashif-shield-assets
```
ضع معرّف `database_id` و `kv id` في `backend/wrangler.toml` ثم نفّذ:
```bash
npx wrangler d1 execute kashif-shield-db --remote --file=./migrations/0001_schema.sql
npx wrangler d1 execute kashif-shield-db --remote --file=./migrations/0002_moderation_and_push.sql
npx wrangler secret put ADMIN_TOKEN
npx wrangler secret put JWT_SECRET
npx wrangler deploy
```

### 2) نشر متجرك الرسمي على Cloudflare Pages
```bash
npx wrangler pages deploy storefront/public --project-name=kashif-shield-store
```
> ملف التطبيق الموقّع موجود وجاهز مباشرة داخل: `storefront/public/releases/kashif-shield-v1.0.0.apk`

### 3) تجميع بيانات مفتوحة إضافية من OpenStreetMap (اختياري عند توفر إنترنت)
```bash
cd data-pipeline
python3 harvest_and_filter.py
```
ثم ارفع الملف الناتج `data-pipeline/output/filtered_master_dataset.json` مباشرة من **تبويب لوحة قواعد البيانات** في متجرك ليتم تعميمه تلقائياً على جميع الهواتف!

### 4) إعادة بناء وتوقيع الـ APK بعد أي تعديل
```bash
cd android-app
./build_apk.sh
```

---

## منشور جاهز للإطلاق الفيروسي على فيسبوك وتيليجرام

> 🛡️ **لأول مرة — تطبيق واحد مجاني 100% يغنيك عن تروكولر + جيت كونتاكت + مسجل المكالمات + منظم الرسائل (وبذكاء اصطناعي محلي شغال بدون نت!)**
>
> ✅ **كاشف متصل فوري** بالاسم والشبكة والمحافظة + يعمل أوفلاين من أول يوم.
> ✅ **اعرف الناس مسمياك إيه على تليفوناتهم** + مين بحث عن رقمك + **الوضع الشبح**.
> ✅ **أيقونة نوتس 📝 بجوار كل اسم:** الذكاء الاصطناعي المحلي يلخص مكالماتك، يستخرج أي رقم تليفون أو سعر أو ميعاد اتقال، ويحفظهولك بجوار الاسم عشان تفتكره لما يتصل بيك تاني!
> ✅ **فخ الـ OTP وكاشف المحتالين:** لو وصلك كود بنكي أثناء مكالمة مع رقم غريب يطلعلك إنذار أحمر فوري!
> ✅ **درع الحماية العائلية:** اربط موبايل والدك أو والدتك، وأي محاولة نصب تجيلهم يجيلك إنذار فوري مع زرار **تقفل بيه المكالمة وتحظر النصاب عن بُعد في ثانية!**
> ✅ **محاسب مصاريفك التلقائي:** يحسب مصاريف فودافون كاش وإنستاباي والبنوك محلياً على جهازك فقط.
>
> ⬇️ التحميل المباشر المجاني من متجرنا الرسمي على Cloudflare: `[ضع رابط متجرك هنا]`
