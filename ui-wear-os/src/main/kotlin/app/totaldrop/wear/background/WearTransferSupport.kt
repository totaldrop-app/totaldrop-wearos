// SPDX-FileCopyrightText: 2026 The TotalDrop Contributors
// SPDX-License-Identifier: GPL-3.0-or-later

package app.totaldrop.wear.background

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.Uri
import android.net.wifi.WifiManager
import android.os.PowerManager
import androidx.concurrent.futures.await
import androidx.core.app.NotificationCompat
import androidx.wear.ongoing.OngoingActivity
import androidx.wear.ongoing.Status
import androidx.wear.remote.interactions.RemoteActivityHelper
import app.totaldrop.wear.MainActivity
import app.totaldrop.wear.R
import java.io.Closeable
import java.net.URI
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Wear OS high-bandwidth network + bounded lock manager (ADR 0029):
 * - Requests temporary Watch Wi-Fi (`TRANSPORT_WIFI`) during active transfers so
 *   payloads do not crawl over the phone Bluetooth proxy.
 * - Acquires a bounded partial WakeLock and high-perf WifiLock (capped at 30 minutes)
 *   and releases all network/power handles unconditionally on [close].
 * - Synchronizes network callbacks against [close] so an asynchronous `onAvailable`
 *   delivery can never bind the process to a stale network after transfer teardown.
 */
class WearHighBandwidthNetwork(context: Context) : Closeable {
    private val appContext = context.applicationContext
    private val connectivity =
        appContext.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
    private val wifiManager =
        appContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
    private val powerManager =
        appContext.getSystemService(Context.POWER_SERVICE) as? PowerManager

    private val lock = Any()
    private val closed = AtomicBoolean(false)
    private var networkCallback: ConnectivityManager.NetworkCallback? = null
    private var wifiLock: WifiManager.WifiLock? = null
    private var wakeLock: PowerManager.WakeLock? = null

    fun acquire() {
        synchronized(lock) {
            if (closed.get()) return
            runCatching {
                val request = NetworkRequest.Builder()
                    .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
                    .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                    .build()
                val callback = object : ConnectivityManager.NetworkCallback() {
                    override fun onAvailable(network: Network) {
                        synchronized(lock) {
                            if (closed.get()) return
                            connectivity?.bindProcessToNetwork(network)
                        }
                    }

                    override fun onLost(network: Network) {
                        synchronized(lock) {
                            if (closed.get()) return
                            connectivity?.bindProcessToNetwork(null)
                        }
                    }
                }
                networkCallback = callback
                connectivity?.requestNetwork(request, callback, WIFI_REQUEST_TIMEOUT_MS)
            }
            runCatching {
                val wl = wifiManager?.createWifiLock(
                    WifiManager.WIFI_MODE_FULL_LOW_LATENCY,
                    "TotalDropWear:TransferWifi",
                )?.apply {
                    setReferenceCounted(false)
                    acquire()
                }
                wifiLock = wl
            }
            runCatching {
                val pl = powerManager?.newWakeLock(
                    PowerManager.PARTIAL_WAKE_LOCK,
                    "TotalDropWear:TransferWake",
                )?.apply {
                    setReferenceCounted(false)
                    acquire(MAX_WAKELOCK_MS)
                }
                wakeLock = pl
            }
        }
    }

    override fun close() {
        synchronized(lock) {
            if (!closed.compareAndSet(false, true)) return
            runCatching { connectivity?.bindProcessToNetwork(null) }
            networkCallback?.let { cb ->
                runCatching { connectivity?.unregisterNetworkCallback(cb) }
            }
            networkCallback = null
            wifiLock?.let { lockRef ->
                runCatching { if (lockRef.isHeld) lockRef.release() }
            }
            wifiLock = null
            wakeLock?.let { lockRef ->
                runCatching { if (lockRef.isHeld) lockRef.release() }
            }
            wakeLock = null
        }
    }

    companion object {
        private const val WIFI_REQUEST_TIMEOUT_MS = 10_000
        private const val MAX_WAKELOCK_MS = 30L * 60L * 1000L
    }
}

/**
 * Non-exported receiver (`android:exported="false"`) handling the notification's
 * Stop Transfer action. Validates an unguessable per-process `SecureRandom` token
 * in constant time so no external app can forge transfer cancellation.
 */
class WearStopTransferReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        if (intent?.action != WearTransferJobService.ACTION_STOP_TRANSFER) return
        val suppliedToken = intent.getStringExtra(WearTransferJobService.EXTRA_STOP_TOKEN)
        if (!WearTransferJobService.isValidStopToken(suppliedToken)) return
        WearTransferJobService.dispatchUserStopRequested()
    }
}

/**
 * ADR 0010 User-Initiated Data Transfer Job (`minSdk = 34`, Wear OS 5+):
 * keeps active watch transfers alive when the wrist lowers or the user leaves the app,
 * exposing an Ongoing Activity indicator on the watch face and a Stop action notification
 * without requiring a Play Console `dataSync` foreground service declaration.
 */
class WearTransferJobService : JobService() {
    override fun onStartJob(params: JobParameters): Boolean {
        val channelName = activeChannelName
        val title = activeTitle
        val body = activeBody
        val stopLabel = activeStopLabel
        ensureChannel(this, channelName)
        val notification = buildTransferNotification(this, title, body, stopLabel)
        setNotification(
            params,
            NOTIFICATION_ID,
            notification,
            JOB_END_NOTIFICATION_POLICY_REMOVE,
        )
        runningParams = params
        runningService = this
        return true
    }

    override fun onStopJob(params: JobParameters): Boolean {
        runningParams = null
        runningService = null
        onSystemStopRequested?.invoke()
        return false
    }

    companion object {
        const val ACTION_STOP_TRANSFER = "app.totaldrop.wear.ACTION_STOP_TRANSFER"
        const val EXTRA_STOP_TOKEN = "app.totaldrop.wear.EXTRA_STOP_TOKEN"
        private const val CHANNEL_ID = "totaldrop_wear_transfers"
        private const val JOB_ID = 30_001
        private const val NOTIFICATION_ID = 30_002

        internal val processStopToken: String = generateProcessStopToken()

        @Volatile
        private var runningService: WearTransferJobService? = null

        @Volatile
        private var runningParams: JobParameters? = null

        @Volatile
        private var activeChannelName: String = "Transfers"

        @Volatile
        private var activeTitle: String = "TotalDrop"

        @Volatile
        private var activeBody: String = "Keeps going while you use other apps."

        @Volatile
        private var activeStopLabel: String = "Stop"

        @Volatile
        var onSystemStopRequested: (() -> Unit)? = null

        @Volatile
        var onUserStopRequested: (() -> Unit)? = null

        private fun generateProcessStopToken(): String {
            val bytes = ByteArray(32)
            SecureRandom().nextBytes(bytes)
            return bytes.joinToString(separator = "") { b -> "%02x".format(b) }
        }

        fun isValidStopToken(candidate: String?): Boolean {
            if (candidate.isNullOrEmpty()) return false
            val expected = processStopToken.toByteArray(Charsets.UTF_8)
            val actual = candidate.toByteArray(Charsets.UTF_8)
            return MessageDigest.isEqual(expected, actual)
        }

        internal fun dispatchUserStopRequested() {
            onUserStopRequested?.invoke() ?: onSystemStopRequested?.invoke()
        }

        fun schedule(
            context: Context,
            channelName: String,
            title: String,
            body: String,
            stopLabel: String,
        ) {
            activeChannelName = channelName
            activeTitle = title
            activeBody = body
            activeStopLabel = stopLabel
            val scheduler = context.getSystemService(JobScheduler::class.java) ?: return
            val info = JobInfo.Builder(
                JOB_ID,
                ComponentName(context, WearTransferJobService::class.java),
            )
                .setUserInitiated(true)
                .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
                .setEstimatedNetworkBytes(1_048_576L, 1_048_576L)
                .build()
            runCatching { scheduler.schedule(info) }
        }

        fun finish(context: Context) {
            val svc = runningService
            val params = runningParams
            runningService = null
            runningParams = null
            if (svc != null && params != null) {
                runCatching { svc.jobFinished(params, false) }
            }
            val scheduler = context.getSystemService(JobScheduler::class.java)
            runCatching { scheduler?.cancel(JOB_ID) }
        }

        private fun ensureChannel(context: Context, channelName: String) {
            val nm = context.getSystemService(NotificationManager::class.java) ?: return
            val channel = NotificationChannel(
                CHANNEL_ID,
                channelName,
                NotificationManager.IMPORTANCE_LOW,
            ).apply {
                setShowBadge(false)
            }
            nm.createNotificationChannel(channel)
        }

        private fun buildTransferNotification(
            context: Context,
            title: String,
            body: String,
            stopLabel: String,
        ): Notification {
            val openIntent = PendingIntent.getActivity(
                context,
                0,
                Intent(context, MainActivity::class.java).apply {
                    flags = Intent.FLAG_ACTIVITY_SINGLE_TOP
                },
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
            val stopIntent = PendingIntent.getBroadcast(
                context,
                1,
                Intent(context, WearStopTransferReceiver::class.java).apply {
                    action = ACTION_STOP_TRANSFER
                    putExtra(EXTRA_STOP_TOKEN, processStopToken)
                },
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
            val builder = NotificationCompat.Builder(context, CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_beam_drop_monochrome)
                .setContentTitle(title)
                .setContentText(body)
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .setCategory(NotificationCompat.CATEGORY_PROGRESS)
                .setContentIntent(openIntent)
                .addAction(0, stopLabel, stopIntent)

            val ongoingStatus = Status.Builder()
                .addTemplate(title)
                .build()
            OngoingActivity.Builder(context, NOTIFICATION_ID, builder)
                .setStaticIcon(R.drawable.ic_beam_drop_monochrome)
                .setTouchIntent(openIntent)
                .setStatus(ongoingStatus)
                .build()
                .apply(context)

            return builder.build()
        }
    }
}

/**
 * Zero-GMS optional phone handoff using Apache-2.0 `androidx.wear:wear-remote-interactions`.
 * Never invokes proprietary `play-services-wearable` APIs.
 */
object WearPhoneHandoff {
    private const val MAX_HANDOFF_URL_CHARS = 2048

    /**
     * Strictly validates an untrusted received text string before offering or dispatching
     * a phone handoff: refuses any text flagged by Rust as containing hidden BiDi/control
     * characters (`shownHidden`), requires `https://` with a non-empty host, rejects
     * embedded userinfo (`@`), control/whitespace characters, and invalid ports.
     */
    fun isSafePhoneHandoffUrl(rawText: String, shownHidden: Boolean): String? {
        if (shownHidden) return null
        val trimmed = rawText.trim()
        if (trimmed.isEmpty() || trimmed.length > MAX_HANDOFF_URL_CHARS) return null
        if (trimmed.any { it.isWhitespace() || it.isISOControl() }) return null
        val parsed = runCatching { URI(trimmed) }.getOrNull() ?: return null
        if (parsed.scheme != "https") return null
        val host = parsed.host
        if (host.isNullOrBlank()) return null
        if (parsed.rawUserInfo != null) return null
        if (parsed.port != -1 && parsed.port !in 1..65535) return null
        return trimmed
    }

    suspend fun openUrlOnPairedPhone(context: Context, url: String): Boolean {
        val safeUrl = isSafePhoneHandoffUrl(url, shownHidden = false) ?: return false
        val uri = runCatching { Uri.parse(safeUrl) }.getOrNull() ?: return false
        if (uri.scheme != "https" || uri.host.isNullOrBlank()) return false
        return runCatching {
            val helper = RemoteActivityHelper(context)
            val intent = Intent(Intent.ACTION_VIEW)
                .addCategory(Intent.CATEGORY_BROWSABLE)
                .setData(uri)
            helper.startRemoteActivity(intent).await()
            true
        }.getOrDefault(false)
    }
}
