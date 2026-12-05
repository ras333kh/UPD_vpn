package com.ras333kh.vpn

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import kotlinx.coroutines.CancellationException
import java.io.IOException

class ServerUpdateWorker(appContext: Context, params: WorkerParameters) : CoroutineWorker(appContext, params) {
    override suspend fun doWork(): Result = try {
        val preferences = applicationContext.getSharedPreferences(AppSettings.PREFS_NAME, Context.MODE_PRIVATE)
        val repository = VpnGateRepository()
        val sources = SourceAddressStore.getApprovedSources(preferences, repository)
        val report = repository.fetchServersFromSources(sources)
        if (report.servers.isEmpty()) {
            val details = report.failedSources.joinToString("؛ ") { "${it.sourceAddress}: ${it.reason}" }
            throw IOException(details.ifBlank { "از هیچ‌یک از منابع تأییدشده سروری دریافت نشد." })
        }
        val summary = report.servers
            .sortedWith(compareByDescending<VpnServer> { it.score }.thenBy { it.pingMs }.thenByDescending { it.speedBps })
            .take(200)
            .joinToString("\n") { server ->
                listOf(server.ip, server.country, server.pingMs.toString(), server.speedBps.toString(), server.score.toString())
                    .joinToString("|")
            }
        preferences.edit()
            .putString(AppSettings.SERVER_SUMMARY_KEY, summary)
            .putLong(AppSettings.LAST_UPDATE_KEY, System.currentTimeMillis())
            .apply()
        Result.success()
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        if (runAttemptCount < 3) Result.retry() else Result.failure()
    }
}
