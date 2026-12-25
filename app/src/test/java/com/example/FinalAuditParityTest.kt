package com.example

import com.example.core.AdaptiveWeightTracker
import com.example.core.ApexDirection
import com.example.core.ApexQuantSignal
import com.example.core.BacktestEngine
import com.example.core.BasisCalibrator
import com.example.core.Candle
import com.example.core.DualEngineConfluence
import com.example.core.EngineSnapshot
import com.example.core.FeedSource
import com.example.core.GlobalSafetyCheck
import com.example.core.LiveQuote
import com.example.core.MarketGuards
import com.example.core.MarketRegime
import com.example.core.MarketSession
import com.example.core.PlaybookType
import com.example.core.PulseVolSignal
import com.example.core.SignalAutoResolver
import com.example.core.SignalDirection
import com.example.core.SignalStatus
import com.example.core.SimpleActionVerdict
import com.example.core.SmtDivergenceState
import com.example.core.StratStructSignal
import com.example.core.StressTier
import com.example.core.SystemState
import com.example.core.TradingSignal
import com.example.core.VortexMicroEngine
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.Calendar
import java.util.TimeZone

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class FinalAuditParityTest {

    @Test
    fun basisCalibrator_usesMedianGeometryWhenActiveSignalIsNull() {
        val ts = 1_766_400_000_000L
        // Outlier APEX-Q has huge SL distance (20.0), while STRAT-X (6.0) and PULSE-V (8.0) are normal.
        val apex = ApexQuantSignal("APX-1", ts, ApexDirection.BUY, 80, 3600.0, 3580.0, 3630.0, 3640.0, 1.5, true, true, 0.5, 0.4, 0.8, 70.0, 0.4, emptyList(), "APX", true)
        val strat = StratStructSignal("STR-1", ts, ApexDirection.BUY, 78, 3600.0, 3594.0, 3612.0, 3618.0, 2.0, "BOS", "BULL", 0.5, 55.0, 48.0, "BULL", emptyList(), "STR", true)
        val pulse = PulseVolSignal("PLS-1", ts, ApexDirection.BUY, 76, 3600.0, 3592.0, 3614.0, 3622.0, 1.75, "SQZ", "FVG", 0.3, 1.2, "EXP", emptyList(), "PLS", true)

        val conf = DualEngineConfluence.compare(
            mainSignal = null,
            mainHtfBias = "BULLISH",
            companion = apex,
            thirdEngine = strat,
            fourthEngine = pulse,
            fifthEngine = null,
            regime = MarketRegime.TRENDING,
            adaptiveMultipliers = AdaptiveWeightTracker.multipliers(emptyMap())
        )
        assertEquals(SignalDirection.BUY, conf.direction)

        val card = BasisCalibrator.buildSimpleVerdict(
            EngineSnapshot(
                quote = LiveQuote(3600.0, 3600.2, 3600.1, 0.2, ts, ts, FeedSource.SWISSQUOTE_BBO),
                activeSignal = null,
                apexSignal = apex,
                stratSignal = strat,
                pulseSignal = pulse,
                confluence = conf,
                globalSafety = GlobalSafetyCheck(true, null)
            )
        )
        assertEquals(SimpleActionVerdict.TRIPLE_BUY, card.verdict)
        // Median SL distance of [6.0, 8.0, 20.0] is 8.0 -> 3600.1 - 8.0 = 3592.1 (NOT outlier 3580.0!)
        // Median TP distance of [12.0, 14.0, 30.0] is 14.0 -> 3600.1 + 14.0 = 3614.1
        assertEquals(3600.1, card.entryPrice ?: 0.0, 1e-6)
        assertEquals(3592.1, card.stopLoss ?: 0.0, 1e-6)
        assertEquals(3614.1, card.takeProfit ?: 0.0, 1e-6)
        assertEquals(14.0 / 8.0, card.netRr ?: 0.0, 1e-6)
    }

    @Test
    fun signalAutoResolver_skipsWallClockTimeStopDuringWeekendClosure() {
        val nyTz = TimeZone.getTimeZone("America/New_York")
        val fridayOpenMs = Calendar.getInstance(nyTz).apply {
            set(2026, Calendar.JUNE, 12, 16, 0, 0) // Friday 16:00 ET
            set(Calendar.MILLISECOND, 0)
        }.timeInMillis
        val saturdayNowMs = Calendar.getInstance(nyTz).apply {
            set(2026, Calendar.JUNE, 13, 12, 0, 0) // Saturday 12:00 ET (weekend closed)
            set(Calendar.MILLISECOND, 0)
        }.timeInMillis
        val mondayOpenMs = Calendar.getInstance(nyTz).apply {
            set(2026, Calendar.JUNE, 15, 9, 0, 0) // Monday 09:00 ET (market open)
            set(Calendar.MILLISECOND, 0)
        }.timeInMillis

        val sig = TradingSignal(
            idempotencyKey = "WKND-TS-1",
            timestampMs = fridayOpenMs,
            expiresAtMs = fridayOpenMs + 900_000L,
            playbook = PlaybookType.A_TREND,
            direction = SignalDirection.BUY,
            entryPrice = 3600.0,
            stopLoss = 3590.0,
            tp1Price = 3620.0,
            tp2Price = 3630.0,
            netRr = 1.9,
            grossRr = 2.0,
            suggestedLots = 0.05,
            riskPctUsed = 0.5,
            atrM15 = 4.0,
            spreadAtSignal = 0.25,
            sRawAtSignal = 0.8,
            sNormAtSignal = 0.4,
            regime = MarketRegime.TRENDING,
            session = MarketSession.NY_LATE_DRAIN,
            htfBias = "BULLISH",
            smtState = SmtDivergenceState.NONE,
            status = SignalStatus.ACTIVE
        )

        val weekendOutcome = SignalAutoResolver.evaluateSignal(
            signal = sig,
            quote = null,
            candlesM15AfterSignal = emptyList(),
            nowMs = saturdayNowMs,
            alreadyMovedToBe = false
        )
        assertNull("Weekend closure must not trigger wall-clock TIME_STOP", weekendOutcome)

        val mondayOutcome = SignalAutoResolver.evaluateSignal(
            signal = sig,
            quote = null,
            candlesM15AfterSignal = emptyList(),
            nowMs = mondayOpenMs,
            alreadyMovedToBe = false
        )
        assertNotNull(mondayOutcome)
        assertEquals(SignalStatus.TIME_STOP, mondayOutcome?.newStatus)
    }

    @Test
    fun marketGuards_blocksExtremeSpreadInFlatLowAtrMarket() {
        val blocked = MarketGuards.evaluateGlobalAlertSafety(
            session = MarketSession.LONDON_KILLZONE,
            minutesToHighImpactNews = null,
            spreadPrice = 2.00,
            atrM5 = 0.10,
            systemState = SystemState.ACTIVE,
            stressTier = StressTier.NORMAL
        )
        assertFalse(blocked.isSafeForConfluenceAlert)
        assertTrue(blocked.blockingReason?.contains("Spread ekstrem") == true)

        val allowed = MarketGuards.evaluateGlobalAlertSafety(
            session = MarketSession.LONDON_KILLZONE,
            minutesToHighImpactNews = null,
            spreadPrice = 0.40,
            atrM5 = 0.10,
            systemState = SystemState.ACTIVE,
            stressTier = StressTier.NORMAL
        )
        assertTrue(allowed.isSafeForConfluenceAlert)
    }

    @Test
    fun backtestEngine_runForwardsSwapCostInLegacyV1Mode() {
        val baseTs = 1_766_400_000_000L
        val m15 = (0 until 450).map { i ->
            val drift = kotlin.math.sin(i / 10.0) * 18.0 + (i * 0.08)
            val o = 3600.0 + drift
            val c = o + kotlin.math.cos(i / 5.0) * 3.5
            Candle(
                timestampMs = baseTs + i * 15L * 60_000L,
                open = o,
                high = maxOf(o, c) + 2.5,
                low = minOf(o, c) - 2.5,
                close = c,
                volume = 120.0
            )
        }
        val h1 = (0 until 150).map { i ->
            val drift = kotlin.math.sin(i / 3.0) * 18.0 + (i * 0.3)
            val o = 3600.0 + drift
            val c = o + kotlin.math.cos(i / 2.0) * 6.0
            Candle(
                timestampMs = baseTs + i * 60L * 60_000L,
                open = o,
                high = maxOf(o, c) + 4.5,
                low = minOf(o, c) - 4.5,
                close = c,
                volume = 480.0
            )
        }
        val free = BacktestEngine.run(m15, h1, dailySwapUsdPerOz = 0.0, useOrthogonalV2 = false, useAcademicV3 = false)
        val swapped = BacktestEngine.run(m15, h1, dailySwapUsdPerOz = 0.50, useOrthogonalV2 = false, useAcademicV3 = false)
        val freeNet = free.rows.sumOf { it.totalNetR }
        val swapNet = swapped.rows.sumOf { it.totalNetR }
        assertTrue("Expected Legacy V1 trades > 0", free.trades.isNotEmpty())
        assertTrue("Expected BacktestEngine.run swap net ($swapNet) <= free ($freeNet)", swapNet <= freeNet + 1e-9)
        if (free.trades.any { (it.closeTsMs / 86_400_000L) > (it.openTsMs / 86_400_000L) }) {
            assertTrue("Expected overnight swap to strictly reduce netR ($swapNet < $freeNet)", swapNet < freeNet)
        }
    }

    @Test
    fun vortexMicroEngine_handlesMixedZeroAndRealVolumeSafely() {
        val baseTs = 1_766_400_000_000L
        val bars = (0 until 48).map { i ->
            val p = 3650.0 + i * 0.4
            // Single zero-volume bar mixed into real futures volume must fall back consistently without skewing POC
            val vol = if (i == 20) 0.0 else 500.0 + i * 5.0
            Candle(baseTs + i * 900_000L, p, p + 3.0, p - 2.0, p + 0.5, vol)
        }
        val last = bars.last()
        val quote = LiveQuote(last.close - 0.1, last.close + 0.1, last.close, 0.2, last.timestampMs + 900_000L, last.timestampMs + 900_000L, FeedSource.SWISSQUOTE_BBO)
        val sig = VortexMicroEngine.evaluate(last.timestampMs + 900_000L, quote, bars)
        assertNotNull(sig)
        assertTrue(sig!!.pocPrice.isFinite() && sig.pocPrice > 3600.0)
        assertTrue(sig.netRr.isFinite())
    }
}
