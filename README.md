# Stalker Player (مشغل IPTV Stalker)

تطبيق أندرويد لتشغيل سيرفرات Stalker/Ministra عبر **رابط البورتال + عنوان MAC**.

## المزايا
- إدخال رابط البورتال (مثل `http://host:8080/c/`) وعنوان MAC
- عرض **تاريخ انتهاء الاشتراك** بعد الاتصال
- حفظ السيرفرات على الجهاز (ضغط مطول للحذف)
- تصنيفات القنوات + بحث
- تشغيل البث عبر ExoPlayer (HLS / TS)

## طريقة الحصول على ملف APK

### الطريقة 1: بدون Android Studio (GitHub)
1. أنشئ مستودعاً جديداً على github.com وارفع محتويات هذا المجلد إليه (فرع `main`).
2. افتح تبويب **Actions** ← **Build APK** ← **Run workflow**.
3. بعد دقائق، نزّل `StalkerPlayer-apk` من قسم Artifacts، وفيه `app-debug.apk` جاهز للتثبيت.

### الطريقة 2: Android Studio
1. افتح المجلد في Android Studio (Hedgehog أو أحدث) وانتظر مزامنة Gradle.
2. من القائمة: **Build ← Build APK(s)**.
3. الملف يظهر في `app/build/outputs/apk/debug/app-debug.apk`.

## ملاحظات
- لازم تفعّل "التثبيت من مصادر غير معروفة" لتثبيت الـAPK.
- حقل تاريخ الانتهاء يُقرأ من `end_date` أو `phone` حسب ما يرجعه السيرفر؛ بعض البورتالات لا تعرضه.
- المشروع غير مجرّب على جهاز فعلي.
