// SPDX-FileCopyrightText: 2026 The TotalDrop Contributors
// SPDX-License-Identifier: GPL-3.0-or-later

package app.totaldrop.wear.ui

import android.app.RemoteInput
import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.os.PersistableBundle
import android.view.inputmethod.EditorInfo
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.wear.compose.foundation.lazy.ScalingLazyColumn
import androidx.wear.compose.foundation.lazy.rememberScalingLazyListState
import androidx.wear.compose.material3.AppScaffold
import androidx.wear.compose.material3.Button
import androidx.wear.compose.material3.ButtonDefaults
import androidx.wear.compose.material3.Card
import androidx.wear.compose.material3.FilledTonalButton
import androidx.wear.compose.material3.LinearProgressIndicator
import androidx.wear.compose.material3.ListHeader
import androidx.wear.compose.material3.MaterialTheme
import androidx.wear.compose.material3.OutlinedButton
import androidx.wear.compose.material3.ScreenScaffold
import androidx.wear.compose.material3.SwitchButton
import androidx.wear.compose.material3.Text
import androidx.wear.compose.material3.TimeText
import androidx.wear.input.RemoteInputIntentHelper
import androidx.wear.input.wearableExtender
import app.totaldrop.wear.FloorPercent
import app.totaldrop.wear.TotalDropWearBridge
import app.totaldrop.wear.WearErrorKind
import app.totaldrop.wear.WearEventKind
import app.totaldrop.wear.WearIncomingOffer
import app.totaldrop.wear.WearL10nBundle
import app.totaldrop.wear.WearQrPairingCard
import app.totaldrop.wear.WearSendSession
import app.totaldrop.wear.WearStopperHandle
import app.totaldrop.wear.WearTransferError
import app.totaldrop.wear.background.WearHighBandwidthNetwork
import app.totaldrop.wear.background.WearPhoneHandoff
import app.totaldrop.wear.background.WearTransferJobService
import app.totaldrop.wear.computeFloorPercent
import app.totaldrop.wear.inscribedSquareDp
import app.totaldrop.wear.theme.BeamDropMark
import app.totaldrop.wear.theme.TotalDropWearColors
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.Locale

data class PendingWearLink(
    val id: Long,
    val rawUri: String,
)

enum class WearScreen {
    Home,
    Receive,
    Send,
    Settings,
}

sealed interface WearTransferStage {
    data object Idle : WearTransferStage
    data class Connecting(val label: String) : WearTransferStage
    data class OfferAwaitingDecision(val offer: WearIncomingOffer) : WearTransferStage
    data class WaitingPeer(val session: WearSendSession, val words: List<String> = emptyList()) :
        WearTransferStage
    data class Running(
        val isSending: Boolean,
        val done: Long,
        val total: Long,
        val words: List<String>,
    ) : WearTransferStage
    data class DoneFiles(val isSending: Boolean, val filesOk: Long, val bytes: Long) :
        WearTransferStage
    data class DoneText(val rawText: String, val bytes: Long) : WearTransferStage
    data class Failed(val error: WearTransferError) : WearTransferStage
}

/**
 * Determines whether FLAG_SECURE must be enabled on the watch window (ADR 0029):
 * protects transfer codes, QR codes, 4-word verification phrases, and received text notes
 * from appearing in Recents thumbnails or screen captures.
 */
fun stageRequiresSecureWindow(stage: WearTransferStage): Boolean = when (stage) {
    is WearTransferStage.OfferAwaitingDecision,
    is WearTransferStage.WaitingPeer,
    is WearTransferStage.Running,
    is WearTransferStage.DoneText,
    -> true
    else -> false
}

/**
 * Full window-privacy check (ADR 0029): protects active sensitive stages as well as
 * `Idle` entry screens whenever a transfer code or outbound note draft is present.
 */
fun shouldEnableSecureWindow(
    stage: WearTransferStage,
    screen: WearScreen,
    receiveCodeInput: String,
    sendNoteDraft: String,
): Boolean {
    if (stageRequiresSecureWindow(stage)) return true
    if (stage is WearTransferStage.Idle) {
        if (screen == WearScreen.Receive && receiveCodeInput.isNotBlank()) return true
        if (screen == WearScreen.Send && sendNoteDraft.isNotBlank()) return true
    }
    return false
}

/**
 * Ambient / Always-On display redaction check (ADR 0029): redacts every non-Idle
 * transfer stage as well as `Idle` entry screens holding a code or draft note.
 */
fun shouldRedactAmbient(
    stage: WearTransferStage,
    screen: WearScreen,
    receiveCodeInput: String,
    sendNoteDraft: String,
): Boolean = stage !is WearTransferStage.Idle ||
    (screen == WearScreen.Receive && receiveCodeInput.isNotBlank()) ||
    (screen == WearScreen.Send && sendNoteDraft.isNotBlank())

/**
 * Active-session isolation guard (T19): incoming links must never overwrite an active
 * transfer, an unanswered incoming offer, or an in-memory received text note.
 */
fun canAcceptIncomingLink(stage: WearTransferStage): Boolean = when (stage) {
    WearTransferStage.Idle,
    is WearTransferStage.DoneFiles,
    is WearTransferStage.Failed,
    -> true
    else -> false
}

@Composable
fun TotalDropWearApp(
    bridge: TotalDropWearBridge,
    l10n: WearL10nBundle,
    downloadsDirectory: File,
    pendingLink: PendingWearLink?,
    onConsumePendingLink: () -> Unit,
    initialRoute: String?,
    onConsumeInitialRoute: () -> Unit,
    stopSignal: Long,
    isAmbient: Boolean,
    onSensitiveScreenChanged: (Boolean) -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val prefsCsv = remember { Locale.getDefault().toLanguageTag() }
    val numericTag = remember { Locale.getDefault(Locale.Category.FORMAT).toLanguageTag() }

    var screen by remember { mutableStateOf(WearScreen.Home) }
    var stage by remember { mutableStateOf<WearTransferStage>(WearTransferStage.Idle) }
    var receiveCodeInput by remember { mutableStateOf("") }
    var receiveCodeError by remember { mutableStateOf<String?>(null) }
    var sendNoteDraft by remember { mutableStateOf("") }
    var linkBusyBanner by remember { mutableStateOf<String?>(null) }
    var privacyMode by remember { mutableStateOf(false) }
    var strongCode by remember { mutableStateOf(false) }
    var serverUrl by remember { mutableStateOf(bridge.defaultServer()) }

    var activeStopper by remember { mutableStateOf<WearStopperHandle?>(null) }
    var activeJob by remember { mutableStateOf<Job?>(null) }
    var activeNetwork by remember { mutableStateOf<WearHighBandwidthNetwork?>(null) }
    var pendingOffer by remember { mutableStateOf<WearIncomingOffer?>(null) }
    var pendingSendSession by remember { mutableStateOf<WearSendSession?>(null) }

    fun disposePendingHandles() {
        pendingOffer?.let { offer ->
            pendingOffer = null
            bridge.disposeOffer(offer)
        }
        pendingSendSession?.let { session ->
            pendingSendSession = null
            bridge.disposeSendSession(session)
        }
    }

    fun releaseTransferResources() {
        activeJob?.cancel()
        activeJob = null
        disposePendingHandles()
        activeStopper?.close()
        activeStopper = null
        activeNetwork?.close()
        activeNetwork = null
        WearTransferJobService.finish(context)
    }

    fun stopActiveTransfer() {
        activeStopper?.stop()
        releaseTransferResources()
        stage = WearTransferStage.Idle
    }

    DisposableEffect(Unit) {
        WearTransferJobService.onSystemStopRequested = {
            activeStopper?.stop()
        }
        onDispose {
            WearTransferJobService.onSystemStopRequested = null
            releaseTransferResources()
        }
    }

    LaunchedEffect(stage, screen, receiveCodeInput, sendNoteDraft) {
        onSensitiveScreenChanged(
            shouldEnableSecureWindow(stage, screen, receiveCodeInput, sendNoteDraft),
        )
    }

    LaunchedEffect(stopSignal) {
        if (stopSignal > 0L) {
            stopActiveTransfer()
        }
    }

    LaunchedEffect(initialRoute) {
        when (initialRoute) {
            "receive" -> {
                if (canAcceptIncomingLink(stage)) {
                    screen = WearScreen.Receive
                }
                onConsumeInitialRoute()
            }
            "send" -> {
                if (canAcceptIncomingLink(stage)) {
                    screen = WearScreen.Send
                }
                onConsumeInitialRoute()
            }
        }
    }

    // Verified App Link / custom scheme intake (T19): strictly parsed in Rust, NEVER auto-connects.
    LaunchedEffect(pendingLink?.id) {
        val link = pendingLink ?: return@LaunchedEffect
        onConsumePendingLink()
        if (!canAcceptIncomingLink(stage)) {
            linkBusyBanner = l10n["linkBusy"]
            return@LaunchedEffect
        }
        val parsed = bridge.codeFromLink(link.rawUri)
        if (parsed != null) {
            receiveCodeInput = parsed
            receiveCodeError = null
            linkBusyBanner = null
            stage = WearTransferStage.Idle
            screen = WearScreen.Receive
        } else {
            receiveCodeInput = ""
            receiveCodeError = l10n["receiveCodeInvalid"]
            screen = WearScreen.Receive
        }
    }

    fun startReceiveConnect(rawCode: String) {
        val normalized = bridge.normalizeCode(rawCode)
        if (normalized == null) {
            receiveCodeError = l10n["receiveCodeInvalid"]
            return
        }
        receiveCodeInput = normalized
        receiveCodeError = null
        linkBusyBanner = null
        releaseTransferResources()
        val stopper = bridge.newStopper()
        val net = WearHighBandwidthNetwork(context).also { it.acquire() }
        activeStopper = stopper
        activeNetwork = net
        WearTransferJobService.schedule(
            context = context,
            channelName = l10n["transferNoticeChannel"],
            title = l10n["transferNoticeReceiving"],
            body = l10n["transferNoticeBody"],
            stopLabel = l10n["stop"],
        )
        stage = WearTransferStage.Connecting(l10n["receiveConnecting"])
        activeJob = scope.launch {
            var handedOffOffer = false
            var createdOffer: WearIncomingOffer? = null
            try {
                val result = bridge.connectReceive(serverUrl, normalized, privacyMode, stopper)
                result.fold(
                    onSuccess = { offer ->
                        createdOffer = offer
                        pendingOffer = offer
                        stage = WearTransferStage.OfferAwaitingDecision(offer)
                        handedOffOffer = true
                    },
                    onFailure = { err ->
                        val wearErr = (err as? WearTransferError)
                            ?: WearTransferError(WearErrorKind.Other, err.message.orEmpty())
                        releaseTransferResources()
                        stage = WearTransferStage.Failed(wearErr)
                    },
                )
            } finally {
                if (!handedOffOffer) {
                    withContext(NonCancellable) {
                        createdOffer?.let { offer ->
                            if (pendingOffer?.handle == offer.handle) {
                                pendingOffer = null
                            }
                            bridge.disposeOffer(offer)
                        }
                    }
                }
            }
        }
    }

    fun acceptIncomingOffer(offer: WearIncomingOffer) {
        if (pendingOffer?.handle == offer.handle) {
            pendingOffer = null
        }
        val stopper = activeStopper ?: bridge.newStopper().also { activeStopper = it }
        stage = WearTransferStage.Running(
            isSending = false,
            done = 0L,
            total = offer.totalBytes,
            words = offer.words,
        )
        activeJob = scope.launch {
            var completed = false
            try {
                val flow = if (offer.isText) {
                    bridge.acceptText(offer, stopper)
                } else {
                    bridge.acceptOffer(offer, downloadsDirectory.absolutePath, stopper)
                }
                flow.collect { event ->
                    when (event.kind) {
                        WearEventKind.Progress -> {
                            stage = WearTransferStage.Running(
                                isSending = false,
                                done = event.done,
                                total = event.total,
                                words = offer.words,
                            )
                        }
                        WearEventKind.Finished -> {
                            completed = true
                            val summary = event.summary
                            releaseTransferResources()
                            stage = if (summary?.text != null) {
                                WearTransferStage.DoneText(summary.text, summary.bytes)
                            } else {
                                WearTransferStage.DoneFiles(
                                    isSending = false,
                                    filesOk = summary?.filesOk ?: 0L,
                                    bytes = summary?.bytes ?: 0L,
                                )
                            }
                        }
                        WearEventKind.Failed -> {
                            completed = true
                            val err = event.error ?: WearTransferError(WearErrorKind.Other, "Failed")
                            releaseTransferResources()
                            stage = WearTransferStage.Failed(err)
                        }
                        else -> Unit
                    }
                }
            } finally {
                if (!completed) {
                    withContext(NonCancellable) {
                        bridge.disposeOffer(offer)
                    }
                }
            }
        }
    }

    fun declineIncomingOffer(offer: WearIncomingOffer) {
        if (pendingOffer?.handle == offer.handle) {
            pendingOffer = null
        }
        scope.launch {
            try {
                bridge.declineOffer(offer)
            } finally {
                withContext(NonCancellable) {
                    bridge.disposeOffer(offer)
                    releaseTransferResources()
                    stage = WearTransferStage.Idle
                }
            }
        }
    }

    fun startQuickTextSend(text: String) {
        if (text.isEmpty()) return
        releaseTransferResources()
        val stopper = bridge.newStopper()
        val net = WearHighBandwidthNetwork(context).also { it.acquire() }
        activeStopper = stopper
        activeNetwork = net
        WearTransferJobService.schedule(
            context = context,
            channelName = l10n["transferNoticeChannel"],
            title = l10n["transferNoticeSending"],
            body = l10n["transferNoticeBody"],
            stopLabel = l10n["stop"],
        )
        stage = WearTransferStage.Connecting(l10n["sendPreparing"])
        activeJob = scope.launch {
            var createdSession: WearSendSession? = null
            var consumedByRunSend = false
            try {
                val prep = bridge.prepareSendText(serverUrl, text, strongCode, privacyMode, stopper)
                prep.fold(
                    onSuccess = { session ->
                        createdSession = session
                        pendingSendSession = session
                        sendNoteDraft = ""
                        stage = WearTransferStage.WaitingPeer(session)
                        consumedByRunSend = true
                        pendingSendSession = null
                        bridge.runSend(session, stopper).collect { event ->
                            when (event.kind) {
                                WearEventKind.Connected -> {
                                    stage = WearTransferStage.WaitingPeer(session, event.words)
                                }
                                WearEventKind.Progress -> {
                                    val currentWords = (stage as? WearTransferStage.WaitingPeer)?.words
                                        ?: (stage as? WearTransferStage.Running)?.words
                                        ?: emptyList()
                                    stage = WearTransferStage.Running(
                                        isSending = true,
                                        done = event.done,
                                        total = event.total,
                                        words = currentWords,
                                    )
                                }
                                WearEventKind.Finished -> {
                                    val summary = event.summary
                                    releaseTransferResources()
                                    stage = WearTransferStage.DoneFiles(
                                        isSending = true,
                                        filesOk = summary?.filesOk ?: 1L,
                                        bytes = summary?.bytes ?: session.totalBytes,
                                    )
                                }
                                WearEventKind.Failed -> {
                                    val err = event.error ?: WearTransferError(WearErrorKind.Other, "Failed")
                                    releaseTransferResources()
                                    stage = WearTransferStage.Failed(err)
                                }
                                else -> Unit
                            }
                        }
                    },
                    onFailure = { err ->
                        val wearErr = (err as? WearTransferError)
                            ?: WearTransferError(WearErrorKind.Other, err.message.orEmpty())
                        releaseTransferResources()
                        stage = WearTransferStage.Failed(wearErr)
                    },
                )
            } finally {
                if (!consumedByRunSend) {
                    withContext(NonCancellable) {
                        createdSession?.let { session ->
                            if (pendingSendSession?.handle == session.handle) {
                                pendingSendSession = null
                            }
                            bridge.disposeSendSession(session)
                        }
                    }
                }
            }
        }
    }

    // Always-On Ambient Mode redaction guard (ADR 0029):
    // NEVER render transfer codes, QR codes, entered drafts, filenames, or received text on ambient displays.
    if (isAmbient && shouldRedactAmbient(stage, screen, receiveCodeInput, sendNoteDraft)) {
        AmbientRedactedScreen(stage = stage, l10n = l10n)
        return
    }

    AppScaffold(
        timeText = { TimeText() },
    ) {
        when (val currentStage = stage) {
            is WearTransferStage.Connecting -> {
                StatusSpinnerScreen(
                    label = currentStage.label,
                    stopLabel = l10n["stop"],
                    onStop = { stopActiveTransfer() },
                )
            }
            is WearTransferStage.OfferAwaitingDecision -> {
                OfferDecisionScreen(
                    offer = currentStage.offer,
                    bridge = bridge,
                    l10n = l10n,
                    prefsCsv = prefsCsv,
                    numericTag = numericTag,
                    onDecline = { declineIncomingOffer(currentStage.offer) },
                    onAccept = { acceptIncomingOffer(currentStage.offer) },
                )
            }
            is WearTransferStage.WaitingPeer -> {
                SendCodeQrScreen(
                    session = currentStage.session,
                    words = currentStage.words,
                    l10n = l10n,
                    onStop = {
                        bridge.disposeSendSession(currentStage.session)
                        stopActiveTransfer()
                    },
                )
            }
            is WearTransferStage.Running -> {
                ActiveTransferProgressScreen(
                    isSending = currentStage.isSending,
                    done = currentStage.done,
                    total = currentStage.total,
                    words = currentStage.words,
                    l10n = l10n,
                    onStop = { stopActiveTransfer() },
                )
            }
            is WearTransferStage.DoneFiles -> {
                CompletedSummaryScreen(
                    title = if (currentStage.isSending) l10n["sendDone"] else l10n["receiveDone"],
                    subtitle = bridge.formatBytes(prefsCsv, numericTag, currentStage.bytes),
                    doneLabel = l10n["done"],
                    onDone = {
                        stage = WearTransferStage.Idle
                        screen = WearScreen.Home
                    },
                )
            }
            is WearTransferStage.DoneText -> {
                ReceivedTextScreen(
                    rawText = currentStage.rawText,
                    bridge = bridge,
                    l10n = l10n,
                    onDone = {
                        stage = WearTransferStage.Idle
                        screen = WearScreen.Home
                    },
                )
            }
            is WearTransferStage.Failed -> {
                ErrorSummaryScreen(
                    error = currentStage.error,
                    l10n = l10n,
                    onRetry = { stage = WearTransferStage.Idle },
                )
            }
            WearTransferStage.Idle -> {
                when (screen) {
                    WearScreen.Home -> HomeScreen(
                        l10n = l10n,
                        busyBanner = linkBusyBanner,
                        onOpenReceive = {
                            linkBusyBanner = null
                            screen = WearScreen.Receive
                        },
                        onOpenSend = {
                            linkBusyBanner = null
                            screen = WearScreen.Send
                        },
                        onOpenSettings = {
                            linkBusyBanner = null
                            screen = WearScreen.Settings
                        },
                    )
                    WearScreen.Receive -> ReceiveScreen(
                        l10n = l10n,
                        code = receiveCodeInput,
                        errorMessage = receiveCodeError,
                        onCodeChanged = {
                            receiveCodeInput = it
                            receiveCodeError = null
                        },
                        onConnect = { startReceiveConnect(receiveCodeInput) },
                        onBack = { screen = WearScreen.Home },
                    )
                    WearScreen.Send -> SendNoteScreen(
                        l10n = l10n,
                        noteDraft = sendNoteDraft,
                        onDraftChanged = { sendNoteDraft = it },
                        onSendText = { startQuickTextSend(it) },
                        onBack = {
                            sendNoteDraft = ""
                            screen = WearScreen.Home
                        },
                    )
                    WearScreen.Settings -> SettingsScreen(
                        l10n = l10n,
                        privacyMode = privacyMode,
                        onPrivacyChanged = { privacyMode = it },
                        strongCode = strongCode,
                        onStrongCodeChanged = { strongCode = it },
                        serverUrl = serverUrl,
                        onResetServer = { serverUrl = bridge.defaultServer() },
                        onBack = { screen = WearScreen.Home },
                    )
                }
            }
        }
    }
}

@Composable
private fun AmbientRedactedScreen(
    stage: WearTransferStage,
    l10n: WearL10nBundle,
) {
    val pct: FloorPercent? = (stage as? WearTransferStage.Running)?.let {
        computeFloorPercent(it.done, it.total)
    }
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(TotalDropWearColors.OledBlack),
        contentAlignment = Alignment.Center,
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            BeamDropMark(size = 32.dp, isTransferring = false, isAmbient = true)
            Text(
                text = pct?.regionalLabel ?: l10n["transferNoticeChannel"],
                style = MaterialTheme.typography.titleMedium,
                color = Color(0xFFB5B5B5),
            )
        }
    }
}

@Composable
private fun HomeScreen(
    l10n: WearL10nBundle,
    busyBanner: String?,
    onOpenReceive: () -> Unit,
    onOpenSend: () -> Unit,
    onOpenSettings: () -> Unit,
) {
    val listState = rememberScalingLazyListState()
    ScreenScaffold(scrollState = listState) {
        ScalingLazyColumn(
            state = listState,
            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 28.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            modifier = Modifier.fillMaxSize(),
        ) {
            item {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    modifier = Modifier.padding(bottom = 4.dp),
                ) {
                    BeamDropMark(size = 20.dp)
                    Text(
                        text = "TotalDrop",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                    )
                }
            }
            if (busyBanner != null) {
                item {
                    Text(
                        text = busyBanner,
                        style = MaterialTheme.typography.bodyExtraSmall,
                        color = MaterialTheme.colorScheme.error,
                        textAlign = TextAlign.Center,
                    )
                }
            }
            item {
                Button(
                    onClick = onOpenReceive,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(text = l10n["homeReceiveTitle"], maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
            item {
                FilledTonalButton(
                    onClick = onOpenSend,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(text = l10n["sendText"], maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
            item {
                OutlinedButton(
                    onClick = onOpenSettings,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(text = l10n["settings"], maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
        }
    }
}

@Composable
private fun ReceiveScreen(
    l10n: WearL10nBundle,
    code: String,
    errorMessage: String?,
    onCodeChanged: (String) -> Unit,
    onConnect: () -> Unit,
    onBack: () -> Unit,
) {
    val listState = rememberScalingLazyListState()
    val remoteInputLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartActivityForResult(),
    ) { result ->
        val bundle = result.data?.let { RemoteInput.getResultsFromIntent(it) }
        val entered = bundle?.getCharSequence(KEY_CODE_INPUT)?.toString()
        if (!entered.isNullOrBlank()) {
            onCodeChanged(entered)
        }
    }

    fun launchCodeInput() {
        val intent: Intent = RemoteInputIntentHelper.createActionRemoteInputIntent()
        val input = RemoteInput.Builder(KEY_CODE_INPUT)
            .setLabel(l10n["receiveCodeHint"])
            .wearableExtender {
                setEmojisAllowed(false)
                setInputActionType(EditorInfo.IME_ACTION_DONE)
            }
            .build()
        RemoteInputIntentHelper.putRemoteInputsExtra(intent, listOf(input))
        remoteInputLauncher.launch(intent)
    }

    ScreenScaffold(scrollState = listState) {
        ScalingLazyColumn(
            state = listState,
            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 28.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            modifier = Modifier.fillMaxSize(),
        ) {
            item {
                ListHeader {
                    Text(text = l10n["homeReceiveTitle"], textAlign = TextAlign.Center)
                }
            }
            item {
                // Transfer codes stay LTR in every language including RTL (ADR 0008).
                CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                    Card(
                        onClick = { launchCodeInput() },
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text(
                            text = code.ifBlank { l10n["receiveCodeHint"] },
                            fontFamily = FontFamily.Monospace,
                            fontWeight = FontWeight.Medium,
                            color = if (code.isBlank()) {
                                MaterialTheme.colorScheme.onSurfaceVariant
                            } else {
                                MaterialTheme.colorScheme.onSurface
                            },
                            textAlign = TextAlign.Center,
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                }
            }
            if (errorMessage != null) {
                item {
                    Text(
                        text = errorMessage,
                        style = MaterialTheme.typography.bodyExtraSmall,
                        color = MaterialTheme.colorScheme.error,
                        textAlign = TextAlign.Center,
                    )
                }
            }
            item {
                Button(
                    onClick = onConnect,
                    enabled = code.isNotBlank(),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(text = l10n["receiveConnect"], maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
            item {
                OutlinedButton(
                    onClick = onBack,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(text = l10n["back"], maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
        }
    }
}

@Composable
private fun SendNoteScreen(
    l10n: WearL10nBundle,
    noteDraft: String,
    onDraftChanged: (String) -> Unit,
    onSendText: (String) -> Unit,
    onBack: () -> Unit,
) {
    val listState = rememberScalingLazyListState()
    val remoteInputLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartActivityForResult(),
    ) { result ->
        val bundle = result.data?.let { RemoteInput.getResultsFromIntent(it) }
        val entered = bundle?.getCharSequence(KEY_NOTE_INPUT)?.toString()
        if (!entered.isNullOrBlank()) {
            onDraftChanged(entered)
        }
    }

    fun launchNoteInput() {
        val intent: Intent = RemoteInputIntentHelper.createActionRemoteInputIntent()
        val input = RemoteInput.Builder(KEY_NOTE_INPUT)
            .setLabel(l10n["sendTextHint"])
            .wearableExtender {
                setEmojisAllowed(false)
                setInputActionType(EditorInfo.IME_ACTION_SEND)
            }
            .build()
        RemoteInputIntentHelper.putRemoteInputsExtra(intent, listOf(input))
        remoteInputLauncher.launch(intent)
    }

    ScreenScaffold(scrollState = listState) {
        ScalingLazyColumn(
            state = listState,
            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 28.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            modifier = Modifier.fillMaxSize(),
        ) {
            item {
                ListHeader {
                    Text(text = l10n["sendText"], textAlign = TextAlign.Center)
                }
            }
            item {
                Card(
                    onClick = { launchNoteInput() },
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(
                        text = noteDraft.ifBlank { l10n["sendTextHint"] },
                        maxLines = 3,
                        overflow = TextOverflow.Ellipsis,
                        color = if (noteDraft.isBlank()) {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        } else {
                            MaterialTheme.colorScheme.onSurface
                        },
                    )
                }
            }
            item {
                Button(
                    onClick = { onSendText(noteDraft) },
                    enabled = noteDraft.isNotBlank(),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(text = l10n["sendCreateCode"], maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
            item {
                OutlinedButton(
                    onClick = onBack,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(text = l10n["back"], maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
        }
    }
}

@Composable
private fun SendCodeQrScreen(
    session: WearSendSession,
    words: List<String>,
    l10n: WearL10nBundle,
    onStop: () -> Unit,
) {
    val listState = rememberScalingLazyListState()
    val config = LocalConfiguration.current
    val qrSizeDp = remember(config.screenWidthDp) { inscribedSquareDp(config.screenWidthDp) }

    ScreenScaffold(scrollState = listState) {
        ScalingLazyColumn(
            state = listState,
            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 28.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            modifier = Modifier.fillMaxSize(),
        ) {
            item {
                Text(
                    text = if (words.isEmpty()) l10n["sendYourCode"] else l10n["verificationTitle"],
                    style = MaterialTheme.typography.labelMedium,
                    textAlign = TextAlign.Center,
                )
            }
            if (words.isEmpty()) {
                item {
                    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                        Text(
                            text = session.code,
                            fontFamily = FontFamily.Monospace,
                            fontSize = 16.sp,
                            fontWeight = FontWeight.Bold,
                            color = TotalDropWearColors.BeamDropDark,
                            textAlign = TextAlign.Center,
                        )
                    }
                }
                item {
                    WearQrPairingCard(
                        content = session.pairingUrl,
                        accessibilityLabel = l10n["sendQrHint"],
                        size = qrSizeDp.dp,
                    )
                }
                item {
                    Text(
                        text = l10n["sendWaiting"],
                        style = MaterialTheme.typography.bodyExtraSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.Center,
                    )
                }
            } else {
                item {
                    VerificationWordsPill(words = words)
                }
                item {
                    Text(
                        text = l10n["sendWaitingAccept"],
                        style = MaterialTheme.typography.bodyExtraSmall,
                        textAlign = TextAlign.Center,
                    )
                }
            }
            item {
                OutlinedButton(
                    onClick = onStop,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(text = l10n["stop"])
                }
            }
        }
    }
}

/**
 * Incoming offer decision screen (ADR 0029):
 * - Displays all four English SAS verification words in isolated LTR pills.
 * - Sanitizes untrusted peer filenames via Rust `revealControls`.
 * - Places **Decline** first to prevent accidental acceptance and NEVER binds
 *   one-handed gestures to **Accept**.
 */
@Composable
private fun OfferDecisionScreen(
    offer: WearIncomingOffer,
    bridge: TotalDropWearBridge,
    l10n: WearL10nBundle,
    prefsCsv: String,
    numericTag: String?,
    onDecline: () -> Unit,
    onAccept: () -> Unit,
) {
    val listState = rememberScalingLazyListState()
    val safeNames = remember(offer.names) { offer.names.map(bridge::revealControls) }
    val sizeText = remember(offer.totalBytes) {
        bridge.formatBytes(prefsCsv, numericTag, offer.totalBytes)
    }

    ScreenScaffold(scrollState = listState) {
        ScalingLazyColumn(
            state = listState,
            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 28.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            modifier = Modifier.fillMaxSize(),
        ) {
            item {
                Text(
                    text = if (offer.isText) l10n["receiveOfferText"] else l10n["receiveOffer"],
                    style = MaterialTheme.typography.titleSmall,
                    textAlign = TextAlign.Center,
                )
            }
            item {
                Text(
                    text = sizeText,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            if (!offer.isText && safeNames.isNotEmpty()) {
                item {
                    Text(
                        text = safeNames.take(2).joinToString("\n"),
                        style = MaterialTheme.typography.bodyExtraSmall,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                        textAlign = TextAlign.Center,
                    )
                }
            }
            item {
                Text(
                    text = l10n["verificationTitle"],
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            item {
                VerificationWordsPill(words = offer.words)
            }
            // Decline-first layout prevents accidental tap/crown confirmation on small watch screens.
            item {
                OutlinedButton(
                    onClick = onDecline,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(text = l10n["receiveDecline"])
                }
            }
            item {
                Button(
                    onClick = onAccept,
                    colors = ButtonDefaults.buttonColors(),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(text = l10n["receiveAccept"])
                }
            }
        }
    }
}

@Composable
private fun VerificationWordsPill(words: List<String>) {
    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(12.dp))
                .background(TotalDropWearColors.SurfaceContainerHigh)
                .padding(horizontal = 10.dp, vertical = 8.dp),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text = words.joinToString(" · "),
                fontFamily = FontFamily.Monospace,
                fontWeight = FontWeight.SemiBold,
                fontSize = 13.sp,
                textAlign = TextAlign.Center,
            )
        }
    }
}

@Composable
private fun StatusSpinnerScreen(
    label: String,
    stopLabel: String,
    onStop: () -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 16.dp, vertical = 24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        BeamDropMark(size = 34.dp, isTransferring = true)
        Spacer(modifier = Modifier.height(10.dp))
        Text(
            text = label,
            style = MaterialTheme.typography.bodySmall,
            textAlign = TextAlign.Center,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
        Spacer(modifier = Modifier.height(10.dp))
        OutlinedButton(onClick = onStop) {
            Text(text = stopLabel)
        }
    }
}

@Composable
private fun ActiveTransferProgressScreen(
    isSending: Boolean,
    done: Long,
    total: Long,
    words: List<String>,
    l10n: WearL10nBundle,
    onStop: () -> Unit,
) {
    val pct = computeFloorPercent(done, total)
    val fraction = pct.wholePercent / 100f
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 16.dp, vertical = 22.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        BeamDropMark(size = 28.dp, isTransferring = true)
        Spacer(modifier = Modifier.height(6.dp))
        Text(
            text = if (isSending) l10n["sendSending"] else l10n["receiveReceiving"],
            style = MaterialTheme.typography.labelMedium,
        )
        Text(
            text = pct.regionalLabel,
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.Bold,
        )
        Spacer(modifier = Modifier.height(6.dp))
        LinearProgressIndicator(
            progress = { fraction },
            modifier = Modifier
                .fillMaxWidth()
                .height(6.dp)
                .semantics {
                    stateDescription = pct.regionalLabel
                    progressBarRangeInfo = ProgressBarRangeInfo(fraction, 0f..1f)
                },
        )
        if (words.isNotEmpty()) {
            Spacer(modifier = Modifier.height(6.dp))
            CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                Text(
                    text = words.joinToString(" "),
                    fontFamily = FontFamily.Monospace,
                    fontSize = 10.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        Spacer(modifier = Modifier.height(8.dp))
        OutlinedButton(onClick = onStop) {
            Text(text = l10n["stop"])
        }
    }
}

@Composable
private fun CompletedSummaryScreen(
    title: String,
    subtitle: String,
    doneLabel: String,
    onDone: () -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 16.dp, vertical = 24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        BeamDropMark(size = 30.dp, isTransferring = false)
        Spacer(modifier = Modifier.height(8.dp))
        Text(text = title, style = MaterialTheme.typography.titleSmall, textAlign = TextAlign.Center)
        Text(
            text = subtitle,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(modifier = Modifier.height(10.dp))
        Button(onClick = onDone) {
            Text(text = doneLabel)
        }
    }
}

@Composable
private fun ReceivedTextScreen(
    rawText: String,
    bridge: TotalDropWearBridge,
    l10n: WearL10nBundle,
    onDone: () -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val listState = rememberScalingLazyListState()
    val shown = remember(rawText) { bridge.shownText(rawText) }
    var copied by remember { mutableStateOf(false) }
    val safeHandoffUrl = remember(rawText, shown.hidden) {
        WearPhoneHandoff.isSafePhoneHandoffUrl(rawText, shown.hidden)
    }

    ScreenScaffold(scrollState = listState) {
        ScalingLazyColumn(
            state = listState,
            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 28.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            modifier = Modifier.fillMaxSize(),
        ) {
            item {
                Text(
                    text = l10n["receiveTextDone"],
                    style = MaterialTheme.typography.titleSmall,
                    textAlign = TextAlign.Center,
                )
            }
            if (shown.hidden) {
                item {
                    Text(
                        text = l10n["receiveTextHidden"],
                        style = MaterialTheme.typography.bodyExtraSmall,
                        color = MaterialTheme.colorScheme.error,
                        textAlign = TextAlign.Center,
                    )
                }
            }
            item {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .background(TotalDropWearColors.SurfaceContainer)
                        .padding(10.dp),
                ) {
                    Text(
                        text = shown.text,
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
            }
            item {
                FilledTonalButton(
                    onClick = {
                        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                        val clip = ClipData.newPlainText("TotalDrop", rawText).apply {
                            description.extras = PersistableBundle().apply {
                                putBoolean(ClipDescription.EXTRA_IS_SENSITIVE, true)
                            }
                        }
                        cm?.setPrimaryClip(clip)
                        copied = true
                    },
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(text = if (copied) l10n["textCopied"] else l10n["copyText"])
                }
            }
            if (safeHandoffUrl != null) {
                item {
                    OutlinedButton(
                        onClick = {
                            scope.launch { WearPhoneHandoff.openUrlOnPairedPhone(context, safeHandoffUrl) }
                        },
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text(text = l10n["openOnPhone"], maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
            item {
                Button(
                    onClick = onDone,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(text = l10n["done"])
                }
            }
        }
    }
}

@Composable
private fun ErrorSummaryScreen(
    error: WearTransferError,
    l10n: WearL10nBundle,
    onRetry: () -> Unit,
) {
    val listState = rememberScalingLazyListState()
    val headlineKey = when (error.kind) {
        WearErrorKind.WrongCode -> "errorWrongCode"
        WearErrorKind.PeerLeft -> "errorPeerLeft"
        WearErrorKind.Declined -> "errorDeclined"
        WearErrorKind.Cancelled -> "errorCancelled"
        WearErrorKind.Stopped -> "errorStopped"
        WearErrorKind.InvalidCode -> "errorInvalidCode"
        WearErrorKind.CodeNotInUse -> "errorCodeNotInUse"
        WearErrorKind.CodeExpired -> "errorCodeExpired"
        WearErrorKind.BadServer -> "errorBadServer"
        WearErrorKind.Server -> "errorServer"
        WearErrorKind.Connect -> "errorConnect"
        WearErrorKind.InvalidOffer -> "errorInvalidOffer"
        WearErrorKind.Storage -> "errorStorage"
        WearErrorKind.TextDamaged, WearErrorKind.Other -> "errorOther"
    }

    ScreenScaffold(scrollState = listState) {
        ScalingLazyColumn(
            state = listState,
            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 28.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            modifier = Modifier.fillMaxSize(),
        ) {
            item {
                Text(
                    text = l10n[headlineKey],
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                    textAlign = TextAlign.Center,
                )
            }
            item {
                Button(onClick = onRetry, modifier = Modifier.fillMaxWidth()) {
                    Text(text = l10n["tryAgain"])
                }
            }
        }
    }
}

@Composable
private fun SettingsScreen(
    l10n: WearL10nBundle,
    privacyMode: Boolean,
    onPrivacyChanged: (Boolean) -> Unit,
    strongCode: Boolean,
    onStrongCodeChanged: (Boolean) -> Unit,
    serverUrl: String,
    onResetServer: () -> Unit,
    onBack: () -> Unit,
) {
    val listState = rememberScalingLazyListState()
    ScreenScaffold(scrollState = listState) {
        ScalingLazyColumn(
            state = listState,
            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 28.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            modifier = Modifier.fillMaxSize(),
        ) {
            item {
                ListHeader {
                    Text(text = l10n["settings"])
                }
            }
            item {
                SwitchButton(
                    checked = privacyMode,
                    onCheckedChange = onPrivacyChanged,
                    label = {
                        Text(
                            text = l10n["privacyMode"],
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                    },
                    modifier = Modifier.fillMaxWidth(),
                )
            }
            item {
                SwitchButton(
                    checked = strongCode,
                    onCheckedChange = onStrongCodeChanged,
                    label = {
                        Text(
                            text = l10n["sendStrongCode"],
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                    },
                    modifier = Modifier.fillMaxWidth(),
                )
            }
            item {
                Card(onClick = onResetServer, modifier = Modifier.fillMaxWidth()) {
                    Text(text = l10n["settingsServer"], style = MaterialTheme.typography.labelSmall)
                    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                        Text(
                            text = serverUrl,
                            style = MaterialTheme.typography.bodyExtraSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
            item {
                Text(
                    text = l10n["settingsAboutBody"],
                    style = MaterialTheme.typography.bodyExtraSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                )
            }
            item {
                OutlinedButton(onClick = onBack, modifier = Modifier.fillMaxWidth()) {
                    Text(text = l10n["back"])
                }
            }
        }
    }
}

private const val KEY_CODE_INPUT = "totaldrop_wear_code"
private const val KEY_NOTE_INPUT = "totaldrop_wear_note"
