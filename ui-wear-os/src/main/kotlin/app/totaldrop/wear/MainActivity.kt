// SPDX-FileCopyrightText: 2026 The TotalDrop Contributors
// SPDX-License-Identifier: GPL-3.0-or-later

package app.totaldrop.wear

import android.content.Intent
import android.os.Bundle
import android.os.Environment
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.wear.ambient.AmbientLifecycleObserver
import app.totaldrop.wear.background.WearTransferJobService
import app.totaldrop.wear.theme.TotalDropWearTheme
import app.totaldrop.wear.tile.TotalDropTileService
import app.totaldrop.wear.ui.PendingWearLink
import app.totaldrop.wear.ui.TotalDropWearApp
import java.io.File
import java.util.Locale

/**
 * Standalone Google Wear OS entry point (`android.hardware.type.watch`, `standalone = true`).
 *
 * Security & Privacy Invariants (ADR 0029):
 * - Enforces `T19` explicit-intent validation (`WearLinkGuard.isSupportedReceiveLink`)
 *   before forwarding receive links to Rust `TransferCode::from_link`, never auto-connecting.
 * - Never accepts `ACTION_STOP_TRANSFER` on this exported activity; notification stop actions
 *   flow exclusively through the non-exported, token-authenticated `WearStopTransferReceiver`.
 * - Toggles `WindowManager.LayoutParams.FLAG_SECURE` whenever a transfer code, QR code,
 *   4-word verification phrase, entered draft secret, or received text note is displayed.
 * - Redacts secrets in Ambient / Always-On display transitions via `AmbientLifecycleObserver`.
 */
class MainActivity : ComponentActivity() {
    private val bridge: TotalDropWearBridge by lazy { JniTotalDropWearBridge() }
    private var incomingLinkState by mutableStateOf<PendingWearLink?>(null)
    private var tileRouteState by mutableStateOf<String?>(null)
    private var stopSignalState by mutableLongStateOf(0L)
    private var isAmbientState by mutableStateOf(false)
    private var linkSequence = 0L

    private val ambientCallback = object : AmbientLifecycleObserver.AmbientLifecycleCallback {
        override fun onEnterAmbient(ambientDetails: AmbientLifecycleObserver.AmbientDetails) {
            isAmbientState = true
        }

        override fun onExitAmbient() {
            isAmbientState = false
        }
    }

    private val ambientObserver by lazy { AmbientLifecycleObserver(this, ambientCallback) }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        lifecycle.addObserver(ambientObserver)
        WearTransferJobService.onUserStopRequested = {
            runOnUiThread {
                stopSignalState += 1L
            }
        }
        if (savedInstanceState == null) {
            consumeIntent(intent)
        }

        val downloadsDir = getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS)
            ?: File(filesDir, "Downloads").apply { mkdirs() }

        setContent {
            val l10n = remember {
                val prefs = Locale.getDefault().toLanguageTag()
                val numeric = Locale.getDefault(Locale.Category.FORMAT).toLanguageTag()
                bridge.l10nBundle(prefs, numeric)
            }
            TotalDropWearTheme(isRtl = l10n.rtl) {
                TotalDropWearApp(
                    bridge = bridge,
                    l10n = l10n,
                    downloadsDirectory = downloadsDir,
                    pendingLink = incomingLinkState,
                    onConsumePendingLink = { incomingLinkState = null },
                    initialRoute = tileRouteState,
                    onConsumeInitialRoute = { tileRouteState = null },
                    stopSignal = stopSignalState,
                    isAmbient = isAmbientState,
                    onSensitiveScreenChanged = ::updateSecureWindowFlag,
                )
            }
        }
    }

    override fun onDestroy() {
        WearTransferJobService.onUserStopRequested = null
        super.onDestroy()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        consumeIntent(intent)
    }

    override fun onPause() {
        super.onPause()
        // Redact sensitive content when wrist lowers or watch transitions to ambient/off.
        isAmbientState = true
    }

    override fun onResume() {
        super.onResume()
        if (!ambientObserver.isAmbient) {
            isAmbientState = false
        }
    }

    private fun updateSecureWindowFlag(secure: Boolean) {
        if (secure) {
            window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        } else {
            window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
        }
    }

    private fun consumeIntent(intent: Intent?) {
        if (intent == null) return
        if (intent.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY != 0) return

        val tileRoute = intent.getStringExtra(TotalDropTileService.EXTRA_TILE_ROUTE)
        if (tileRoute == TotalDropTileService.ROUTE_RECEIVE || tileRoute == TotalDropTileService.ROUTE_SEND) {
            tileRouteState = tileRoute
            return
        }

        if (intent.action != Intent.ACTION_VIEW) return
        val rawUri = intent.dataString ?: return
        if (!WearLinkGuard.isSupportedReceiveLink(rawUri)) return
        linkSequence += 1L
        incomingLinkState = PendingWearLink(id = linkSequence, rawUri = rawUri)
    }
}
