/**
 * Kashif Shield — Viral Zero-Cost Telegram Search Bot (runs natively on Cloudflare Workers!)
 * Users send any phone number -> Bot replies with Caller ID + Carrier + City + Scam warning
 * + First 2 tags of "الناس مسمياك إيه" + Direct button to download Kashif Shield v2.0.0 APK!
 */

import { inferCarrierAndCity, inferCountry, normalizePhone } from './aiFilter.js';

export async function handleTelegramWebhook(request, env) {
  const update = await request.json();
  const msg = update?.message;
  if (!msg || !msg.chat?.id) {
    return { ok: true, ignored: true };
  }

  const chatId = msg.chat.id;
  const text = String(msg.text || '').trim();
  const storeUrl = env.STOREFRONT_URL || 'https://kashif-shield-store.pages.dev';

  let replyText = '';
  let inlineButtons = [
    [{ text: '⬇️ تحميل كاشف شيلد v2.0.0 مجاناً (APK)', url: storeUrl }],
  ];

  if (text === '/start' || text === '/help' || !/\d{3,}/.test(text)) {
    replyText = [
      '🛡️ *أهلاً بك في بوت كاشف شيلد — Kashif Shield*',
      '',
      'أرسل أي رقم هاتف مصري أو عربي الآن (مثل `19623` أو `010xxxxxxxx`) وسأكشف لك:',
      '• هوية المتصل والشبكة والمحافظة',
      '• تحذيرات النصب والاحتيال الفورية',
      '• أول تسميتين من *«الناس مسمياك إيه؟»*',
      '',
      '🔥 ولفتح جميع التسميات + *نوتس الذكاء الاصطناعي لكل مكالمة* + *درع الحماية العائلية*، حمّل تطبيق الأندرويد مجاناً بالكامل من الزر بالأسفل!',
    ].join('\n');
  } else {
    const norm = normalizePhone(text, env.DEFAULT_COUNTRY || 'EG');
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
      )
        .bind(phone)
        .all();

      const tags = tagsRes.results || [];
      const { carrier, city } = inferCarrierAndCity(phone, rec?.city || '');
      const { countryNameAr } = inferCountry(phone);

      if (rec?.unlisted === 1) {
        replyText = `🔒 الرقم \`${phone}\` قام بتفعيل وضع الخصوصية وإخفاء بياناته.`;
      } else {
        const displayName = rec?.name_ar || tags[0]?.tag_text || 'غير مسجل بعد في الدليل السحابي';
        const scamWarn = (rec?.spam_score || 0) >= 70
          ? `\n🚨 *تحذير احتيال مؤكد (${rec.spam_score}%)* — يُنصح بالحذر وعدم مشاركة أي أكواد OTP!`
          : '';
        const verifiedBadge = rec?.verified ? ' ✅ (موثق رسمياً)' : '';

        // Viral hook: show first 2 tags and tease remaining tags inside the Android app!
        let tagsLine = '';
        if (tags.length > 0) {
          const topTwo = tags.slice(0, 2).map((t) => `• ${t.tag_text}`).join('\n');
          const hiddenCount = Math.max(0, tags.length - 2);
          tagsLine = `\n\n🏷️ *الناس مسميينه إيه؟*\n${topTwo}`
            + (hiddenCount > 0 ? `\n🔒 + يوجد *${hiddenCount} تسميات أخرى* — افتح تطبيق كاشف شيلد لعرضها مجاناً!` : '');
        }

        replyText = [
          `📱 *نتيجة البحث عن:* \`${phone}\``,
          `👤 *الاسم:* ${displayName}${verifiedBadge}`,
          `📡 *الشبكة:* ${carrier || 'غير محددة'} | 📍 *المنطقة:* ${city || countryNameAr}`,
          scamWarn,
          tagsLine,
          '',
          '🛡️ احمِ نفسك وعائلتك بالذكاء الاصطناعي المحلي (مجاني 100%) 👇',
        ]
          .filter(Boolean)
          .join('\n');
      }
    }
  }

  // Send back to Telegram Bot API when TELEGRAM_BOT_TOKEN is configured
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
