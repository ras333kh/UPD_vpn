package com.ras333kh.vpn

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.InputMethodManager
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import androidx.work.Constraints
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import java.net.URI
import java.util.concurrent.TimeUnit

class MainActivity : AppCompatActivity() {
    private val repository = VpnGateRepository()
    private val preferences by lazy { getSharedPreferences(AppSettings.PREFS_NAME, MODE_PRIVATE) }

    private lateinit var sourceUrlInput: EditText
    private lateinit var status: TextView
    private lateinit var vpnStatus: TextView
    private lateinit var serverList: LinearLayout
    private lateinit var vpnController: OpenVpnApiController

    private var servers: List<VpnServer> = emptyList()
    private var refreshJob: Job? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        buildUi()
        vpnController = OpenVpnApiController(
            activity = this,
            onStatus = { message -> vpnStatus.text = "وضعیت اتصال: $message" },
            onEngineMissing = { showEngineInstallDialog() }
        )
        scheduleDailyUpdates()

        val sharedText = extractSharedText(intent)
        if (sharedText.isNullOrBlank()) showStartupSourceDialog() else processSharedMirrorText(sharedText)
    }

    private fun buildUi() {
        val page = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(22, 24, 22, 20)
            layoutParams = ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        }
        page.addView(TextView(this).apply {
            text = "vpn ras333kh"
            textSize = 28f
            gravity = Gravity.CENTER
            setPadding(0, 8, 0, 6)
        })
        page.addView(TextView(this).apply {
            text = "مدیریت سرورهای VPN Gate و اتصال OpenVPN"
            textSize = 16f
            gravity = Gravity.CENTER
            setPadding(0, 0, 0, 18)
        })
        page.addView(TextView(this).apply {
            text = "نشانی سایت VPN Gate یا آدرس آینه‌ای دریافتی از ایمیل"
            textSize = 14f
            setPadding(0, 0, 0, 6)
        })
        sourceUrlInput = EditText(this).apply {
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
            setSingleLine(true)
            textSize = 14f
            hint = "مثال: http://mirror-address:port/en/"
            setText(SourceAddressStore.getPrimarySource(preferences))
        }
        page.addView(sourceUrlInput, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ))
        page.addView(Button(this).apply {
            text = "افزودن / تأیید نشانی"
            setOnClickListener { confirmAndSaveSourceAddress() }
        })
        page.addView(TextView(this).apply {
            text = "حداکثر ۱۰ منبع آینه‌ای ذخیره می‌شود. برنامه هنگام به‌روزرسانی همه منابع تأییدشده را بررسی و فهرست‌ها را ادغام می‌کند. آدرس‌های HTTP رمزنگاری نشده‌اند؛ فقط منابع قابل اعتماد را تأیید کن."
            textSize = 12f
            setPadding(0, 4, 0, 6)
        })
        page.addView(Button(this).apply {
            text = "مشاهده و مدیریت منابع ذخیره‌شده"
            setOnClickListener { showManageSourcesDialog() }
        })
        page.addView(Button(this).apply {
            text = "واردکردن آینه‌ها از متن ایمیل VPN Gate"
            setOnClickListener { showPasteMirrorEmailDialog() }
        })
        page.addView(Button(this).apply {
            text = "جست‌وجوی آینه‌های تازه در فهرست رسمی"
            setOnClickListener { discoverOfficialMirrors() }
        })
        page.addView(Button(this).apply {
            text = "ثبت‌نام ایمیل روزانهٔ آینه‌ها"
            setOnClickListener { showDailyMailSubscriptionChoices() }
        })

        status = TextView(this).apply {
            text = "وضعیت: آماده"
            textSize = 14f
            setPadding(0, 14, 0, 8)
        }
        page.addView(status)
        vpnStatus = TextView(this).apply {
            text = "وضعیت اتصال: موتور OpenVPN در صورت نصب آمادهٔ استفاده است."
            textSize = 14f
            setPadding(0, 6, 0, 6)
        }
        page.addView(vpnStatus)
        page.addView(Button(this).apply {
            text = "قطع اتصال VPN"
            setOnClickListener { vpnController.disconnect() }
        })

        val buttons = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        buttons.addView(Button(this).apply {
            text = "به‌روزرسانی"
            setOnClickListener {
                if (typedAddressDiffersFromSaved()) confirmAndSaveSourceAddress() else refreshServers()
            }
        }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        buttons.addView(Button(this).apply {
            text = "انتخاب هوشمند"
            setOnClickListener { showBestServer() }
        }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        page.addView(buttons)
        page.addView(Button(this).apply {
            text = "اتصال هوشمند به بهترین سرور"
            setOnClickListener { connectBestServer() }
        })

        page.addView(TextView(this).apply {
            text = "فهرست سرورها"
            textSize = 18f
            setPadding(0, 18, 0, 8)
        })
        serverList = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        page.addView(serverList, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ))
        val scroll = ScrollView(this)
        scroll.addView(page)
        setContentView(scroll)
    }

    private fun typedAddressDiffersFromSaved(): Boolean {
        val typed = sourceUrlInput.text.toString().trim()
        val primary = SourceAddressStore.getPrimarySource(preferences)
        val normalizedTyped = runCatching { repository.normalizeSiteAddress(typed) }.getOrNull()
            ?: return typed != primary
        val normalizedPrimary = runCatching { repository.normalizeSiteAddress(primary) }.getOrDefault(primary)
        return !normalizedTyped.equals(normalizedPrimary, ignoreCase = true)
    }

    private fun confirmAndSaveSourceAddress() {
        val normalized = try {
            repository.normalizeSiteAddress(sourceUrlInput.text.toString())
        } catch (error: Exception) {
            Toast.makeText(this, error.message ?: "نشانی واردشده معتبر نیست.", Toast.LENGTH_LONG).show()
            return
        }
        val existing = SourceAddressStore.getApprovedSources(preferences, repository)
        val alreadyApproved = existing.any { it.equals(normalized, ignoreCase = true) }
        val warning = if (normalized.startsWith("http://", true)) {
            "\n\nهشدار: HTTP رمزنگاری نشده است. فقط در صورت اعتماد به منبع آن را تأیید کن."
        } else ""
        AlertDialog.Builder(this)
            .setTitle(if (alreadyApproved) "تأیید منبع ذخیره‌شده" else "افزودن منبع جدید")
            .setMessage(
                (if (alreadyApproved) "این نشانی قبلاً ذخیره شده است. آن را منبع اصلی کنم؟\n\n"
                else "این نشانی به فهرست منابع تأییدشده اضافه شود؟\n\n") + normalized + warning
            )
            .setNegativeButton("بازگشت", null)
            .setPositiveButton(if (alreadyApproved) "تأیید و استفاده" else "تأیید و افزودن") { _, _ ->
                runCatching {
                    SourceAddressStore.addAndSelectSource(preferences, repository, normalized)
                    sourceUrlInput.setText(normalized)
                    Toast.makeText(this, "منبع ذخیره شد؛ همه منابع تأییدشده بررسی می‌شوند.", Toast.LENGTH_SHORT).show()
                    refreshServers()
                }.onFailure(::showSourceError)
            }
            .show()
    }

    private fun showStartupSourceDialog() {
        val sources = SourceAddressStore.getApprovedSources(preferences, repository)
        val primary = SourceAddressStore.getPrimarySource(preferences)
        AlertDialog.Builder(this)
            .setTitle("تأیید منبع دریافت سرورها")
            .setMessage(
                "منبع اصلی ذخیره‌شده:\n${sourceLabel(primary)}\n\n" +
                    "تعداد منابع تأییدشده: ${sources.size}\n\n" +
                    "می‌توانی منبع قبلی را تأیید کنی یا آدرس آینه‌ای تازه‌ای اضافه کنی."
            )
            .setCancelable(false)
            .setPositiveButton("تأیید منبع قبلی و شروع") { _, _ ->
                runCatching {
                    SourceAddressStore.addAndSelectSource(preferences, repository, primary)
                    sourceUrlInput.setText(primary)
                    refreshServers()
                }.onFailure(::showSourceError)
            }
            .setNegativeButton("افزودن آدرس جدید") { _, _ -> focusSourceAddressInput() }
            .setNeutralButton("مدیریت منابع") { _, _ -> showManageSourcesDialog() }
            .show()
    }

    private fun showManageSourcesDialog() {
        val sources = SourceAddressStore.getApprovedSources(preferences, repository)
        val primary = SourceAddressStore.getPrimarySource(preferences)
        val labels = sources.map {
            (if (it.equals(primary, true)) "★ منبع اصلی: " else "") + sourceLabel(it)
        }.toTypedArray()
        AlertDialog.Builder(this)
            .setTitle("منابع تأییدشده (${sources.size})")
            .setItems(labels) { _, index -> showSourceActionsDialog(sources[index]) }
            .setPositiveButton("افزودن آدرس") { _, _ -> focusSourceAddressInput() }
            .setNegativeButton("بستن", null)
            .show()
    }

    private fun showSourceActionsDialog(address: String) {
        val isPrimary = address.equals(SourceAddressStore.getPrimarySource(preferences), true)
        val actions = if (isPrimary) {
            arrayOf("به‌روزرسانی با همه منابع", "حذف این منبع")
        } else {
            arrayOf("انتخاب به عنوان منبع اصلی", "به‌روزرسانی با همه منابع", "حذف این منبع")
        }
        AlertDialog.Builder(this)
            .setTitle(sourceLabel(address))
            .setItems(actions) { _, index ->
                when (actions[index]) {
                    "انتخاب به عنوان منبع اصلی" -> runCatching {
                        SourceAddressStore.selectSource(preferences, repository, address)
                        sourceUrlInput.setText(address)
                        Toast.makeText(this, "منبع اصلی تغییر کرد.", Toast.LENGTH_SHORT).show()
                    }.onFailure(::showSourceError)
                    "به‌روزرسانی با همه منابع" -> refreshServers()
                    "حذف این منبع" -> confirmRemoveSource(address)
                }
            }
            .setNegativeButton("بازگشت", null)
            .show()
    }

    private fun confirmRemoveSource(address: String) {
        AlertDialog.Builder(this)
            .setTitle("حذف منبع")
            .setMessage("این آدرس از فهرست منابع تأییدشده حذف شود؟\n\n${sourceLabel(address)}")
            .setNegativeButton("انصراف", null)
            .setPositiveButton("حذف") { _, _ ->
                runCatching {
                    SourceAddressStore.removeSource(preferences, repository, address)
                    sourceUrlInput.setText(SourceAddressStore.getPrimarySource(preferences))
                    showManageSourcesDialog()
                }.onFailure(::showSourceError)
            }
            .show()
    }

    private fun focusSourceAddressInput() {
        sourceUrlInput.requestFocus()
        sourceUrlInput.selectAll()
        sourceUrlInput.post {
            (getSystemService(INPUT_METHOD_SERVICE) as? InputMethodManager)
                ?.showSoftInput(sourceUrlInput, InputMethodManager.SHOW_IMPLICIT)
        }
    }

    private fun sourceLabel(address: String): String = runCatching {
        val uri = URI(address)
        (uri.scheme?.plus("://") ?: "") + (uri.host ?: address) +
            (if (uri.port >= 0) ":${uri.port}" else "") +
            uri.path.orEmpty().takeIf { it.isNotBlank() && it != "/" }.orEmpty()
    }.getOrDefault(address)

    private fun showSourceError(error: Throwable) {
        Toast.makeText(this, error.localizedMessage ?: "عملیات منبع انجام نشد.", Toast.LENGTH_LONG).show()
    }

    private fun scheduleDailyUpdates() {
        val request = PeriodicWorkRequestBuilder<ServerUpdateWorker>(24, TimeUnit.HOURS)
            .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
            .build()
        WorkManager.getInstance(this).enqueueUniquePeriodicWork(
            "vpn_ras333kh_daily_update", ExistingPeriodicWorkPolicy.UPDATE, request
        )
    }

    private fun refreshServers() {
        val sources = SourceAddressStore.getApprovedSources(preferences, repository)
        refreshJob?.cancel()
        status.text = "در حال بررسی ${sources.size} منبع تأییدشده…"
        refreshJob = lifecycleScope.launch {
            try {
                val report = repository.fetchServersFromSources(sources)
                if (report.servers.isEmpty()) {
                    val errors = report.failedSources.joinToString("\n") {
                        "${sourceLabel(it.sourceAddress)}: ${it.reason}"
                    }
                    throw IllegalStateException("از هیچ‌یک از منابع فهرست معتبری دریافت نشد.\n$errors")
                }

                val updatedServers = report.servers.sortedWith(
                    compareByDescending<VpnServer> { it.score }
                        .thenBy { it.pingMs }
                        .thenByDescending { it.speedBps }
                )
                // Only replace the current list after a successful response. A temporary
                // mirror/network failure must not erase servers already shown to the user.
                servers = updatedServers
                serverList.removeAllViews()
                servers.take(100).forEach { server ->
                    val ping = if (server.pingMs == Long.MAX_VALUE) "نامشخص" else "${server.pingMs} ms"
                    val row = LinearLayout(this@MainActivity).apply {
                        orientation = LinearLayout.HORIZONTAL
                        gravity = Gravity.CENTER_VERTICAL
                        setPadding(4, 8, 4, 8)
                    }
                    row.addView(TextView(this@MainActivity).apply {
                        text = "🌐 ${server.country} | ${server.ip}\nPing: $ping | سرعت: ${server.speedBps / 1_000_000} Mbps | امتیاز: ${server.score}"
                        textSize = 14f
                        setPadding(6, 4, 6, 4)
                    }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
                    row.addView(Button(this@MainActivity).apply {
                        text = "اتصال"
                        setOnClickListener { confirmConnectToServer(server) }
                    })
                    serverList.addView(row)
                    serverList.addView(View(this@MainActivity).apply {
                        setBackgroundColor(0xFFE0E0E0.toInt())
                    }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 1))
                }

                val successText = report.successfulSources.joinToString("، ") {
                    "${sourceLabel(it.sourceAddress)} (${it.serverCount})"
                }
                val failureText = if (report.failedSources.isEmpty()) "" else "\nمنابع ناموفق: " +
                    report.failedSources.joinToString("؛ ") {
                        "${sourceLabel(it.sourceAddress)} (${it.reason})"
                    }
                status.text = "تعداد سرورهای یکتا: ${servers.size} (نمایش حداکثر ۱۰۰ مورد)\n" +
                    "منابع موفق: ${report.successfulSources.size} از ${sources.size}\n" +
                    "دریافت موفق از: $successText" + failureText + "\nآخرین دریافت: همین حالا"
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                val oldListNote = if (servers.isNotEmpty()) "\nفهرست قبلی (${servers.size} سرور) حفظ شده است." else ""
                status.text = "به‌روزرسانی فهرست ناموفق بود.\n${error.localizedMessage ?: "خطای نامشخص"}$oldListNote\n\nنشانی منابع و اتصال اینترنت را بررسی کن."
            }
        }
    }

    private fun connectBestServer() {
        val best = servers.firstOrNull()
        if (best == null) {
            status.text = "ابتدا فهرست سرورها را به‌روزرسانی کن."
            return
        }
        confirmConnectToServer(best)
    }

    private fun showBestServer() {
        val best = servers.firstOrNull()
        if (best == null) {
            status.text = "ابتدا فهرست سرورها را به‌روزرسانی کن."
            return
        }
        status.text = "سرور پیشنهادی: ${best.country} (${best.ip})\nبرای شروع تونل، دکمهٔ اتصال کنار سرور را بزن."
    }

    private fun confirmConnectToServer(server: VpnServer) {
        AlertDialog.Builder(this)
            .setTitle("اتصال به سرور VPN")
            .setMessage(
                "کشور: ${server.country}\nIP: ${server.ip}\n\n" +
                    "سرورهای VPN Gate عمومی و داوطلبانه هستند؛ اپراتور سرور ممکن است فرادادهٔ اتصال را ثبت کند. برای حساب‌های حساس و عملیات بانکی از سرور ناشناس استفاده نکن.\n\n" +
                    "برای اتصال، برنامهٔ OpenVPN for Android باید روی گوشی نصب باشد."
            )
            .setNegativeButton("انصراف", null)
            .setPositiveButton("اتصال") { _, _ -> vpnController.connect(server.configOvpn) }
            .show()
    }

    private fun showEngineInstallDialog() {
        AlertDialog.Builder(this)
            .setTitle("موتور یا رابط OpenVPN در دسترس نیست")
            .setMessage(
                "برای ایجاد تونل واقعی، برنامهٔ OpenVPN for Android با شناسهٔ de.blinkt.openvpn باید نصب و به‌روز باشد و رابط API آن قابل دسترسی باشد. برنامهٔ vpn ras333kh سرورها و کانفیگ را مدیریت می‌کند و از API موتور برای شروع/قطع اتصال و دریافت وضعیت استفاده می‌کند."
            )
            .setNegativeButton("فعلاً نه", null)
            .setPositiveButton("دریافت از F-Droid") { _, _ ->
                openExternalUrl("https://f-droid.org/packages/de.blinkt.openvpn/")
            }
            .show()
    }

    private fun openExternalUrl(url: String) {
        runCatching { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))) }
            .onFailure { Toast.makeText(this, "بازکردن نشانی ممکن نشد.", Toast.LENGTH_LONG).show() }
    }

    private fun showDailyMailSubscriptionChoices() {
        AlertDialog.Builder(this)
            .setTitle("دریافت ایمیل آدرس آینه‌ها")
            .setMessage(
                "VPN Gate پس از عضویت، آدرس آینه‌های تازه را روزی سه بار تقریباً هر ۸ ساعت ایمیل می‌کند. نسخهٔ رسمی HTTPS امن‌تر است. صفحهٔ آینه‌ای که با HTTP کار می‌کند رمزنگاری ندارد؛ در آن فقط ایمیل را وارد کن و هرگز رمز Gmail را وارد نکن."
            )
            .setNegativeButton("نسخهٔ آینه‌ای ارسالی (HTTP)") { _, _ ->
                openExternalUrl("http://150.40.105.20:16086/en/mail.aspx")
            }
            .setPositiveButton("نسخهٔ رسمی امن (HTTPS)") { _, _ ->
                openExternalUrl("https://www.vpngate.net/en/mail.aspx")
            }
            .setNeutralButton("بستن", null)
            .show()
    }

    private fun showPasteMirrorEmailDialog(initialText: String = "") {
        val input = EditText(this).apply {
            setText(initialText)
            minLines = 5
            maxLines = 12
            gravity = Gravity.TOP or Gravity.START
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE
            hint = "متن ایمیل VPN Gate را اینجا جای‌گذاری کن…"
            setPadding(20, 16, 20, 16)
        }
        AlertDialog.Builder(this)
            .setTitle("واردکردن ایمیل آینه‌های روزانه")
            .setMessage("متن ایمیل یا لینک‌های داخل آن را از Gmail کپی کن و اینجا قرار بده.")
            .setView(input)
            .setNegativeButton("انصراف", null)
            .setPositiveButton("استخراج آدرس‌ها") { _, _ -> processSharedMirrorText(input.text.toString()) }
            .show()
    }

    private fun extractSharedText(sourceIntent: Intent?): String? {
        if (sourceIntent?.action != Intent.ACTION_SEND) return null
        val text = sourceIntent.getStringExtra(Intent.EXTRA_TEXT).orEmpty()
        val subject = sourceIntent.getStringExtra(Intent.EXTRA_SUBJECT).orEmpty()
        return listOf(subject, text).filter { it.isNotBlank() }.joinToString("\n").takeIf { it.isNotBlank() }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        extractSharedText(intent)?.let(::processSharedMirrorText)
    }

    private fun processSharedMirrorText(text: String) {
        val candidates = repository.extractMirrorAddresses(text)
        if (candidates.isEmpty()) {
            AlertDialog.Builder(this)
                .setTitle("آدرس آینه پیدا نشد")
                .setMessage("لینک ایمیل باید شبیه http://HOST:PORT/en/ باشد؛ خود صفحهٔ mail.aspx فقط فرم عضویت است.")
                .setPositiveButton("جای‌گذاری متن ایمیل") { _, _ -> showPasteMirrorEmailDialog(text) }
                .setNegativeButton("بستن", null)
                .show()
            return
        }
        showMirrorCandidatesDialog(candidates)
    }

    private fun showMirrorCandidatesDialog(candidates: List<String>) {
        val saved = SourceAddressStore.getApprovedSources(preferences, repository)
        val fresh = candidates.filterNot { candidate -> saved.any { it.equals(candidate, true) } }
        if (fresh.isEmpty()) {
            Toast.makeText(this, "همهٔ آدرس‌های ایمیل قبلاً ذخیره شده‌اند.", Toast.LENGTH_LONG).show()
            return
        }
        AlertDialog.Builder(this)
            .setTitle("آینه‌های پیدا‌شده: ${fresh.size}")
            .setMessage(
                fresh.joinToString("\n") + "\n\nاین آدرس‌ها اضافه شوند؟ آینه‌های HTTP رمزنگاری نشده‌اند؛ فقط لینک‌های دریافتی از ایمیل مورداعتماد را تأیید کن."
            )
            .setNegativeButton("انصراف", null)
            .setPositiveButton("تأیید و افزودن") { _, _ ->
                var added = 0
                for (candidate in fresh) {
                    if (SourceAddressStore.getApprovedSources(preferences, repository).size >= SourceAddressStore.MAX_SOURCES) break
                    runCatching { SourceAddressStore.addAndSelectSource(preferences, repository, candidate); added++ }
                }
                sourceUrlInput.setText(SourceAddressStore.getPrimarySource(preferences))
                Toast.makeText(this, "$added آدرس آینه ذخیره شد.", Toast.LENGTH_LONG).show()
                if (added > 0) refreshServers()
            }
            .show()
    }

    private fun discoverOfficialMirrors() {
        status.text = "در حال بررسی فهرست رسمی آینه‌های VPN Gate…"
        lifecycleScope.launch {
            try {
                val candidates = repository.discoverMirrorAddressesFromOfficialDirectory()
                status.text = "${candidates.size} آینه از فهرست رسمی پیدا شد؛ برای ذخیره تأیید کن."
                showMirrorCandidatesDialog(candidates)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                status.text = "فهرست رسمی آینه‌ها در دسترس نبود: ${error.localizedMessage ?: "خطای شبکه"}\nمی‌توانی متن ایمیل روزانهٔ VPN Gate را از Gmail وارد کنی."
            }
        }
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        if (::vpnController.isInitialized && vpnController.onActivityResult(requestCode, resultCode)) return
        super.onActivityResult(requestCode, resultCode, data)
    }

    override fun onDestroy() {
        refreshJob?.cancel()
        if (::vpnController.isInitialized) vpnController.release()
        super.onDestroy()
    }
}
