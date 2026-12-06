// SPDX-FileCopyrightText: 2026 The TotalDrop Contributors
// SPDX-License-Identifier: GPL-3.0-or-later

package app.totaldrop.wear

import app.totaldrop.wear.background.WearPhoneHandoff
import app.totaldrop.wear.background.WearTransferJobService
import app.totaldrop.wear.ui.WearScreen
import app.totaldrop.wear.ui.WearTransferStage
import app.totaldrop.wear.ui.canAcceptIncomingLink
import app.totaldrop.wear.ui.shouldEnableSecureWindow
import app.totaldrop.wear.ui.shouldRedactAmbient
import app.totaldrop.wear.ui.stageRequiresSecureWindow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Locale

class WearBridgeAndSecurityTest {
    @Test
    fun floorPercentNeverRoundsUpPrematurely() {
        val enUs = Locale.US
        assertEquals(0, computeFloorPercent(0L, 1000L, enUs).wholePercent)
        assertEquals(99, computeFloorPercent(995L, 1000L, enUs).wholePercent)
        assertEquals("99%", computeFloorPercent(995L, 1000L, enUs).regionalLabel)
        assertEquals(100, computeFloorPercent(1000L, 1000L, enUs).wholePercent)
    }

    @Test
    fun floorPercentFollowsRegionalFormat() {
        val tr = Locale.forLanguageTag("tr-TR")
        assertTrue(computeFloorPercent(500L, 1000L, tr).regionalLabel.startsWith("%"))
        val de = Locale.GERMANY
        assertTrue(computeFloorPercent(500L, 1000L, de).regionalLabel.contains("50"))
    }

    @Test
    fun t19LinkGuardAcceptsOnlyCanonicalReceiveUrls() {
        assertTrue(WearLinkGuard.isSupportedReceiveLink("https://totaldrop.app/r#7-harbor-rocket"))
        assertTrue(WearLinkGuard.isSupportedReceiveLink("totaldrop://r/7-harbor-rocket"))
        assertFalse(WearLinkGuard.isSupportedReceiveLink("https://totaldrop.app/r?x=1#7-harbor-rocket"))
        assertFalse(WearLinkGuard.isSupportedReceiveLink("https://evil.example/r#7-harbor-rocket"))
        assertFalse(WearLinkGuard.isSupportedReceiveLink("http://totaldrop.app/r#7-harbor-rocket"))
        assertFalse(WearLinkGuard.isSupportedReceiveLink("javascript:alert(1)"))
        assertFalse(WearLinkGuard.isSupportedReceiveLink("https://totaldrop.app/r#" + "a".repeat(1025)))
    }

    @Test
    fun pairingUrlKeepsCodeInFragmentOnly() {
        val session = WearSendSession(handle = 1L, code = "7-harbor-rocket", items = 1L, totalBytes = 64L)
        assertEquals("https://totaldrop.app/r#7-harbor-rocket", session.pairingUrl)
        assertEquals(listOf("7", "harbor", "rocket"), session.segments)
    }

    @Test
    fun bidiFallbackRevealsHiddenOverridesWhilePreservingJoiners() {
        val spoofed = "invoice\u202Efdp.exe"
        assertEquals("invoice<U+202E>fdp.exe", JniTotalDropWearBridge.revealControlsFallback(spoofed))
        val persian = "می\u200Cخواهم"
        assertEquals(persian, JniTotalDropWearBridge.revealControlsFallback(persian))
    }

    @Test
    fun bridgeJsonParsersDecodeRustEnvelopes() {
        val okSend = """{"ok":{"handle":42,"code":"7-harbor-rocket","items":1,"totalBytes":256}}"""
        val parsedSend = WearBridgeJson.parseSendSessionResult(okSend).getOrThrow()
        assertEquals(42L, parsedSend.handle)
        assertEquals("7-harbor-rocket", parsedSend.code)

        val errJson = """{"err":{"kind":"CodeNotInUse","detail":"unknown nameplate","cause":""}}"""
        val failed = WearBridgeJson.parseIncomingOfferResult(errJson).exceptionOrNull() as WearTransferError
        assertEquals(WearErrorKind.CodeNotInUse, failed.kind)

        val eventJson = """{"kind":"Progress","words":[],"done":500,"total":1000,"summary":null,"error":null}"""
        val event = WearBridgeJson.parseTransferEvent(eventJson)
        assertEquals(WearEventKind.Progress, event.kind)
        assertEquals(500L, event.done)
        assertEquals(1000L, event.total)
    }

    @Test
    fun secureWindowAndActiveSessionIsolationProtectWristPrivacy() {
        val dummyOffer = WearIncomingOffer(1L, 1L, 0L, 100L, listOf("a.txt"), listOf("a", "b", "c", "d"), false)
        val dummySession = WearSendSession(2L, "7-harbor-rocket", 1L, 100L)

        assertFalse(stageRequiresSecureWindow(WearTransferStage.Idle))
        assertTrue(canAcceptIncomingLink(WearTransferStage.Idle))

        assertFalse(shouldEnableSecureWindow(WearTransferStage.Idle, WearScreen.Home, "", ""))
        assertFalse(shouldRedactAmbient(WearTransferStage.Idle, WearScreen.Home, "", ""))
        assertTrue(shouldEnableSecureWindow(WearTransferStage.Idle, WearScreen.Receive, "7-harbor-rocket", ""))
        assertTrue(shouldRedactAmbient(WearTransferStage.Idle, WearScreen.Receive, "7-harbor-rocket", ""))
        assertTrue(shouldEnableSecureWindow(WearTransferStage.Idle, WearScreen.Send, "", "secret note"))
        assertTrue(shouldRedactAmbient(WearTransferStage.Idle, WearScreen.Send, "", "secret note"))

        assertTrue(stageRequiresSecureWindow(WearTransferStage.OfferAwaitingDecision(dummyOffer)))
        assertFalse(canAcceptIncomingLink(WearTransferStage.OfferAwaitingDecision(dummyOffer)))

        assertTrue(stageRequiresSecureWindow(WearTransferStage.WaitingPeer(dummySession)))
        assertFalse(canAcceptIncomingLink(WearTransferStage.WaitingPeer(dummySession)))

        assertTrue(stageRequiresSecureWindow(WearTransferStage.DoneText("secret", 6L)))
        assertFalse(canAcceptIncomingLink(WearTransferStage.DoneText("secret", 6L)))
    }

    @Test
    fun phoneHandoffUrlGuardRejectsHiddenBidiAndMalformedUrls() {
        assertEquals(
            "https://example.org/docs",
            WearPhoneHandoff.isSafePhoneHandoffUrl("  https://example.org/docs  ", shownHidden = false),
        )
        assertNull(WearPhoneHandoff.isSafePhoneHandoffUrl("https://example.org/docs", shownHidden = true))
        assertNull(WearPhoneHandoff.isSafePhoneHandoffUrl("https://", shownHidden = false))
        assertNull(WearPhoneHandoff.isSafePhoneHandoffUrl("https:///path", shownHidden = false))
        assertNull(WearPhoneHandoff.isSafePhoneHandoffUrl("https://user@example.org/", shownHidden = false))
        assertNull(WearPhoneHandoff.isSafePhoneHandoffUrl("http://example.org/", shownHidden = false))
        assertNull(WearPhoneHandoff.isSafePhoneHandoffUrl("https://example.org/a b", shownHidden = false))
    }

    @Test
    fun stopTransferTokenRejectsForgedOrEmptyTokens() {
        assertNotNull(WearTransferJobService.processStopToken)
        assertTrue(WearTransferJobService.processStopToken.length >= 64)
        assertTrue(WearTransferJobService.isValidStopToken(WearTransferJobService.processStopToken))
        assertFalse(WearTransferJobService.isValidStopToken(null))
        assertFalse(WearTransferJobService.isValidStopToken(""))
        assertFalse(WearTransferJobService.isValidStopToken("0".repeat(64)))
    }

    @Test
    fun inscribedSquareFitsSafelyInsideRoundWatchScreens() {
        assertEquals(119, inscribedSquareDp(192))
        assertEquals(144, inscribedSquareDp(227))
        assertEquals(96, inscribedSquareDp(120))
    }
}
