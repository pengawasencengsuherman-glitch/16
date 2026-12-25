package com.example

import com.example.core.EngineConfig
import com.example.core.MarketRegime
import com.example.core.MarketSession
import com.example.core.PlaybookType
import com.example.core.SignalDirection
import com.example.core.SignalStatus
import com.example.core.SmtDivergenceState
import com.example.core.TradingSignal
import com.example.data.ai.isTransientGeminiError
import com.example.data.cloud.CloudEngineSettingsDoc
import com.example.data.cloud.CloudSignalDoc
import com.example.data.cloud.sanitizeFirestoreDocId
import kotlinx.coroutines.CancellationException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CloudAiAndPerfTest {

    @Test
    fun sanitizeFirestoreDocId_producesRuleSafeBoundedIds() {
        assertEquals("SIG_2026_A_BUY", sanitizeFirestoreDocId("SIG.2026/A:BUY"))
        assertTrue(sanitizeFirestoreDocId("x".repeat(200)).length == 128)
        assertTrue(sanitizeFirestoreDocId("   ").startsWith("doc_"))
        assertTrue(sanitizeFirestoreDocId("ok-id_123").matches(Regex("^[a-zA-Z0-9_\\-]+$")))
    }

    @Test
    fun cloudSignalMaps_matchRulesWithoutGhostIdField() {
        val sig = TradingSignal(
            idempotencyKey = "SIG-TEST-1",
            timestampMs = 1735000000000L,
            expiresAtMs = 1735005400000L,
            playbook = PlaybookType.A_TREND,
            direction = SignalDirection.BUY,
            entryPrice = 2650.0,
            stopLoss = 2642.0,
            tp1Price = 2664.0,
            tp2Price = 2678.0,
            netRr = 1.75,
            grossRr = 1.9,
            suggestedLots = 0.05,
            riskPctUsed = 0.5,
            atrM15 = 4.2,
            spreadAtSignal = 0.25,
            sRawAtSignal = 1.2,
            sNormAtSignal = 0.4,
            regime = MarketRegime.TRENDING,
            session = MarketSession.LONDON_KILLZONE,
            htfBias = "BULLISH",
            smtState = SmtDivergenceState.NONE,
            status = SignalStatus.ACTIVE,
            rationale = "Test setup",
            realizedR = null
        )

        val createMap = CloudSignalDoc.createMap("alice", sig)
        assertFalse(createMap.containsKey("id"))
        assertEquals("alice", createMap["userId"])
        assertEquals("A", createMap["playbookCode"])
        assertFalse(createMap.containsKey("realizedR"))

        val updateMap = CloudSignalDoc.updateOutcomeMap(sig.copy(status = SignalStatus.WIN, realizedR = 1.75))
        assertEquals(setOf("status", "rationale", "realizedR", "updatedAt"), updateMap.keys)
        assertFalse(updateMap.containsKey("userId"))
        assertFalse(updateMap.containsKey("entryPrice"))
    }

    @Test
    fun cloudSettingsDoc_roundTripsSafelyWithinBounds() {
        val cfg = EngineConfig(
            equityUsd = 5000.0,
            baseRiskPct = 0.75,
            brokerPreset = "STANDARD",
            minConfluenceAlerts = 4,
            isSwapFree = true,
            pollingIntervalSec = 5
        )
        val createMap = CloudEngineSettingsDoc.createMap("alice", cfg)
        assertFalse(createMap.containsKey("id"))
        assertEquals(true, createMap["swapFree"])
        assertFalse(createMap.containsKey("isSwapFree"))

        val doc = CloudEngineSettingsDoc(
            equityUsd = 5000.0,
            baseRiskPct = 0.75,
            brokerPreset = "STANDARD",
            minConfluenceAlerts = 4,
            swapFree = true,
            pollingIntervalSec = 5
        )
        val applied = doc.applyTo(EngineConfig())
        assertEquals(5000.0, applied.equityUsd, 0.001)
        assertEquals(0.75, applied.baseRiskPct, 0.001)
        assertEquals(4, applied.minConfluenceAlerts)
        assertTrue(applied.isSwapFree)
    }

    @Test
    fun geminiErrorClassifier_blocksNonTransientAndCancellation() {
        assertFalse(isTransientGeminiError(CancellationException("cancelled")))
        assertFalse(isTransientGeminiError(IllegalArgumentException("HTTP 400 invalid argument")))
        assertFalse(isTransientGeminiError(SecurityException("HTTP 403 App Check rejected")))
    }
}
