# SAFE COPY — المشروع الكامل مع البلوتوث وOTG

هذا مجلد مشروع Android Studio كامل بالكود المصدري، وليس ملف APK.

## الوظائف الموجودة
- النسخ إلى وحدة تخزين خارجية/OTG مع الوظائف الأصلية للمشروع.
- أوضاع منفصلة لرسائل واتساب المصدّرة بصيغة TXT وفويسات واتساب الصوتية.
- إرسال واستقبال الملفات بين هاتفين Android عبر Bluetooth Classic (RFCOMM).
- اختيار مجلد الاستقبال من واجهة أندرويد، وعدم حذف الملفات الأصلية.
- التحقق من عدد الملفات المستلمة وأحجامها، وإرسال تأكيد بالاستلام.

## فتح المشروع على الكمبيوتر
1. فك ضغط الملف.
2. افتح Android Studio.
3. اختر Open ثم اختر مجلد `SafeCopy` الذي يحتوي على `settings.gradle.kts`.
4. انتظر Gradle Sync.
5. من قائمة Build اختر Build APK(s)، أو شغّل `assembleDebug`.

## بناء APK عبر GitHub Actions
1. فك ضغط الملف على الهاتف أو الكمبيوتر.
2. ارفع **محتويات مجلد SafeCopy** إلى جذر مستودع GitHub (وليس مجلد SafeCopy كطبقة إضافية).
3. افتح تبويب Actions وشغّل workflow باسم Build SAFE COPY APK، أو ادفع commit إلى فرع main.
4. بعد نجاح البناء، افتح نتيجة التشغيل ونزّل Artifact باسم `SafeCopy-debug-apk`.

## إعداد البلوتوث
1. ثبّت نفس نسخة التطبيق على الهاتفين.
2. فعّل Bluetooth واقرن الهاتفين من إعدادات Android.
3. على الهاتف المستقبل افتح SAFE COPY > النقل بالبلوتوث > استقبال، واختر مجلد الحفظ واترك الشاشة مفتوحة.
4. على الهاتف المرسل افتح النقل بالبلوتوث > إرسال، اختر نوع الملفات ثم الهاتف المستقبل.
5. اسمح بصلاحية Bluetooth والوصول للملفات عند الطلب.

## أمر فك الضغط
على Linux / Termux:

```bash
unzip SAFE_COPY_Bluetooth_Upgrade_Full_Source.zip -d SAFE_COPY
```

على Windows PowerShell:

```powershell
Expand-Archive -LiteralPath .\SAFE_COPY_Bluetooth_Upgrade_Full_Source.zip -DestinationPath .\SAFE_COPY
```

## حدود الاختبار
تم فحص بنية الأرشيف ووجود ملفات المشروع وملفات XML. لم يتوفر Android SDK/Gradle في بيئة إعداد الملف، لذلك لم يتم تنفيذ بناء APK نهائي أو اختبار نقل فعلي بين هاتفين. يجب نجاح GitHub Actions ثم اختبار النقل عملياً قبل الاعتماد عليه للملفات المهمة.
