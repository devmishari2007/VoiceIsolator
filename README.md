# عزل الصوت — Voice Isolator

**فصل صوت المغني عن الموسيقى وكلمات متزامنة، بالكامل على هاتفك**
**Separate vocals from music, plus synced lyrics, entirely on your phone**

تطبيق أندرويد بالعربية الفصحى والإنجليزية: اختر ملف صوت أو فيديو فيعطيك
الصوت وحده والموسيقى وحدها مع مشغّل مزج حي بمنزلقين. ملفاتك لا تغادر
الهاتف أبدًا.

An Android app in Arabic and English: pick an audio or video file and get
vocals-only and instrumental-only tracks with a live two-slider mixer.
Your files never leave the phone.

## المزايا / Features

- **عزل على الجهاز** مع قصّ بصري قبل المعالجة، جودة عالية/سريعة،
  معالجة دفعية لعدة ملفات، وعمل بالخلفية مع تقدم وإلغاء وإشعارات.
- **On-device separation** with visual trimming, high/fast quality, batch
  processing, and background work with progress, cancel and notifications.
- **نتيجة كاملة**: موجات صوتية قابلة للنقر، حفظ الصوت/الموسيقى/الاثنين
  في التنزيلات بتنبيه استبدال، استخراج صوت الفيديو، وتصدير فيديو
  بالمزيج الحالي أو بكلمات محروقة.
- **Full result screen**: tappable waveforms, save vocals/instrumental/both
  to Downloads with a replace prompt, extract a video's audio, and export
  video with your current mix or burned-in lyrics.
- **كلمات متزامنة** من الأغنية أو الفيديو (عربي/إنجليزي/اكتشاف تلقائي):
  السطر الحالي مبرز بالكامل، نقر للانتقال، تعديل يدوي للنص والتوقيت،
  حفظ TXT/SRT/LRC. الغناء أصعب من الكلام فالدقة والتزامن تقريبيان.
- **Synced lyrics** from a song or video (Arabic/English/auto-detect):
  whole current line highlighted, tap to seek, manual text/timing edits,
  TXT/SRT/LRC export. Singing is harder than speech, so accuracy and
  timing are approximate.
- **تحسينات اختيارية**: تخفيف بقايا الموسيقى والصدى، قص صمت الطرفين،
  موازنة مستوى، صدى وريفيرب للمعاينة والحفظ، قصّ مقطع قصير من النتيجة.
- **Optional enhancements**: reduce music residue and echo, trim silent
  ends, level balancing, echo/reverb in preview and save, clip a short
  segment from a result.

## النماذج / Models

النماذج **غير مضمّنة** في التطبيق ولا في هذا المستودع، ولا تُنزَّل
تلقائيًا أبدًا: نموذج العزل (نحو 64MB) ونموذجا الكلمات الاختياريان
(صغير سريع/أدق) تُنزَّل مرة واحدة بضغطة يدوية صريحة داخل التطبيق، مع
الحجم الدقيق قبل التنزيل وتحقق SHA-256 واستئناف وحذف من الإعدادات.
يمكن أيضًا تصدير النموذج واستيراده من ملف.

The models are **not bundled** in the app or this repository and are
**never downloaded automatically**: the separation model (~64MB) and the
optional lyrics models (small/fast or more accurate) download once, only
on an explicit in-app tap, with exact size shown first, SHA-256
verification, resume, and deletion from settings. Models can also be
exported and imported from a file.

اعتمادات النماذج والمكتبات ورخصها في
[THIRD-PARTY-NOTICES.txt](THIRD-PARTY-NOTICES.txt) وتبقى مع أي بناء.

Model and library credits and licenses are in
[THIRD-PARTY-NOTICES.txt](THIRD-PARTY-NOTICES.txt) and must stay with
any build.

## الخصوصية / Privacy

- المعالجة كلها على الجهاز؛ الصلاحية الوحيدة للشبكة `INTERNET` لتنزيل
  النماذج يدويًا فقط. لا حسابات ولا إعلانات ولا تتبع.
- All processing is on-device; the only network permission, `INTERNET`,
  is solely for the manual model downloads. No accounts, ads or tracking.
- لا صلاحية تخزين واسعة: الاختيار بمنتقي النظام والحفظ في التنزيلات
  عبر MediaStore.
- No broad storage permission: picking uses the system picker, saving to
  Downloads uses MediaStore.
- باقي الصلاحيات للعمل بالخلفية: إشعارات وخدمة أمامية وقفل استيقاظ
  أثناء العمل فقط.
- Remaining permissions are for background work: notifications, foreground
  service, and a wake lock only while a job runs.

الحد الأقصى للملف 20 دقيقة، والمعالجة على الهاتف قد تأخذ وقتًا حسب
الجهاز وطول الملف.

Maximum file length is 20 minutes, and on-phone processing can take a
while depending on device and file length.

## البناء / Building

المتطلبات: JDK 17 وAndroid SDK (build-tools 34). البناء بدون Gradle:

Requirements: JDK 17 and the Android SDK (build-tools 34). No Gradle.
This repository is text-only: ONNX Runtime is not stored in `libs/`;
`./build.sh` runs `./fetch-deps.sh` first, which downloads the
official `com.microsoft.onnxruntime:onnxruntime-android:1.20.0` AAR
from Maven Central, verifies its pinned SHA-256 (and each extracted
file's), and extracts only the Java API jar plus the arm64-v8a and
armeabi-v7a native libraries into `libs/` (x86/x86_64 and headers are
not used). First fetch needs network; later builds reuse the verified
files. Launcher icon is a vector adaptive icon (no PNGs).

المستودع نصي بالكامل: مكتبة ONNX Runtime غير مخزّنة في `libs/`؛
يشغّل `build.sh` سكربت `fetch-deps.sh` أولًا فينزّل حزمة
`onnxruntime-android:1.20.0` الرسمية من Maven Central، ويتحقق من
بصمتها SHA-256 المثبّتة وبصمة كل ملف مستخرَج، ويستخرج فقط ملف Java
ومكتبات arm64-v8a وarmeabi-v7a إلى `libs/` (لا تُستخدم x86/x86_64
ولا الترويسات). الجلب الأول يحتاج شبكة، والبناءات التالية تعيد
استخدام الملفات المتحقَّق منها.

```sh
export ANDROID_HOME="$HOME/Android/Sdk"
./build.sh            # ينتج VoiceIsolator.apk / produces VoiceIsolator.apk
```

عند أول بناء يولّد السكربت مفتاح توقيع خاصًا بك (`voiceisolator-release.p12`
و`signing.properties`) — احتفظ بهما خارج Git ولا تشاركهما؛ بدونهما لا
يمكن تحديث نسخة مثبتة بمفتاح مختلف.

On first build the script generates your own signing key
(`voiceisolator-release.p12` and `signing.properties`) — keep both out of Git
and never share them; without them an installed copy cannot be updated
under a different key.

## المطوّر والتواصل / Developer and contact

**Dev Mishari** — قسم «معلوماتي» داخل التطبيق يجمع روابط التواصل:
واتساب، تيليغرام [@TheLoneSpider](https://t.me/TheLoneSpider)،
قناة تيليغرام [TheLoneSpiderDev](https://t.me/TheLoneSpiderDev)،
إنستغرام [@dev_mishari](https://instagram.com/dev_mishari)،
يوتيوب [@thelonespiderdev](https://youtube.com/@thelonespiderdev)،
وGitHub: [devmishari2007/VoiceIsolator](https://github.com/devmishari2007/VoiceIsolator).

**Dev Mishari** — the in-app "About the developer" section collects
the contact links: WhatsApp, Telegram
[@TheLoneSpider](https://t.me/TheLoneSpider), Telegram channel
[TheLoneSpiderDev](https://t.me/TheLoneSpiderDev), Instagram
[@dev_mishari](https://instagram.com/dev_mishari), YouTube
[@thelonespiderdev](https://youtube.com/@thelonespiderdev), and
GitHub: [devmishari2007/VoiceIsolator](https://github.com/devmishari2007/VoiceIsolator).

## الرخصة / License

MIT — انظر [LICENSE](LICENSE). / MIT — see [LICENSE](LICENSE).

مكتبة ONNX Runtime تُجلب وقت البناء إلى `libs/` عبر `fetch-deps.sh`
(انظر قسم البناء والإشعارات القانونية) ولا تُخزَّن في المستودع.
الاختبارات:

ONNX Runtime is fetched into `libs/` at build time by
`fetch-deps.sh` (see Building and the legal notices); it is not
stored in this repository. Tests:

```sh
./tests/run.sh        # اختبارات JVM للنواة النقية / JVM tests for the pure core
```
