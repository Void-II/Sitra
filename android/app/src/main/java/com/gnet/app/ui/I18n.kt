package com.gnet.app.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.compositionLocalOf

/**
 * Persian (fa) UI support, v1.0.0.
 *
 * [LocalAppLanguage] carries the settings language ("en"/"fa")
 * from MainActivity, which also provides RTL layout direction
 * and the Persian-capable font fallback (Theme.kt) when "fa".
 * [t] translates a main-UI English string (tabs, settings,
 * utilities, common actions) through [FA]; anything not in the
 * dictionary falls back to the English source string, so deep
 * utility screens keep working untranslated rather than blank.
 * Telegram keeps LTR (wrapped in UtilitiesScreen): chat layout
 * has its own bidi handling.
 */
val LocalAppLanguage = compositionLocalOf { "en" }

@Composable
fun t(en: String): String =
    if (LocalAppLanguage.current == "fa") FA[en] ?: en else en

/** Non-composable variant for labels built outside composition. */
fun tr(en: String, language: String): String =
    if (language == "fa") FA[en] ?: en else en

private val FA: Map<String, String> = mapOf(
    // Tabs / shell / common
    "VPN" to "VPN",
    "Script" to "اسکریپت",
    "Utilities" to "ابزارها",
    "Settings" to "تنظیمات",
    "About" to "درباره",
    "Logs" to "گزارش‌ها",
    "Close logs" to "بستن گزارش‌ها",
    "Open logs" to "باز کردن گزارش‌ها",
    "Connect" to "اتصال",
    "Disconnect" to "قطع اتصال",
    "Connected" to "متصل",
    "Disconnected" to "قطع",
    "VPN mode" to "حالت VPN",
    "Proxy mode" to "حالت پروکسی",
    "Save" to "ذخیره",
    "Cancel" to "لغو",
    "Delete" to "حذف",
    "Edit" to "ویرایش",
    "Add" to "افزودن",
    "Close" to "بستن",
    "Copy" to "کپی",
    "Clear" to "پاک کردن",
    "Test" to "تست",
    "Apply" to "اعمال",
    "Search" to "جستجو",
    "Refresh" to "تازه‌سازی",
    "Back" to "بازگشت",
    "Dismiss" to "بستن",
    "Rename" to "تغییر نام",
    "Use" to "استفاده",
    "Upload" to "بارگذاری",
    "Reset" to "بازنشانی",
    "All" to "همه",
    "Selected" to "انتخاب‌شده",
    "Language" to "زبان",
    "English" to "English",
    "Persian" to "فارسی",
    "Use Sitra" to "استفاده از سیترا",
    "Coming soon" to "به‌زودی",
    "First-time setup" to "راه‌اندازی اولیه",
    "Show steps" to "نمایش مراحل",
    "Hide steps" to "پنهان کردن مراحل",
    // Utilities list
    "Browser" to "مرورگر",
    "Downloader" to "دانلودر",
    "Telegram" to "تلگرام",
    "Cloudflare" to "کلادفلر",
    "AI" to "هوش مصنوعی",
    "GitHub" to "گیت‌هاب",
    "Email" to "ایمیل",
    "Speed test" to "تست سرعت",
    "Prices" to "قیمت‌ها",
    "RSS" to "RSS",
    "Mahsa Alert" to "مهسا آلرت",
    "QR share" to "اشتراک QR",
    // Settings sections
    "Appearance" to "ظاهر",
    "Theme" to "پوسته",
    "System" to "سیستم",
    "Light" to "روشن",
    "Dark" to "تیره",
    "Accent" to "رنگ تأکیدی",
    "Custom hex" to "کد رنگ سفارشی",
    "Dynamic color (Material You)" to "رنگ پویا (Material You)",
    "Connection" to "اتصال",
    "Proxy" to "پروکسی",
    "Local proxy ports" to "پورت‌های پروکسی محلی",
    "Sharing" to "اشتراک‌گذاری",
    "Upstream SOCKS5 (raw TCP)" to "SOCKS5 بالادستی (TCP خام)",
    "Save upstream" to "ذخیره بالادستی",
    "Relay options" to "گزینه‌های رله",
    "Parallel relay" to "رله موازی",
    "Fallback to Apps Script direct" to
        "بازگشت به Apps Script مستقیم",
    "Web request timeout (seconds)" to
        "مهلت درخواست وب (ثانیه)",
    "Traffic shaping" to "شکل‌دهی ترافیک",
    "Google domains: direct pipe (no MITM)" to
        "دامنه‌های گوگل: لوله مستقیم (بدون MITM)",
    "Block DNS-over-HTTPS (DoH)" to "مسدود کردن DoH",
    "Block QUIC (UDP/443)" to "مسدود کردن QUIC (UDP/443)",
    "Block STUN/TURN (WebRTC UDP)" to
        "مسدود کردن STUN/TURN (WebRTC UDP)",
    "YouTube via relay" to "یوتیوب از طریق رله",
    "Answer CORS preflights locally" to
        "پاسخ محلی به CORS preflight",
    "Envelope padding" to "پدینگ پاکت (Envelope)",
    "Normalize X/Twitter GraphQL URLs" to
        "یکسان‌سازی URLهای GraphQL ایکس/توییتر",
    "Routing rules" to "قوانین مسیریابی",
    "Per-domain rules" to "قوانین هر دامنه",
    "Add domain rule" to "افزودن قانون دامنه",
    "Passthrough hosts" to "هاست‌های عبوری",
    "Fronting groups" to "گروه‌های فرانتینگ",
    "Add group" to "افزودن گروه",
    "Add catalog groups" to "افزودن گروه‌های کاتالوگ",
    "Re-resolve" to "حل مجدد",
    "Diagnostics and cache" to "تشخیص و حافظه نهان",
    "Edit list" to "ویرایش فهرست",
    "Test relay" to "تست رله",
    "Tunnel (experimental)" to "تونل (آزمایشی)",
    "Quota" to "سهمیه",
    "Quota items / day / account" to
        "آیتم سهمیه / روز / حساب",
    "Config" to "پیکربندی",
    "Reset settings (keeps accounts & keys)" to
        "بازنشانی تنظیمات (حساب‌ها و کلیدها می‌مانند)",
    "Relay self-test" to "خودآزمایی رله",
    "Upload config JSON" to "بارگذاری JSON پیکربندی",
    "Paste config JSON" to "JSON پیکربندی را بچسبانید",
    "Domain (e.g. chatgpt.com)" to "دامنه (مثل chatgpt.com)",
    "Current Google IP" to "IP فعلی گوگل",
    "Scan IPs" to "اسکن IPها",
    "Auto-detect" to "تشخیص خودکار",
    "Test SNI pool" to "تست مخزن SNI",
    "SNI list" to "فهرست SNI",
    "Add SNI" to "افزودن SNI",
    "Test all" to "تست همه",
    "Sort by latency" to "مرتب‌سازی بر اساس تأخیر",
    "Remove failed" to "حذف ناموفق‌ها",
    "Add Google defaults" to "افزودن پیش‌فرض‌های گوگل",
    "Reset defaults" to "بازنشانی پیش‌فرض‌ها",
    "Search logs" to "جستجوی گزارش‌ها",
    "Name" to "نام",
    "Front SNI" to "SNI فرانت",
    "Front IP (optional)" to "IP فرانت (اختیاری)",
    "Invalid domain" to "دامنه نامعتبر",
    "Invalid IPv4 address" to "نشانی IPv4 نامعتبر",
    "Delete group" to "حذف گروه",
    "Saved deployments" to "استقرارهای ذخیره‌شده",
    "Deployment ID" to "شناسه استقرار",
    "Paste a deployment ID" to "شناسه استقرار را بچسبانید",
    "Auth key" to "کلید احراز هویت",
    "Enter auth key" to "کلید احراز هویت را وارد کنید",
    "Daily quota" to "سهمیه روزانه",
    "Rename account" to "تغییر نام حساب",
    "Name (blank = Account NN)" to "نام (خالی = حساب NN)",
    "Copy deployment ID" to "کپی شناسه استقرار",
    // About / backend code
    "Backend code" to "کد بک‌اند",
    "Credits" to "اعتبارها",
    "Copy code" to "کپی کد",
    "Copied" to "کپی شد",
    "View" to "مشاهده",
    "Hide" to "پنهان کردن",
    "Save file" to "ذخیره فایل",
    "Saved" to "ذخیره شد",
    "Could not load — tap to retry" to
        "بارگذاری نشد — برای تلاش دوباره بزنید",
    // Prices / RSS / Mahsa headers
    "Crypto" to "رمزارز",
    "Currency" to "ارز",
    "Gold" to "طلا",
    "Watchlist" to "فهرست پیگیری",
    "Amount in USD" to "مبلغ به دلار",
    "US dollar" to "دلار آمریکا",
    "Feeds" to "فیدها",
    "Feed name" to "نام فید",
    "Add feed" to "افزودن فید",
    "Search articles" to "جستجوی خبرها",
    "Search layers" to "جستجوی لایه‌ها",
    "All statuses" to "همه وضعیت‌ها",
    "Map" to "نقشه",
    "Sources" to "منابع",
    "Threat" to "تهدید",
    "Civic" to "مدنی",
    "Health" to "سلامت",
    "Other" to "دیگر",
    "US dollar (free market)" to "دلار آمریکا (بازار آزاد)",
    "toman" to "تومان",
    "rial" to "ریال",
    "Source" to "منبع",
)
