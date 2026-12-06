// SPDX-FileCopyrightText: 2026 The TotalDrop Contributors
// SPDX-License-Identifier: GPL-3.0-or-later

package app.totaldrop.wear

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.channels.trySendBlocking
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.buffer
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.Closeable
import java.net.URI
import java.text.NumberFormat
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.floor
import kotlin.math.sqrt

/** Error categories surfaced by `totaldrop-wear-jni` (`crates/totaldrop-core`). */
enum class WearErrorKind {
    WrongCode,
    PeerLeft,
    Declined,
    Cancelled,
    Stopped,
    InvalidCode,
    CodeNotInUse,
    CodeExpired,
    BadServer,
    Server,
    Connect,
    InvalidOffer,
    Storage,
    TextDamaged,
    Other,
}

data class WearTransferError(
    val kind: WearErrorKind,
    val detail: String,
    val causeName: String = "",
) : Exception(detail)

data class WearTransferSummary(
    val filesOk: Long,
    val filesFailed: Long,
    val bytes: Long,
    val saved: List<String>,
    val text: String?,
)

enum class WearEventKind {
    Waiting,
    Connected,
    Progress,
    Finished,
    Failed,
}

data class WearTransferEvent(
    val kind: WearEventKind,
    val words: List<String> = emptyList(),
    val done: Long = 0L,
    val total: Long = 0L,
    val summary: WearTransferSummary? = null,
    val error: WearTransferError? = null,
)

data class WearShownText(
    val text: String,
    val short: Boolean,
    val hidden: Boolean,
)

data class WearL10nBundle(
    val tag: String,
    val rtl: Boolean,
    val draft: Boolean,
    val strings: Map<String, String>,
) {
    operator fun get(key: String): String = strings[key] ?: key
}

/** Opaque monotonic `u64` handle to a Rust `Stop` inside `HandleRegistry`. */
class WearStopperHandle internal constructor(
    internal val id: Long,
    private val onStop: (Long) -> Unit,
    private val onDispose: (Long) -> Unit,
) : Closeable {
    private val closed = AtomicBoolean(false)

    fun stop() {
        if (!closed.get() && id != 0L) {
            onStop(id)
        }
    }

    override fun close() {
        if (closed.compareAndSet(false, true) && id != 0L) {
            onDispose(id)
        }
    }
}

/** Opaque handle to a prepared Rust send session (`HandleRegistry`). */
data class WearSendSession(
    internal val handle: Long,
    val code: String,
    val items: Long,
    val totalBytes: Long,
) {
    /** Splits `7-harbor-rocket` into `["7", "harbor", "rocket"]` for glanceable wrist pills. */
    val segments: List<String>
        get() = code.split('-').filter { it.isNotEmpty() }

    /**
     * Fragment-isolated pairing URL (#445, T19): the transfer secret stays after `#`
     * so it is never transmitted in an HTTP request to `totaldrop.app`.
     */
    val pairingUrl: String
        get() = "https://totaldrop.app/r#$code"
}

/** Opaque handle to an incoming Rust offer awaiting explicit user confirmation. */
data class WearIncomingOffer(
    internal val handle: Long,
    val files: Long,
    val folders: Long,
    val totalBytes: Long,
    val names: List<String>,
    val words: List<String>,
    val isText: Boolean,
)

/**
 * Callback interface invoked from `libtotaldrop_wear_jni.so` as Rust emits events.
 * Preserved via `proguard-rules.pro` (`-keep interface app.totaldrop.wear.WearNativeEventSink`).
 */
interface WearNativeEventSink {
    fun onEventJson(eventJson: String)
}

/**
 * Thin Kotlin interface over `libtotaldrop_wear_jni.so`.
 * All cryptography, protocol parsing, path confinement, BiDi unveiling, and
 * 35-language catalog resolution execute strictly inside Rust.
 */
interface TotalDropWearBridge {
    fun defaultServer(): String
    fun maxTextBytes(): Long
    fun normalizeCode(input: String): String?
    fun codeFromLink(link: String): String?
    fun revealControls(name: String): String
    fun shownText(text: String): WearShownText
    fun l10nBundle(preferencesCsv: String, numericTag: String?): WearL10nBundle
    fun formatBytes(preferencesCsv: String, numericTag: String?, bytes: Long): String
    fun formatMessage(preferencesCsv: String, numericTag: String?, key: String, argsJson: String): String
    fun newStopper(): WearStopperHandle
    fun disposeSendSession(session: WearSendSession)
    fun disposeOffer(offer: WearIncomingOffer)

    suspend fun prepareSend(
        server: String,
        paths: List<String>,
        strong: Boolean,
        privacy: Boolean,
        stopper: WearStopperHandle,
    ): Result<WearSendSession>

    suspend fun prepareSendText(
        server: String,
        text: String,
        strong: Boolean,
        privacy: Boolean,
        stopper: WearStopperHandle,
    ): Result<WearSendSession>

    fun runSend(session: WearSendSession, stopper: WearStopperHandle): Flow<WearTransferEvent>

    suspend fun connectReceive(
        server: String,
        code: String,
        privacy: Boolean,
        stopper: WearStopperHandle,
    ): Result<WearIncomingOffer>

    fun acceptOffer(
        offer: WearIncomingOffer,
        destination: String,
        stopper: WearStopperHandle,
    ): Flow<WearTransferEvent>

    fun acceptText(offer: WearIncomingOffer, stopper: WearStopperHandle): Flow<WearTransferEvent>

    suspend fun declineOffer(offer: WearIncomingOffer): Result<Unit>
}

/**
 * JNI declarations bound directly to `crates/totaldrop-wear-jni/src/jni_exports.rs`
 * (`Java_app_totaldrop_wear_NativeWearBridge_*`).
 */
internal object NativeWearBridge {
    @Volatile
    var loaded: Boolean = false
        private set

    private val attempted = AtomicBoolean(false)

    fun ensureLoaded(): Boolean {
        if (attempted.compareAndSet(false, true)) {
            loaded = try {
                System.loadLibrary("totaldrop_wear_jni")
                true
            } catch (_: UnsatisfiedLinkError) {
                false
            }
        }
        return loaded
    }

    @JvmStatic
    external fun nativeDefaultServer(): String?

    @JvmStatic
    external fun nativeMaxTextBytes(): Long

    @JvmStatic
    external fun nativeNormalizeCode(input: String): String?

    @JvmStatic
    external fun nativeCodeFromLink(link: String): String?

    @JvmStatic
    external fun nativeRevealControls(name: String): String?

    @JvmStatic
    external fun nativeShownTextJson(text: String): String?

    @JvmStatic
    external fun nativeL10nBundleJson(preferencesCsv: String, numericTag: String?): String?

    @JvmStatic
    external fun nativeFormatBytes(preferencesCsv: String, numericTag: String?, bytes: Long): String?

    @JvmStatic
    external fun nativeFormatMessage(
        preferencesCsv: String,
        numericTag: String?,
        key: String,
        argsJson: String,
    ): String?

    @JvmStatic
    external fun nativeNewStopper(): Long

    @JvmStatic
    external fun nativeStopTransfer(stopperId: Long)

    @JvmStatic
    external fun nativeDisposeStopper(stopperId: Long)

    @JvmStatic
    external fun nativeDisposeSendSession(sessionId: Long)

    @JvmStatic
    external fun nativeDisposeOffer(offerId: Long)

    @JvmStatic
    external fun nativePrepareSendJson(
        server: String,
        pathsJson: String,
        strong: Boolean,
        privacy: Boolean,
        stopperId: Long,
    ): String?

    @JvmStatic
    external fun nativePrepareSendTextJson(
        server: String,
        text: String,
        strong: Boolean,
        privacy: Boolean,
        stopperId: Long,
    ): String?

    @JvmStatic
    external fun nativeRunSend(sessionId: Long, stopperId: Long, sink: WearNativeEventSink)

    @JvmStatic
    external fun nativeConnectReceiveJson(
        server: String,
        code: String,
        privacy: Boolean,
        stopperId: Long,
    ): String?

    @JvmStatic
    external fun nativeAcceptOffer(
        offerId: Long,
        destination: String,
        stopperId: Long,
        sink: WearNativeEventSink,
    )

    @JvmStatic
    external fun nativeAcceptText(offerId: Long, stopperId: Long, sink: WearNativeEventSink)

    @JvmStatic
    external fun nativeDeclineOfferJson(offerId: Long): String?
}

/** Production JNI bridge connecting Wear OS Kotlin UI to `libtotaldrop_wear_jni.so`. */
class JniTotalDropWearBridge : TotalDropWearBridge {
    init {
        NativeWearBridge.ensureLoaded()
    }

    override fun defaultServer(): String =
        if (NativeWearBridge.loaded) {
            NativeWearBridge.nativeDefaultServer() ?: DEFAULT_RENDEZVOUS_SERVER
        } else {
            DEFAULT_RENDEZVOUS_SERVER
        }

    override fun maxTextBytes(): Long =
        if (NativeWearBridge.loaded) NativeWearBridge.nativeMaxTextBytes() else MAX_TEXT_FALLBACK

    override fun normalizeCode(input: String): String? =
        if (NativeWearBridge.loaded) NativeWearBridge.nativeNormalizeCode(input) else null

    override fun codeFromLink(link: String): String? =
        if (NativeWearBridge.loaded) NativeWearBridge.nativeCodeFromLink(link) else null

    override fun revealControls(name: String): String =
        if (NativeWearBridge.loaded) {
            NativeWearBridge.nativeRevealControls(name) ?: revealControlsFallback(name)
        } else {
            revealControlsFallback(name)
        }

    override fun shownText(text: String): WearShownText {
        if (NativeWearBridge.loaded) {
            val raw = NativeWearBridge.nativeShownTextJson(text)
            if (!raw.isNullOrEmpty()) {
                return WearBridgeJson.parseShownText(raw)
            }
        }
        val normalized = text.replace("\r\n", "\n")
        val revealed = revealControlsFallback(normalized)
        val truncated = if (revealed.length > SHOWN_CHARS_LIMIT) {
            revealed.substring(0, SHOWN_CHARS_LIMIT)
        } else {
            revealed
        }
        return WearShownText(
            text = truncated,
            short = revealed.length > SHOWN_CHARS_LIMIT,
            hidden = revealed != normalized,
        )
    }

    override fun l10nBundle(preferencesCsv: String, numericTag: String?): WearL10nBundle {
        if (NativeWearBridge.loaded) {
            val raw = NativeWearBridge.nativeL10nBundleJson(preferencesCsv, numericTag)
            if (!raw.isNullOrEmpty()) {
                return WearBridgeJson.parseL10nBundle(raw)
            }
        }
        return fallbackEnglishBundle()
    }

    override fun formatBytes(preferencesCsv: String, numericTag: String?, bytes: Long): String {
        if (NativeWearBridge.loaded) {
            val raw = NativeWearBridge.nativeFormatBytes(preferencesCsv, numericTag, bytes)
            if (!raw.isNullOrEmpty()) return raw
        }
        return formatSiBytes(bytes)
    }

    override fun formatMessage(
        preferencesCsv: String,
        numericTag: String?,
        key: String,
        argsJson: String,
    ): String {
        if (NativeWearBridge.loaded) {
            val raw = NativeWearBridge.nativeFormatMessage(preferencesCsv, numericTag, key, argsJson)
            if (!raw.isNullOrEmpty()) return raw
        }
        return key
    }

    override fun newStopper(): WearStopperHandle {
        if (!NativeWearBridge.loaded) {
            return WearStopperHandle(0L, {}, {})
        }
        return WearStopperHandle(
            id = NativeWearBridge.nativeNewStopper(),
            onStop = NativeWearBridge::nativeStopTransfer,
            onDispose = NativeWearBridge::nativeDisposeStopper,
        )
    }

    override fun disposeSendSession(session: WearSendSession) {
        if (NativeWearBridge.loaded && session.handle != 0L) {
            NativeWearBridge.nativeDisposeSendSession(session.handle)
        }
    }

    override fun disposeOffer(offer: WearIncomingOffer) {
        if (NativeWearBridge.loaded && offer.handle != 0L) {
            NativeWearBridge.nativeDisposeOffer(offer.handle)
        }
    }

    override suspend fun prepareSend(
        server: String,
        paths: List<String>,
        strong: Boolean,
        privacy: Boolean,
        stopper: WearStopperHandle,
    ): Result<WearSendSession> = withContext(Dispatchers.IO) {
        if (!NativeWearBridge.loaded) return@withContext missingLibResult()
        val pathsJson = JSONArray(paths).toString()
        val raw = NativeWearBridge.nativePrepareSendJson(server, pathsJson, strong, privacy, stopper.id)
            ?: return@withContext Result.failure(WearTransferError(WearErrorKind.Other, "Null JNI response"))
        WearBridgeJson.parseSendSessionResult(raw)
    }

    override suspend fun prepareSendText(
        server: String,
        text: String,
        strong: Boolean,
        privacy: Boolean,
        stopper: WearStopperHandle,
    ): Result<WearSendSession> = withContext(Dispatchers.IO) {
        if (!NativeWearBridge.loaded) return@withContext missingLibResult()
        val raw = NativeWearBridge.nativePrepareSendTextJson(server, text, strong, privacy, stopper.id)
            ?: return@withContext Result.failure(WearTransferError(WearErrorKind.Other, "Null JNI response"))
        WearBridgeJson.parseSendSessionResult(raw)
    }

    override fun runSend(
        session: WearSendSession,
        stopper: WearStopperHandle,
    ): Flow<WearTransferEvent> = streamEvents { sink ->
        NativeWearBridge.nativeRunSend(session.handle, stopper.id, sink)
    }

    override suspend fun connectReceive(
        server: String,
        code: String,
        privacy: Boolean,
        stopper: WearStopperHandle,
    ): Result<WearIncomingOffer> = withContext(Dispatchers.IO) {
        if (!NativeWearBridge.loaded) return@withContext missingLibResult()
        val raw = NativeWearBridge.nativeConnectReceiveJson(server, code, privacy, stopper.id)
            ?: return@withContext Result.failure(WearTransferError(WearErrorKind.Other, "Null JNI response"))
        WearBridgeJson.parseIncomingOfferResult(raw)
    }

    override fun acceptOffer(
        offer: WearIncomingOffer,
        destination: String,
        stopper: WearStopperHandle,
    ): Flow<WearTransferEvent> = streamEvents { sink ->
        NativeWearBridge.nativeAcceptOffer(offer.handle, destination, stopper.id, sink)
    }

    override fun acceptText(
        offer: WearIncomingOffer,
        stopper: WearStopperHandle,
    ): Flow<WearTransferEvent> = streamEvents { sink ->
        NativeWearBridge.nativeAcceptText(offer.handle, stopper.id, sink)
    }

    override suspend fun declineOffer(offer: WearIncomingOffer): Result<Unit> =
        withContext(Dispatchers.IO) {
            if (!NativeWearBridge.loaded) return@withContext missingLibResult()
            val raw = NativeWearBridge.nativeDeclineOfferJson(offer.handle)
                ?: return@withContext Result.failure(WearTransferError(WearErrorKind.Other, "Null JNI response"))
            WearBridgeJson.parseUnitResult(raw)
        }

    private fun <T> missingLibResult(): Result<T> = Result.failure(
        WearTransferError(
            kind = WearErrorKind.Other,
            detail = "Native library libtotaldrop_wear_jni.so is not packaged for this ABI.",
        ),
    )

    private fun streamEvents(block: (WearNativeEventSink) -> Unit): Flow<WearTransferEvent> =
        callbackFlow {
            if (!NativeWearBridge.loaded) {
                trySendBlocking(
                    WearTransferEvent(
                        kind = WearEventKind.Failed,
                        error = WearTransferError(
                            kind = WearErrorKind.Other,
                            detail = "Native library libtotaldrop_wear_jni.so is not packaged for this ABI.",
                        ),
                    ),
                )
                close()
                return@callbackFlow
            }
            val terminalEmitted = AtomicBoolean(false)
            val sink = object : WearNativeEventSink {
                override fun onEventJson(eventJson: String) {
                    val event = WearBridgeJson.parseTransferEvent(eventJson)
                    val isTerminal =
                        event.kind == WearEventKind.Finished || event.kind == WearEventKind.Failed
                    if (isTerminal) {
                        terminalEmitted.set(true)
                        trySendBlocking(event)
                        close()
                    } else {
                        trySend(event)
                    }
                }
            }
            try {
                withContext(Dispatchers.IO) {
                    block(sink)
                }
            } catch (err: CancellationException) {
                throw err
            } catch (err: Throwable) {
                if (terminalEmitted.compareAndSet(false, true)) {
                    trySendBlocking(
                        WearTransferEvent(
                            kind = WearEventKind.Failed,
                            error = (err as? WearTransferError)
                                ?: WearTransferError(WearErrorKind.Other, err.message.orEmpty()),
                        ),
                    )
                }
            } finally {
                if (terminalEmitted.compareAndSet(false, true)) {
                    trySendBlocking(
                        WearTransferEvent(
                            kind = WearEventKind.Failed,
                            error = WearTransferError(
                                kind = WearErrorKind.Other,
                                detail = "Transfer ended without a terminal event.",
                            ),
                        ),
                    )
                }
                close()
            }
            awaitClose { }
        }.buffer(Channel.UNLIMITED)

    companion object {
        const val DEFAULT_RENDEZVOUS_SERVER = "wss://rendezvous.totaldrop.app"
        const val MAX_TEXT_FALLBACK = 1_048_576L
        const val SHOWN_CHARS_LIMIT = 16 * 1024

        /** Defensive display sanitizer used only when JNI is unavailable in JVM unit tests. */
        fun revealControlsFallback(input: String): String = buildString(input.length) {
            input.codePoints().forEach { cp ->
                val keepJoiner = cp == 0x200C || cp == 0x200D
                val isHidden = !keepJoiner && (
                    cp in 0xFDD0..0xFDEF ||
                        (cp and 0xFFFE) == 0xFFFE ||
                        when (Character.getType(cp).toByte()) {
                            Character.CONTROL,
                            Character.FORMAT,
                            Character.LINE_SEPARATOR,
                            Character.PARAGRAPH_SEPARATOR,
                            -> true
                            else -> false
                        }
                    )
                if (isHidden && cp != '\n'.code && cp != '\t'.code) {
                    append(String.format(Locale.ROOT, "<U+%04X>", cp))
                } else {
                    appendCodePoint(cp)
                }
            }
        }

        fun fallbackEnglishBundle(): WearL10nBundle = WearL10nBundle(
            tag = "en",
            rtl = false,
            draft = false,
            strings = mapOf(
                "homeReceiveTitle" to "Receive",
                "homeSendTitle" to "Send",
                "settings" to "Settings",
                "sendText" to "Send text",
                "sendCreateCode" to "Create code",
                "sendYourCode" to "Your code",
                "sendWaiting" to "Waiting for the receiver…",
                "sendSending" to "Sending",
                "sendDone" to "Sent and verified",
                "sendTextDone" to "The text arrived intact.",
                "sendStrongCode" to "Stronger code",
                "receiveTitle" to "Receive files",
                "receiveCodeLabel" to "Code",
                "receiveCodeHint" to "7-harbor-rocket",
                "receiveCodeInvalid" to "That does not look like a code. It starts with a number, then two or three words.",
                "receiveConnect" to "Connect",
                "receiveConnecting" to "Connecting securely…",
                "receiveOffer" to "Incoming files",
                "receiveOfferText" to "Incoming text",
                "receiveAccept" to "Accept",
                "receiveDecline" to "Decline",
                "receiveReceiving" to "Receiving",
                "receiveDone" to "Received and verified",
                "receiveTextDone" to "Text received and verified",
                "verificationTitle" to "Verification words",
                "verificationHint" to "The other person sees the same four words. If they differ, stop.",
                "privacyMode" to "Hide my address from the other device",
                "stop" to "Stop",
                "done" to "Done",
                "tryAgain" to "Try again",
                "copyText" to "Copy text",
                "openOnPhone" to "Open on phone",
                "linkBusy" to "Finish or stop what is on the screen, then open the link again.",
            ),
        )
    }
}

/** Pure-Kotlin JSON parser for `crates/totaldrop-wear-jni` DTO envelopes. */
internal object WearBridgeJson {
    fun parseShownText(json: String): WearShownText {
        val obj = JSONObject(json)
        return WearShownText(
            text = obj.optString("text", ""),
            short = obj.optBoolean("short", false),
            hidden = obj.optBoolean("hidden", false),
        )
    }

    fun parseL10nBundle(json: String): WearL10nBundle {
        val obj = JSONObject(json)
        val stringsObj = obj.optJSONObject("strings")
        val map = LinkedHashMap<String, String>()
        if (stringsObj != null) {
            val keys = stringsObj.keys()
            while (keys.hasNext()) {
                val k = keys.next()
                map[k] = stringsObj.optString(k, k)
            }
        }
        return WearL10nBundle(
            tag = obj.optString("tag", "en"),
            rtl = obj.optBoolean("rtl", false),
            draft = obj.optBoolean("draft", false),
            strings = map,
        )
    }

    fun parseError(obj: JSONObject): WearTransferError {
        val kindName = obj.optString("kind", "Other")
        val kind = WearErrorKind.entries.firstOrNull { it.name == kindName } ?: WearErrorKind.Other
        return WearTransferError(
            kind = kind,
            detail = obj.optString("detail", ""),
            causeName = obj.optString("cause", ""),
        )
    }

    fun parseSendSessionResult(json: String): Result<WearSendSession> {
        val root = JSONObject(json)
        val err = root.optJSONObject("err")
        if (err != null) return Result.failure(parseError(err))
        val ok = root.optJSONObject("ok")
            ?: return Result.failure(WearTransferError(WearErrorKind.Other, "Malformed send response"))
        return Result.success(
            WearSendSession(
                handle = ok.getLong("handle"),
                code = ok.getString("code"),
                items = ok.optLong("items", 0L),
                totalBytes = ok.optLong("totalBytes", 0L),
            ),
        )
    }

    fun parseIncomingOfferResult(json: String): Result<WearIncomingOffer> {
        val root = JSONObject(json)
        val err = root.optJSONObject("err")
        if (err != null) return Result.failure(parseError(err))
        val ok = root.optJSONObject("ok")
            ?: return Result.failure(WearTransferError(WearErrorKind.Other, "Malformed offer response"))
        return Result.success(
            WearIncomingOffer(
                handle = ok.getLong("handle"),
                files = ok.optLong("files", 0L),
                folders = ok.optLong("folders", 0L),
                totalBytes = ok.optLong("totalBytes", 0L),
                names = jsonStringList(ok.optJSONArray("names")),
                words = jsonStringList(ok.optJSONArray("words")),
                isText = ok.optBoolean("isText", false),
            ),
        )
    }

    fun parseUnitResult(json: String): Result<Unit> {
        val root = JSONObject(json)
        val err = root.optJSONObject("err")
        return if (err != null) Result.failure(parseError(err)) else Result.success(Unit)
    }

    fun parseTransferEvent(json: String): WearTransferEvent {
        val obj = JSONObject(json)
        val kindName = obj.optString("kind", "Failed")
        val kind = WearEventKind.entries.firstOrNull { it.name == kindName } ?: WearEventKind.Failed
        val summaryObj = obj.optJSONObject("summary")
        val summary = summaryObj?.let {
            WearTransferSummary(
                filesOk = it.optLong("filesOk", 0L),
                filesFailed = it.optLong("filesFailed", 0L),
                bytes = it.optLong("bytes", 0L),
                saved = jsonStringList(it.optJSONArray("saved")),
                text = if (it.isNull("text")) null else it.optString("text"),
            )
        }
        val errObj = obj.optJSONObject("error")
        return WearTransferEvent(
            kind = kind,
            words = jsonStringList(obj.optJSONArray("words")),
            done = obj.optLong("done", 0L),
            total = obj.optLong("total", 0L),
            summary = summary,
            error = errObj?.let(::parseError),
        )
    }

    private fun jsonStringList(arr: JSONArray?): List<String> {
        if (arr == null) return emptyList()
        return List(arr.length()) { idx -> arr.optString(idx, "") }
    }
}

/**
 * T19 explicit-intent pre-filter (mirrors `ui-m3-expressive` & `ui-android-tv`):
 * allows ONLY `https://totaldrop.app/r#…` and `totaldrop://r/…` before forwarding to Rust.
 */
object WearLinkGuard {
    fun isSupportedReceiveLink(rawUri: String?): Boolean {
        if (rawUri.isNullOrBlank() || rawUri.length > 1024) return false
        val uri = runCatching { URI(rawUri) }.getOrNull() ?: return false
        val scheme = uri.scheme?.lowercase(Locale.ROOT) ?: return false
        val host = uri.host?.lowercase(Locale.ROOT) ?: return false
        val path = uri.rawPath.orEmpty()
        return when (scheme) {
            "https" -> host == "totaldrop.app" && path == "/r" && uri.rawQuery == null
            "totaldrop" -> host == "r" && uri.rawQuery == null
            else -> false
        }
    }
}

/**
 * Regional floor-rounded percentage formatting (#483, ADR 0008):
 * `995 / 1000` always reports `99%`, never `100%` prematurely.
 */
data class FloorPercent(
    val wholePercent: Int,
    val regionalLabel: String,
)

fun computeFloorPercent(
    done: Long,
    total: Long,
    regionLocale: Locale = Locale.getDefault(Locale.Category.FORMAT),
): FloorPercent {
    val clamped = when {
        total <= 0L || done <= 0L -> 0
        done >= total -> 100
        else -> ((done.coerceAtMost(Long.MAX_VALUE / 100L) * 100L) / total).toInt().coerceIn(0, 99)
    }
    val formatter = NumberFormat.getPercentInstance(regionLocale).apply {
        maximumFractionDigits = 0
        minimumFractionDigits = 0
    }
    return FloorPercent(
        wholePercent = clamped,
        regionalLabel = formatter.format(clamped / 100.0),
    )
}

/** SI byte size fallback matching `totaldrop-l10n` rules. */
fun formatSiBytes(
    bytes: Long,
    regionLocale: Locale = Locale.getDefault(Locale.Category.FORMAT),
): String {
    if (bytes < 1000L) return "$bytes B"
    val units = arrayOf("kB", "MB", "GB", "TB")
    var value = bytes.toDouble() / 1000.0
    var unitIndex = 0
    while (value >= 999.5 && unitIndex < units.lastIndex) {
        value /= 1000.0
        unitIndex++
    }
    val nf = NumberFormat.getNumberInstance(regionLocale).apply {
        if (value < 10.0) {
            minimumFractionDigits = 1
            maximumFractionDigits = 1
        } else {
            minimumFractionDigits = 0
            maximumFractionDigits = 0
        }
    }
    return "${nf.format(value)} ${units[unitIndex]}"
}

/**
 * Computes the safe inscribed-square side length for rendering a QR code on a
 * circular watch display (`diameter / sqrt(2)`) minus margin so corners never clip.
 */
fun inscribedSquareDp(screenWidthDp: Int, marginDp: Int = 16): Int {
    val safeSide = floor(screenWidthDp / sqrt(2.0)).toInt() - marginDp
    return safeSide.coerceAtLeast(96)
}

/**
 * High-contrast offline vector QR code sized inside a circular watch screen's
 * inscribed safe square so any phone or laptop camera can scan it directly off the wrist.
 */
@Composable
fun WearQrPairingCard(
    content: String,
    accessibilityLabel: String,
    modifier: Modifier = Modifier,
    size: Dp = 128.dp,
) {
    val matrix = remember(content) {
        val hints = mapOf(
            EncodeHintType.ERROR_CORRECTION to ErrorCorrectionLevel.M,
            EncodeHintType.CHARACTER_SET to "UTF-8",
            EncodeHintType.MARGIN to 1,
        )
        QRCodeWriter().encode(content, BarcodeFormat.QR_CODE, 0, 0, hints)
    }

    Box(
        modifier = modifier
            .size(size)
            .clip(RoundedCornerShape(12.dp))
            .background(Color.White)
            .padding(8.dp)
            .semantics { contentDescription = accessibilityLabel },
    ) {
        Canvas(modifier = Modifier.size(size - 16.dp)) {
            val cols = matrix.width.coerceAtLeast(1)
            val rows = matrix.height.coerceAtLeast(1)
            val cellW = this.size.width / cols
            val cellH = this.size.height / rows
            for (y in 0 until rows) {
                for (x in 0 until cols) {
                    if (matrix.get(x, y)) {
                        drawRect(
                            color = Color.Black,
                            topLeft = Offset(x * cellW, y * cellH),
                            size = Size(cellW + 0.5f, cellH + 0.5f),
                        )
                    }
                }
            }
        }
    }
}
