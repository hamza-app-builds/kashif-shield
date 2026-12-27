# 🛡️ كاشف شيلد — Kashif Shield v2.8.0 (Identity, Keystore & Zero-Trust OTA)

منظومة متكاملة **مجانية التشغيل على الباقة المجانية لـ Cloudflare (\$0 عند البداية)** ومؤمّنة بمبدأ **Verified OTP Identity + Keystore Vault + Zero-Trust OTA + Fail-Closed BOLA**:
1. **تطبيق أندرويد `v2.8.0` (`android-app/`)**:
   - **أمان وهوية مشدّدة:** توثيق رقم الهاتف بكود **OTP** (مجاني عبر تيليجرام)، تخزين التوكن ورمز التحديث مشفّراً في **Android Keystore (`AES-256-GCM`)**، توحيد عميل API (`CloudflareApiClient.fromPrefs`) لتمرير التوكن في 100% من طلبات درع العائلة والخصوصية، إجبار HTTPS (`usesCleartextTraffic=false`)، إيقاف ADB Backup (`allowBackup=false`)، وإزالة البيانات التجريبية التلقائية (وضع العرض اختياري فقط).
   - **تحديث ذاتي Zero-Trust OTA (`OtaUpdater`):** يرفض أي تحديث ببصمة `SHA-256` فارغة أو غير صالحة، يمنع الرجوع لإصدار أقدم (Downgrade Protection)، ويتحقق من تطابق **شهادة توقيع الـ APK** مع التطبيق المثبت قبل السماح بالتثبيت.
   - **توقيع إنتاجي نظيف (`build_apk.sh`):** بدون أي كلمات مرور ثابتة في الكود؛ يدعم متغيرات البيئة / GitHub Secrets (`KASHIF_RELEASE_MODE=1`) لبناء الإنتاج بشهادة دائمة.
   - **كاشف المتصل الأوفلاين/السحابي (`161+` سجل عربي موثق مدمج) + شاشة اتصال بديلة (`KashifInCallService`):** سجل مكالماتك الحقيقي مع **أيقونة النوتس 📝** والبحث بالاسم والمدينة والتصنيف.
   - **محرك تسجيل المكالمات ثنائي الطرف (`AudioSignalDspEngine` + `OemRecorderWatcher`):** التقاط 16kHz PCM مع تعطيل `AEC` ومضخّم `+18 dB AGC` والتبديل التلقائي عند الصمت + مراقبة مسجل النظام المدمج *(ملحوظة شفافة: جودة تسجيل الطرف الثاني تعتمد على هاردوير كل جهاز ويجب التحقق منها ميدانياً على أجهزة حقيقية قبل الإعلان عن دعم كل موديل)*.
   - **الذكاء الاصطناعي المحلي (شفافية كاملة):** المحرك الاستخراجي العربي (استخراج الأرقام المنطوقة والمبالغ والمواعيد + فخ الـ OTP + محاسب الـ SMS أوفلاين + `Android Offline SpeechRecognizer`) يعمل مباشرةً، بينما تجميع مكتبات **Whisper.cpp / Llama.cpp (`.so`)** عبر **Android NDK** مخطط للإصدار `v2.9.0`.
   - **درع الحماية العائلية (مع منع تكرار أمر القطع Idempotency) + 3 نغمات إنذار مخصصة + قفل البصمة + خزنة `AES-256-GCM` + معالج صلاحيات عربي + سياسة خصوصية + وضع كبار السن**.
2. **خادم Cloudflare Workers + D1 + KV + R2 (`backend/`):**
   - مصادقة إلزامية (`REQUIRE_DEVICE_AUTH = "1"`) بتحقق **OTP** حقيقي (رفض التسجيل غير الموثق بـ `403`)، جلسات قابلة للإلغاء الفوري (`/api/v1/auth/sessions/revoke`) مع تدوير `Refresh Token`، بدون أي مفاتيح افتراضية (`Fail-Closed 503`)، وتحقق ملكية `BOLA/IDOR` على جميع مسارات العائلة والخصوصية، ومسار التظلّم للأبرياء (`/api/v1/disputes/appeal`)، وخريطة الاحتيال العربية المجهّلة (`/api/v1/scam-map`)، وبوت تيليجرام التفاعلي مع ربط رقم الهاتف الموثق.
3. **متجر Cloudflare Pages الرسمي ولوحة المراجعة والإحصائيات (`storefront/`):** محمي بالكامل ضد `XSS` (`escapeHtml` + `CSP`).
4. **محرك تجميع البيانات المفتوحة (`data-pipeline/`).**

---

## هيكل المشروع

```text
kashif-shield/
├── android-app/          # كود الأندرويد الكامل + build_apk.sh + اختبارات الأمان الجافا
├── backend/              # Cloudflare Workers + D1 + KV + R2 API + اختبارات الإنتاج (REQUIRE_DEVICE_AUTH=1)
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
npx wrangler d1 execute kashif-shield-db --remote --file=./migrations/0003_auth_otp_and_sessions.sql
npx wrangler d1 execute kashif-shield-db --remote --file=./migrations/0004_admin_dataset_governance.sql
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


## لوحة المدير الجديدة (مسودة v2.9)

بعد نشر ملفات Pages على Cloudflare، تفتح اللوحة من:
`/admin.html`

- رابط Worker API ومفتاح `ADMIN_TOKEN` يُدخلان وقت تسجيل الدخول فقط؛ المفتاح محفوظ في `sessionStorage` داخل علامة التبويب الحالية ولا يوجد مفتاح افتراضي داخل ملفات الواجهة.
- تدعم اللوحة CSV وTSV وJSON، كما تقرأ SQLite محليًا في المتصفح باستخدام SQL.js وتحوّل الجدول المختار إلى سجلات قبل الرفع؛ ملف SQLite الخام لا يُرسل إلى الخادم.
- يلزم إدخال اسم القاعدة والمصدر والترخيص وتأكيد حق الاستخدام.
- المعاينة الخادمية `POST /api/v1/admin/datasets/preview` لا تحفظ أي بيانات.
- النشر `POST /api/v1/admin/datasets/upload` يسجل المصدر والترخيص وبصمة SHA-256، ويحفظ تاريخ القيم السابقة لدعم التراجع.
- إعادة بناء لقطة دليل المزامنة: `POST /api/v1/admin/datasets/rebuild-snapshot`.
- المزامنة المجزأة الجديدة تنشر صفحات ثابتة من 500 سجل في R2 مع Manifest يُنشر أخيرًا؛ تطبيق Android ينزّل الصفحات بالتتابع ويعرض التقدم ويحفظ كل صفحة محليًا. الحد التشغيلي الحالي 100,000 سجل لكل لقطة، والحد الأقصى للدفعة الواحدة 20,000 سجل و5MB بعد التحويل.
- قبل أول نشر إنتاجي، تأكد من حالة ترحيلات D1 ثم طبّق `0004_admin_dataset_governance.sql`. سير عمل النشر يطبق ترحيلات D1 المسجلة قبل نشر Worker.


## المزامنة المجزأة للدليل (v2.9.0)

- الخادم ينشئ صفحات ثابتة من 500 سجل داخل `delta-packs/{snapshot_id}/` ثم ينشر `latest-manifest.json` بعد اكتمال جميع الصفحات؛ لا يرى العميل لقطة نصف مكتملة.
- طلب الفهرس: `GET /api/v1/sync/delta?manifest=1`.
- طلب صفحة: `GET /api/v1/sync/delta?snapshot_id={snapshot_id}&page={zero_based_index}`.
- لكل لقطة Manifest ثابت مستقل؛ إذا نُشرت نسخة أحدث أثناء التنزيل، تظل صفحات النسخة القديمة قابلة للقراءة حتى يكمل الجهاز التنزيل دون خلط نسختين.
- تطبيق Android يعالج ويحفظ كل صفحة في معاملة SQLite مستقلة؛ إعادة المحاولة آمنة لأن مفتاح الهاتف فريد ويتم التحديث باستخدام upsert.
- يحفظ التطبيق معرّف آخر لقطة اكتمل تنزيلها محليًا؛ إذا لم تتغير اللقطة لا يعيد تنزيل الصفحات، لتقليل استهلاك باقة الهاتف. لا يُحدّث هذا المعرّف إلا بعد نجاح جميع الصفحات.
- يدعم الخادم حتى 100,000 سجل في اللقطة الواحدة. الدفعة الواحدة لا تتجاوز 20,000 سجل أو 5MB بعد التحويل.
- يحتفظ المسار القديم `/api/v1/sync/delta` بحزمة متوافقة محدودة لأول 10,000 سجل للإصدارات القديمة؛ التطبيق الجديد يستخدم Manifest والصفحات.
- إذا فشل إنشاء صفحة، لا ينشر الخادم مؤشر اللقطة الجديدة، وتظل اللقطة السابقة متاحة حتى إعادة البناء.
