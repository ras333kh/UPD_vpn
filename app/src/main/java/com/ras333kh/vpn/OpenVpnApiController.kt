package com.ras333kh.vpn

import android.app.Activity
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import androidx.appcompat.app.AppCompatActivity
import de.blinkt.openvpn.api.IOpenVPNAPIService
import de.blinkt.openvpn.api.IOpenVPNStatusCallback
import java.util.Locale

/**
 * Lifecycle-aware controller for the separately installed OpenVPN for Android engine.
 * The API permission and Android VPN consent are requested only after the user asks to
 * connect/disconnect. A successful startVPN() call is never reported as CONNECTED;
 * that state is accepted only from the engine's status callback.
 */
class OpenVpnApiController(
    private val activity: AppCompatActivity,
    private val onStatus: (String) -> Unit,
    private val onEngineMissing: () -> Unit
) {
    companion object {
        private const val OPENVPN_PACKAGE = "de.blinkt.openvpn"
        private const val REQUEST_API_PERMISSION = 8241
        private const val REQUEST_VPN_PERMISSION = 8242
        private const val BIND_TIMEOUT_MS = 15_000L
        private const val CONNECT_TIMEOUT_MS = 75_000L
    }

    private val mainHandler = Handler(Looper.getMainLooper())
    private var service: IOpenVPNAPIService? = null
    private var isBound = false
    private var callbackRegistered = false
    private var apiPermissionRequestInFlight = false
    private var vpnPermissionRequestInFlight = false
    private var pendingConfig: String? = null
    private var pendingDisconnect = false
    private var released = false

    private val bindTimeout = Runnable {
        if (service == null && isBound) {
            pendingConfig = null
            pendingDisconnect = false
            onStatus("ارتباط با سرویس OpenVPN در زمان مقرر برقرار نشد. برنامهٔ موتور را باز کن و دوباره تلاش کن.")
            unbindQuietly()
        }
    }
    private val connectTimeout = Runnable {
        onStatus("هنوز تأیید اتصال از موتور دریافت نشده است. وضعیت واقعی اتصال مشخص نیست؛ پیام‌های OpenVPN را بررسی کن.")
    }

    private val statusCallback = object : IOpenVPNStatusCallback.Stub() {
        override fun newStatus(uuid: String?, state: String?, message: String?, level: String?) {
            mainHandler.post {
                if (released || activity.isFinishing) return@post
                val normalizedState = state?.trim()?.uppercase(Locale.ROOT).orEmpty()
                val details = listOfNotNull(message, level)
                    .filter { it.isNotBlank() }
                    .distinct()
                    .joinToString(" | ")
                when (normalizedState) {
                    "CONNECTED" -> {
                        mainHandler.removeCallbacks(connectTimeout)
                        onStatus("اتصال VPN برقرار شد ✓${if (details.isBlank()) "" else "\n$details"}")
                    }
                    "DISCONNECTED" -> {
                        mainHandler.removeCallbacks(connectTimeout)
                        onStatus("اتصال VPN قطع است.${if (details.isBlank()) "" else "\n$details"}")
                    }
                    "CONNECTING", "TCP_CONNECT", "WAIT", "AUTH", "GET_CONFIG", "ASSIGN_IP", "RECONNECTING" ->
                        onStatus("وضعیت موتور: $normalizedState${if (details.isBlank()) "" else "\n$details"}")
                    else -> onStatus(
                        listOf(normalizedState, details).filter { it.isNotBlank() }.joinToString(" | ")
                            .ifBlank { "وضعیت جدیدی از موتور دریافت شد." }
                    )
                }
            }
        }
    }

    private val connection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, binder: IBinder?) {
            mainHandler.removeCallbacks(bindTimeout)
            if (released) {
                unbindQuietly()
                return
            }
            if (binder == null) {
                onStatus("موتور OpenVPN پاسخ معتبر ارسال نکرد.")
                unbindQuietly()
                return
            }
            service = IOpenVPNAPIService.Stub.asInterface(binder)
            if (service == null) {
                onStatus("رابط کنترلی موتور OpenVPN در دسترس نیست.")
                unbindQuietly()
                return
            }
            if (pendingConfig != null || pendingDisconnect) requestApiPermissionOrContinue()
            else onStatus("موتور OpenVPN پیدا شد؛ برای شروع اتصال، یک سرور انتخاب کن.")
        }

        override fun onServiceDisconnected(name: ComponentName?) {
            service = null
            callbackRegistered = false
            apiPermissionRequestInFlight = false
            vpnPermissionRequestInFlight = false
            mainHandler.removeCallbacks(connectTimeout)
            onStatus("ارتباط با موتور OpenVPN قطع شد.")
        }

        override fun onBindingDied(name: ComponentName?) {
            service = null
            callbackRegistered = false
            unbindQuietly()
            onStatus("اتصال سرویس OpenVPN از بین رفت؛ برنامهٔ موتور را دوباره باز و اتصال را تکرار کن.")
        }

        override fun onNullBinding(name: ComponentName?) {
            service = null
            unbindQuietly()
            onStatus("سرویس OpenVPN پاسخ خالی داد؛ نسخهٔ موتور را بررسی کن.")
        }
    }

    fun connect(configText: String) {
        val sanitized = try {
            VpnConfigSanitizer.sanitize(configText)
        } catch (error: Exception) {
            onStatus("کانفیگ برای اتصال پذیرفته نشد: ${error.localizedMessage ?: "ساختار نامعتبر"}")
            return
        }
        pendingConfig = sanitized
        pendingDisconnect = false
        mainHandler.removeCallbacks(connectTimeout)
        if (!ensureBound()) return
        service?.let { requestApiPermissionOrContinue() }
            ?: onStatus("در حال برقراری ارتباط با موتور OpenVPN…")
    }

    fun disconnect() {
        pendingConfig = null
        pendingDisconnect = true
        mainHandler.removeCallbacks(connectTimeout)
        if (!ensureBound()) return
        service?.let { requestApiPermissionOrContinue() }
            ?: onStatus("در حال آماده‌سازی قطع اتصال…")
    }

    private fun ensureBound(): Boolean {
        if (released) return false
        if (service != null || isBound) return true
        val intent = Intent(IOpenVPNAPIService::class.java.name).setPackage(OPENVPN_PACKAGE)
        isBound = try {
            activity.bindService(intent, connection, Context.BIND_AUTO_CREATE)
        } catch (error: Exception) {
            onStatus("اتصال به موتور OpenVPN ممکن نشد: ${error.localizedMessage ?: error.javaClass.simpleName}")
            false
        }
        if (!isBound) {
            onEngineMissing()
            return false
        }
        mainHandler.removeCallbacks(bindTimeout)
        mainHandler.postDelayed(bindTimeout, BIND_TIMEOUT_MS)
        return true
    }

    fun onActivityResult(requestCode: Int, resultCode: Int): Boolean {
        when (requestCode) {
            REQUEST_API_PERMISSION -> {
                apiPermissionRequestInFlight = false
                if (resultCode == Activity.RESULT_OK) onApiPermissionReady()
                else cancelPendingOperation("مجوز کنترل OpenVPN داده نشد.")
                return true
            }
            REQUEST_VPN_PERMISSION -> {
                vpnPermissionRequestInFlight = false
                if (resultCode == Activity.RESULT_OK) startPendingConfig()
                else cancelPendingOperation("مجوز ایجاد اتصال VPN لغو شد.")
                return true
            }
        }
        return false
    }

    private fun requestApiPermissionOrContinue() {
        val api = service ?: return
        if (apiPermissionRequestInFlight) return
        try {
            val permissionIntent = api.prepare(activity.packageName)
            if (permissionIntent != null) {
                apiPermissionRequestInFlight = true
                onStatus("برای اجازهٔ کنترل موتور OpenVPN، درخواست مجوز را تأیید کن.")
                activity.startActivityForResult(permissionIntent, REQUEST_API_PERMISSION)
            } else {
                onApiPermissionReady()
            }
        } catch (error: Exception) {
            apiPermissionRequestInFlight = false
            cancelPendingOperation("درخواست مجوز موتور ناموفق بود: ${error.localizedMessage ?: error.javaClass.simpleName}")
        }
    }

    private fun onApiPermissionReady() {
        val api = service ?: run {
            cancelPendingOperation("سرویس OpenVPN پیش از دریافت مجوز قطع شد.")
            return
        }
        if (!callbackRegistered) {
            try {
                api.registerStatusCallback(statusCallback)
                callbackRegistered = true
            } catch (error: Exception) {
                onStatus("دریافت وضعیت لحظه‌ای موتور فعال نشد: ${error.localizedMessage ?: error.javaClass.simpleName}")
            }
        }

        if (pendingDisconnect) {
            performDisconnect(api)
        } else if (pendingConfig != null) {
            requestVpnPermissionAndStart()
        } else {
            onStatus("موتور OpenVPN آمادهٔ اتصال است.")
        }
    }

    private fun requestVpnPermissionAndStart() {
        if (vpnPermissionRequestInFlight) return
        try {
            val permissionIntent = service?.prepareVPNService()
            if (permissionIntent != null) {
                vpnPermissionRequestInFlight = true
                onStatus("برای ایجاد تونل، مجوز VPN اندروید را تأیید کن.")
                activity.startActivityForResult(permissionIntent, REQUEST_VPN_PERMISSION)
            } else {
                startPendingConfig()
            }
        } catch (error: Exception) {
            vpnPermissionRequestInFlight = false
            cancelPendingOperation("آماده‌سازی اتصال ناموفق بود: ${error.localizedMessage ?: error.javaClass.simpleName}")
        }
    }

    private fun startPendingConfig() {
        val config = pendingConfig ?: return
        val api = service ?: run {
            cancelPendingOperation("موتور OpenVPN قطع شده است؛ دوباره تلاش کن.")
            return
        }
        mainHandler.removeCallbacks(connectTimeout)
        mainHandler.postDelayed(connectTimeout, CONNECT_TIMEOUT_MS)
        try {
            api.startVPN(config)
            pendingConfig = null
            pendingDisconnect = false
            onStatus("درخواست اتصال به موتور ارسال شد؛ در انتظار تأیید واقعی تونل…")
        } catch (error: Exception) {
            mainHandler.removeCallbacks(connectTimeout)
            cancelPendingOperation("شروع تونل VPN ناموفق بود: ${error.localizedMessage ?: error.javaClass.simpleName}")
        }
    }

    private fun performDisconnect(api: IOpenVPNAPIService) {
        try {
            api.disconnect()
            pendingDisconnect = false
            onStatus("درخواست قطع اتصال به موتور ارسال شد؛ در انتظار وضعیت نهایی…")
        } catch (error: Exception) {
            cancelPendingOperation("قطع اتصال انجام نشد: ${error.localizedMessage ?: error.javaClass.simpleName}")
        }
    }

    private fun cancelPendingOperation(message: String) {
        pendingConfig = null
        pendingDisconnect = false
        apiPermissionRequestInFlight = false
        vpnPermissionRequestInFlight = false
        mainHandler.removeCallbacks(connectTimeout)
        onStatus(message)
    }

    private fun unbindQuietly() {
        mainHandler.removeCallbacks(bindTimeout)
        if (callbackRegistered) runCatching { service?.unregisterStatusCallback(statusCallback) }
        if (isBound) runCatching { activity.unbindService(connection) }
        isBound = false
        service = null
        callbackRegistered = false
        apiPermissionRequestInFlight = false
        vpnPermissionRequestInFlight = false
    }

    fun release() {
        if (released) return
        released = true
        mainHandler.removeCallbacks(bindTimeout)
        mainHandler.removeCallbacks(connectTimeout)
        val api = service
        if (api != null && callbackRegistered) runCatching { api.unregisterStatusCallback(statusCallback) }
        if (isBound) runCatching { activity.unbindService(connection) }
        service = null
        isBound = false
        callbackRegistered = false
        pendingConfig = null
        pendingDisconnect = false
        apiPermissionRequestInFlight = false
        vpnPermissionRequestInFlight = false
    }
}
