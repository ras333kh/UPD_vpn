# بررسی ساختار فایل‌های Build

فایل‌های ساخت برنامه خالی نیستند؛ وظایف Gradle بین فایل ریشه و ماژول `app` تقسیم شده‌اند:

| فایل | اندازه در این بسته | نقش |
|---|---:|---|
| `build.gradle.kts` | 142 بایت | فقط نسخه پلاگین‌های Android و Kotlin را در سطح ریشه معرفی می‌کند؛ کوتاه‌بودنش طبیعی است. |
| `app/build.gradle.kts` | 996 بایت | پیکربندی اصلی Android، شناسه برنامه، SDK، نسخه، AIDL، زبان Java/Kotlin و وابستگی‌ها را دارد. |
| `settings.gradle.kts` | 332 بایت | مخزن‌های Gradle و ماژول `:app` را معرفی می‌کند. |
| `gradle.properties` | 103 بایت | تنظیمات عمومی Gradle را نگه می‌دارد. |
| `.github/workflows/main.yml` | 2500 بایت | فایل اصلی GitHub Actions برای تست، lint و ساخت APK خود `vpn ras333kh` است. |
| `.github/workflows/build-softether-udp-test.yml` | مستقل | فقط با اجرای دستی، APK آزمایشی کلاینت upstream SoftEther/R-UDP را می‌سازد. |

## اصلاحات این بسته نسبت به ZIP قبلی

1. ساختار ZIP تخت شده است؛ بعد از Extract، پوشه‌های `app` و `.github` مستقیماً کنار `build.gradle.kts` قرار می‌گیرند و پوشه واسط اضافی وجود ندارد.
2. `.github/workflows/main.yml` با فایل `main.yml` جدیدتر موجود در Library جایگزین شده است.
3. Workflow آزمایش SoftEther به جای Android SDK 37، پلتفرم Android 36 را نصب می‌کند؛ upstream فعلی `compileSdkVersion = 36` اعلام کرده است.
4. Workflow upstream را با submoduleهای بازگشتی دریافت می‌کند، چون موتور SoftEther در زیرماژول جداگانه قرار دارد.
5. برای بیلد آزمایشی upstream، فایل Firebase ساختگی مخصوص Debug ساخته می‌شود و تنظیم امضای Release موقتاً از checkout آزمایشی حذف می‌شود؛ هیچ‌کدام از این تغییرات روی سورس اصلی `vpn ras333kh` اعمال نمی‌شود.
6. Workflow SoftEther فقط با `workflow_dispatch` اجرا می‌شود تا هر Push معمولی بی‌دلیل یک APK دوم نسازد.

## کدام Workflow را اجرا کنم؟

- برای APK برنامه خودمان: `Android CI and APK`
- برای APK مستقل آزمایش SoftEther/R-UDP: `Build SoftEther UDP test client`

## محدودیت اعتبارسنجی

ساخت APK واقعی در این محیط اجرا نشده است؛ runner گیت‌هاب باید دریافت submoduleها و کامپایل C/C++ را انجام دهد. در این بسته، وجود فایل‌های الزامی، اندازه غیرصفر فایل‌های Build، ساختار ZIP و نحو YAML بررسی شده‌اند. Firebase در APK آزمایشی تنظیمات واقعی ندارد، پس این خروجی فقط برای آزمون اتصال VPN است.
