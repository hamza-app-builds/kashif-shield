/**
 * Kashif Shield v2.6.0 — Interactive Zero-Cost Telegram Bot (runs natively on Cloudflare Workers!)
 * Commands:
 *   • Send any phone number        -> Instant Caller ID, carrier, city, scam risk & first 2 tags
 *   • /search <الاسم أو المدينة>    -> Search directory by business name, city, or category
 *   • /report <الرقم> <السبب>       -> Report a scam/spam number immediately
 *   • /business <الرقم> | <الاسم> | <المدينة> -> Submit business for Admin verification
 *   • /myname <الرقم> | <اسمك>     -> Register your own caller display name
 *   • /unlist <الرقم>              -> Hide/remove your number (privacy right)
 */

import {
  cleanDisplayName,
  inferCarrierAndCity,
  inferCountry,
  isJunkOrProfane,
  normalizePhone,
} from './aiFilter.js';

function nowSec() {
  return Math.floor(Date.now() / 1000);
}

function makeId(prefix) {
  const bytes = new Uint8Array(6);
  crypto.getRandomValues(bytes);
  return `${prefix}_${Array.from(bytes, (b) => b.toString(16).padStart(2, '0')).join('')}`;
}

export async function handleTelegramWebhook(request, env) {
  const update = await request.json();
  const msg = update?.message;
  if (!msg || !msg.chat?.id) {
    return { ok: true, ignored: true };
  }

  const chatId = msg.chat.id;
  const senderTag = `tg:${msg.from?.id || chatId}`;
  const text = String(msg.text || '').trim();
  const storeUrl = env.STOREFRONT_URL || 'https://kashif-shield-store.pages.dev';
  const botShareText = encodeURIComponent('🛡️ جرب كاشف شيلد مجاناً: اكشف هوية المتصل، احمِ أهلك بدرع العائلة، والذكاء الاصطناعي يلخص مكالماتك! ' + storeUrl);

  let replyText = '';
  const inlineButtons = [
    [{ text: '⬇️ تحميل كاشف شيلد v2.8.0 مجاناً (APK)', url: storeUrl }],
    [{ text: '📤 شارك البوت والتطبيق مع أصحابك', url: `https://t.me/share/url?url=${encodeURIComponent(storeUrl)}&text=${botShareText}` }],
  ];

  const defaultCountry = env.DEFAULT_COUNTRY || 'EG';

  // Zero-Cost Telegram Native SIM Verification: msg.contact where user_id === from.id
  if (msg.contact && msg.contact.phone_number) {
    if (msg.from?.id && msg.contact.user_id && String(msg.contact.user_id) !== String(msg.from.id)) {
      replyText = '❌ مرفوض — يجب مشاركة رقم هاتفك الشخصي أنت فقط من زر «مشاركة رقمي للتحقق».';
    } else {
      const norm = normalizePhone(msg.contact.phone_number, defaultCountry);
      if (!norm) {
        replyText = '❌ تعذر قراءة رقم الهاتف — حاول مرة أخرى.';
      } else {
        const now = nowSec();
        await env.DB.prepare(
          `INSERT INTO phone_accounts (phone, primary_device_id, telegram_chat_id, telegram_user_id, verified_at, updated_at)
           VALUES (?, 'telegram_linked', ?, ?, ?, ?)
           ON CONFLICT(phone) DO UPDATE SET
             telegram_chat_id = excluded.telegram_chat_id,
             telegram_user_id = excluded.telegram_user_id,
             updated_at = excluded.updated_at`
        )
          .bind(norm.phone, String(chatId), String(msg.from?.id || chatId), now, now)
          .run();
        replyText = `✅ تم ربط وتوثيق رقمك \`${norm.phone}\` بنجاح!\nيمكنك الآن طلب كود OTP من داخل تطبيق كاشف شيلد وسيصلك فوراً هنا مجاناً.`;
      }
    }
  } else if (text === '/start' || text === '/help' || text === '/verify') {
    replyText = [
      '🛡️ *أهلاً بك في بوت كاشف شيلد v2.8.0 — Kashif Shield*',
      '',
      '*الأوامر المتاحة الآن مجاناً:*',
      '1️⃣ أرسل أي *رقم هاتف* مباشرة (مثل `19623` أو `010xxxxxxxx`) لكشف الهوية والتسميات وتحذير النصب.',
      '2️⃣ `/search صيدلية` — البحث بالاسم أو المدينة أو التصنيف.',
      '3️⃣ `/report 010xxxxxxxx نصاب بنك` — الإبلاغ الفوري عن رقم احتيال أو إزعاج.',
      '4️⃣ `/business 010xxxxxxxx | اسم النشاط | القاهرة` — إضافة نشاطك التجاري للمراجعة والتوثيق.',
      '5️⃣ `/myname 010xxxxxxxx | اسمك الصحيح` — تسجيل اسمك الرسمي (بعد توثيق رقمك).',
      '6️⃣ `/unlist 010xxxxxxxx` — إخفاء رقمك وحماية خصوصيتك.',
      '7️⃣ `/verify` — شارك جهة اتصالك لتوثيق ملكية رقمك واستلام أكواد OTP مجاناً 100%.',
      '',
      '🔥 حمّل تطبيق الأندرويد لفتح *جميع التسميات + نوتس AI للمكالمات + درع العائلة + نغمات الإنذار المخصصة*!',
    ].join('\n');
  } else if (text.startsWith('/search ')) {
    const q = cleanDisplayName(text.slice(8));
    const like = `%${q}%`;
    const res = await env.DB.prepare(
      `SELECT phone, name_ar, category, city, verified, spam_score
       FROM phone_records
       WHERE unlisted = 0 AND (name_ar LIKE ? OR name_en LIKE ? OR city LIKE ? OR category LIKE ?)
       ORDER BY verified DESC, trust_score DESC LIMIT 8`
    )
      .bind(like, like, like, like)
      .all();
    const rows = res.results || [];
    if (rows.length === 0) {
      replyText = `🔍 لم يتم العثور على نتائج مطابقة لـ *«${q}»*.\nيمكنك إضافته عبر: \`/business الرقم | الاسم | المدينة\``;
    } else {
      replyText = `🔍 *نتائج البحث عن «${q}»:*\n\n` + rows.map((r) =>
        `• *${r.name_ar}* ${r.verified ? '✅' : ''}\n  📱 \`${r.phone}\` • ${r.city || 'مصر'} (${r.category})`
      ).join('\n');
    }
  } else if (text.startsWith('/report ')) {
    const parts = text.slice(8).trim().split(/\s+/);
    const norm = normalizePhone(parts[0], defaultCountry);
    const reason = cleanDisplayName(parts.slice(1).join(' ') || 'بلاغ احتيال/إزعاج عبر تيليجرام');
    if (!norm) {
      replyText = '❌ الصيغة الصحيحة: `/report 010xxxxxxxx سبب البلاغ`';
    } else {
      const now = nowSec();
      const { carrier, city } = inferCarrierAndCity(norm.phone);
      const existing = await env.DB.prepare(`SELECT * FROM phone_records WHERE phone = ?`).bind(norm.phone).first();
      if (existing) {
        const newSpam = Math.min(100, Math.max(existing.spam_score || 0, 60) + 15);
        await env.DB.prepare(`UPDATE phone_records SET spam_score = ?, report_count = report_count + 1, category = CASE WHEN verified = 1 THEN category ELSE 'scam' END, updated_at = ? WHERE phone = ?`)
          .bind(newSpam, now, norm.phone).run();
      } else {
        await env.DB.prepare(
          `INSERT INTO phone_records (phone, country, name_ar, name_en, category, carrier, city, verified, trust_score, spam_score, report_count, dataset_id, updated_at)
           VALUES (?, ?, ?, ?, 'scam', ?, ?, 0, 0.7, 75, 1, 'telegram_report', ?)`
        ).bind(norm.phone, norm.country, `تحذير: ${reason}`, reason, carrier, city, now).run();
      }
      await env.DB.prepare(
        `INSERT INTO moderation_submissions (id, submission_type, phone, name_ar, category, notes, submitted_by, source_channel, status, created_at)
         VALUES (?, 'scam_review', ?, ?, 'scam', ?, ?, 'telegram', 'pending', ?)`
      ).bind(makeId('sub'), norm.phone, reason, reason, senderTag, now).run();
      if (env.LOOKUP_CACHE) await env.LOOKUP_CACHE.delete(`lookup:${norm.phone}`);
      replyText = `✅ تم تسجيل بلاغك ضد \`${norm.phone}\` وإضافته لقائمة المراجعة والحماية الفورية. شكراً لمساهمتك في حماية المجتمع! 🛡️`;
    }
  } else if (text.startsWith('/business ')) {
    const segs = text.slice(10).split('|').map((s) => cleanDisplayName(s));
    const norm = normalizePhone(segs[0], defaultCountry);
    const bizName = segs[1] || '';
    const bizCity = segs[2] || 'مصر';
    if (!norm || isJunkOrProfane(bizName)) {
      replyText = '❌ الصيغة الصحيحة:\n`/business 010xxxxxxxx | اسم الشركة أو المحل | القاهرة`';
    } else {
      const subId = makeId('biz');
      await env.DB.prepare(
        `INSERT INTO moderation_submissions (id, submission_type, phone, name_ar, name_en, category, city, submitted_by, source_channel, status, created_at)
         VALUES (?, 'business', ?, ?, ?, 'business', ?, ?, 'telegram', 'pending', ?)`
      ).bind(subId, norm.phone, bizName, bizName, bizCity, senderTag, nowSec()).run();
      replyText = `✅ تم إرسال نشاطك التجاري *«${bizName}»* (\`${norm.phone}\`) بنجاح!\n📋 رقم الطلب: \`${subId}\` — سيظهر موثقاً للجميع فور مراجعته في لوحة الإدارة.`;
    }
  } else if (text.startsWith('/myname ')) {
    const segs = text.slice(8).split('|').map((s) => cleanDisplayName(s));
    const norm = normalizePhone(segs[0], defaultCountry);
    const myName = segs[1] || '';
    if (!norm || isJunkOrProfane(myName)) {
      replyText = '❌ الصيغة الصحيحة:\n`/myname 010xxxxxxxx | اسمك الصحيح`';
    } else {
      const verifiedOwner = await env.DB.prepare(
        `SELECT telegram_user_id FROM phone_accounts WHERE phone = ?`
      ).bind(norm.phone).first();
      const tgUid = String(msg.from?.id || chatId);
      if (!verifiedOwner || verifiedOwner.telegram_user_id !== tgUid) {
        replyText = `🔐 لحماية خصوصيتك، يجب توثيق ملكية الرقم \`${norm.phone}\` أولاً بمشاركة جهة اتصالك مع البوت (/verify) قبل تعديل الاسم.`;
      } else {
        const { carrier, city } = inferCarrierAndCity(norm.phone);
        await env.DB.prepare(
          `INSERT INTO phone_records (phone, country, name_ar, name_en, category, carrier, city, verified, trust_score, spam_score, unlisted, dataset_id, updated_at)
           VALUES (?, ?, ?, ?, 'personal', ?, ?, 0, 0.9, 0, 0, 'telegram_self', ?)
           ON CONFLICT(phone) DO UPDATE SET name_ar = excluded.name_ar, name_en = excluded.name_en, unlisted = 0, updated_at = excluded.updated_at`
        ).bind(norm.phone, norm.country, myName, myName, carrier, city, nowSec()).run();
        if (env.LOOKUP_CACHE) await env.LOOKUP_CACHE.delete(`lookup:${norm.phone}`);
        replyText = `✅ تم تسجيل اسمك *«${myName}»* للرقم \`${norm.phone}\` بنجاح!`;
      }
    }
  } else if (text.startsWith('/unlist ')) {
    const norm = normalizePhone(text.slice(8).trim(), defaultCountry);
    if (!norm) {
      replyText = '❌ الصيغة الصحيحة: `/unlist 010xxxxxxxx`';
    } else {
      const now = nowSec();
      const verifiedOwner = await env.DB.prepare(
        `SELECT telegram_user_id FROM phone_accounts WHERE phone = ?`
      ).bind(norm.phone).first();
      const tgUid = String(msg.from?.id || chatId);
      if (verifiedOwner && verifiedOwner.telegram_user_id === tgUid) {
        await env.DB.prepare(
          `INSERT INTO phone_records (phone, country, unlisted, dataset_id, updated_at)
           VALUES (?, ?, 1, 'telegram_unlist', ?)
           ON CONFLICT(phone) DO UPDATE SET unlisted = 1, updated_at = excluded.updated_at`
        ).bind(norm.phone, norm.country, now).run();
        await env.DB.prepare(
          `INSERT INTO moderation_submissions (id, submission_type, phone, notes, submitted_by, source_channel, status, reviewed_at, created_at)
           VALUES (?, 'removal', ?, 'طلب إخفاء رقم موثّق عبر تيليجرام', ?, 'telegram', 'approved', ?, ?)`
        ).bind(makeId('rem'), norm.phone, senderTag, now, now).run();
        if (env.LOOKUP_CACHE) await env.LOOKUP_CACHE.delete(`lookup:${norm.phone}`);
        replyText = `🔒 تم إخفاء الرقم \`${norm.phone}\` من نتائج البحث فوراً احتراماً لخصوصيتك.`;
      } else {
        const reqId = makeId('rem');
        await env.DB.prepare(
          `INSERT INTO moderation_submissions (id, submission_type, phone, notes, submitted_by, source_channel, status, created_at)
           VALUES (?, 'removal', ?, 'طلب إخفاء بانتظار التحقق من الملكية عبر تيليجرام', ?, 'telegram', 'pending', ?)`
        ).bind(reqId, norm.phone, senderTag, now).run();
        replyText = `🔐 تم تسجيل طلب إخفاء الرقم \`${norm.phone}\` للمراجعة (\`${reqId}\`). للإخفاء الفوري شارك جهة اتصالك أولاً لإثبات ملكية الرقم (/verify).`;
      }
    }
  } else if (/\d{3,}/.test(text)) {
    const norm = normalizePhone(text, defaultCountry);
    if (!norm) {
      replyText = '❌ رقم الهاتف غير صالح. أرسل الرقم بشكل صحيح مثل: `01099887766` أو `19623`';
    } else {
      const phone = norm.phone;
      const rec = await env.DB.prepare(`SELECT * FROM phone_records WHERE phone = ?`).bind(phone).first();
      const tagsRes = await env.DB.prepare(
        `SELECT tag_text, COUNT(*) AS cnt
         FROM contact_tags
         WHERE phone = ? AND is_offensive = 0
         GROUP BY normalized_tag
         ORDER BY cnt DESC LIMIT 10`
      ).bind(phone).all();

      const tags = tagsRes.results || [];
      const { carrier, city } = inferCarrierAndCity(phone, rec?.city || '');
      const { countryNameAr } = inferCountry(phone);

      if (rec?.unlisted === 1) {
        replyText = `🔒 الرقم \`${phone}\` قام بتفعيل وضع الخصوصية وإخفاء بياناته.`;
      } else {
        const displayName = rec?.name_ar || tags[0]?.tag_text || 'غير مسجل بعد في الدليل السحابي';
        const scamWarn = (rec?.spam_score || 0) >= 70
          ? `\n🚨 *تحذير احتيال مؤكد (${rec.spam_score}%)* — لا تشارك أي أكواد OTP!`
          : '';
        const verifiedBadge = rec?.verified ? ' ✅ (موثق رسمياً)' : '';

        let tagsLine = '';
        if (tags.length > 0) {
          const topTwo = tags.slice(0, 2).map((t) => `• ${t.tag_text}`).join('\n');
          const hiddenCount = Math.max(0, tags.length - 2);
          tagsLine = `\n\n🏷️ *الناس مسميينه إيه؟*\n${topTwo}`
            + (hiddenCount > 0 ? `\n🔒 + يوجد *${hiddenCount} تسميات أخرى* — افتح التطبيق لعرضها مجاناً!` : '');
        }

        replyText = [
          `📱 *نتيجة البحث عن:* \`${phone}\``,
          `👤 *الاسم:* ${displayName}${verifiedBadge}`,
          `📡 *الشبكة:* ${carrier || 'غير محددة'} | 📍 *المنطقة:* ${city || countryNameAr}`,
          scamWarn,
          tagsLine,
          '',
          '💡 للإبلاغ عن هذا الرقم: `/report ' + phone + ' السبب`',
        ].filter(Boolean).join('\n');
      }
    }
  } else {
    replyText = 'أرسل أي رقم للبحث عنه، أو اكتب `/help` لعرض جميع الأوامر (بحث بالاسم، بلاغ نصب، إضافة نشاط، إخفاء رقم).';
  }

  let delivered = false;
  if (env.TELEGRAM_BOT_TOKEN) {
    try {
      const tgRes = await fetch(`https://api.telegram.org/bot${env.TELEGRAM_BOT_TOKEN}/sendMessage`, {
        method: 'POST',
        headers: { 'Content-Type': 'application/json' },
        body: JSON.stringify({
          chat_id: chatId,
          text: replyText,
          parse_mode: 'Markdown',
          reply_markup: { inline_keyboard: inlineButtons },
        }),
      });
      delivered = tgRes.ok;
    } catch {
      delivered = false;
    }
  }

  return { ok: true, chat_id: chatId, delivered, preview_reply: replyText };
}
