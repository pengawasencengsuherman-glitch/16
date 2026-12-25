package com.example

import com.example.core.AcademicQuantEngines
import com.example.core.AllEnginesRecap
import com.example.core.ApexDirection
import com.example.core.AppHealthMonitor
import com.example.core.BacktestEngine
import com.example.core.Candle
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.Calendar
import java.util.TimeZone
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import kotlin.io.path.createTempDirectory
import kotlin.math.sin

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class EndToEndHardeningTest {

    private fun makeSeries(count: Int, stepMs: Long, startPx: Double = 2300.0): List<Candle> {
        val baseTs = 1_736_121_600_000L // Mon 2025-01-06 00:00 UTC
        var px = startPx
        val out = ArrayList<Candle>(count)
        for (i in 0 until count) {
            val regime = when {
                i < count / 3 -> 1.4
                i < (2 * count) / 3 -> -1.2
                else -> 1.6
            }
            val wave = sin(i * 0.22) * 3.5
            val open = px
            val close = (px + regime + wave * 0.35).coerceAtLeast(1500.0)
            val high = maxOf(open, close) + 3.0 + (i % 4) * 0.5
            val low = minOf(open, close) - 2.8 - (i % 3) * 0.4
            out.add(Candle(baseTs + i * stepMs, open, high, low, close, 900.0 + (i % 9) * 110.0))
            px = close
        }
        return out
    }

    @Test
    fun all17Engines_withBothM15AndH1_haveExactSplitsAndValidMetricsJson() {
        val m15 = makeSeries(count = 420, stepMs = 15L * 60_000L, startPx = 2620.0)
        val h1 = makeSeries(count = 520, stepMs = 60L * 60_000L, startPx = 2580.0)

        val recap = AllEnginesRecap.buildAllEnginesRecap(
            candlesM15 = m15,
            candlesH1 = h1,
            useAtrTrailForAll = true,
            dailySwapUsdPerOz = 0.08
        )

        assertEquals(17, recap.entries.size)
        assertEquals(17, recap.rows.size)
        recap.entries.forEach { e ->
            assertEquals("BUY+SELL trades mismatch for ${e.engineName}", e.totalTrades, e.buyTrades + e.sellTrades)
            assertEquals("BUY+SELL netR mismatch for ${e.engineName}", e.totalNetR, e.buyNetR + e.sellNetR, 1e-6)
            assertTrue("winRatePct must be finite for ${e.engineName}", e.winRatePct.isFinite())
            assertTrue("profitFactor must be finite for ${e.engineName}", e.profitFactor.isFinite())
            assertTrue("dsrPct must be in [0,100] for ${e.engineName}", e.dsrPct.isFinite() && e.dsrPct in 0.0..100.0)
            assertTrue("tStat must be finite for ${e.engineName}", e.tStat.isFinite())
        }

        val report = AllEnginesRecap.toBacktestReport(recap, 0.49)
        val json = JSONObject(BacktestEngine.toMetricsJson(report))
        assertEquals(17, json.getJSONArray("leaderboard").length())
    }

    @Test
    fun legacyV1WithSplits_matchesRowTotalsAndRespectsSwapCost() {
        val m15 = makeSeries(count = 450, stepMs = 15L * 60_000L, startPx = 2600.0)
        val h1 = makeSeries(count = 200, stepMs = 60L * 60_000L, startPx = 2590.0)

        val (repFree, retsFree, splitsFree) = BacktestEngine.runLegacyWithSplits(
            candlesM15 = m15,
            candlesH1 = h1,
            dailySwapUsdPerOz = 0.0
        )
        val (repSwap, _, _) = BacktestEngine.runLegacyWithSplits(
            candlesM15 = m15,
            candlesH1 = h1,
            dailySwapUsdPerOz = 0.30
        )

        repFree.rows.forEach { row ->
            val split = splitsFree[row.engineName]
            val rets = retsFree[row.engineName]
            assertTrue("Missing split for ${row.engineName}", split != null)
            assertTrue("Missing returns for ${row.engineName}", rets != null)
            assertEquals("Returns count mismatch for ${row.engineName}", row.totalTrades, rets!!.size)
            assertEquals("Split trade count mismatch for ${row.engineName}", row.totalTrades, split!!.buyTrades + split.sellTrades)
            assertEquals("Split netR mismatch for ${row.engineName}", row.totalNetR, split.buyNetR + split.sellNetR, 1e-6)
        }

        val netFree = repFree.rows.sumOf { it.totalNetR }
        val netSwap = repSwap.rows.sumOf { it.totalNetR }
        assertTrue("Expected swap netR ($netSwap) <= swap-free ($netFree)", netSwap <= netFree + 1e-9)
    }

    @Test
    fun academicEvaluateLatest_handlesWarmupAndValidGeometry() {
        val short = makeSeries(count = 30, stepMs = 60L * 60_000L)
        val warmupSigs = AcademicQuantEngines.evaluateLatest(short)
        assertEquals(3, warmupSigs.size)
        assertTrue(warmupSigs.none { it.isActionable })

        val full = makeSeries(count = 320, stepMs = 60L * 60_000L)
        val sigs = AcademicQuantEngines.evaluateLatest(full)
        assertEquals(3, sigs.size)
        sigs.forEach { sig ->
            when (sig.direction) {
                ApexDirection.BUY -> {
                    assertTrue(sig.stopLoss < sig.entryPrice)
                    assertTrue(sig.tp1Price > sig.entryPrice)
                    assertTrue(sig.tp2Price > sig.tp1Price)
                }
                ApexDirection.SELL -> {
                    assertTrue(sig.stopLoss > sig.entryPrice)
                    assertTrue(sig.tp1Price < sig.entryPrice)
                    assertTrue(sig.tp2Price < sig.tp1Price)
                }
                ApexDirection.NEUTRAL -> assertFalse(sig.isActionable)
            }
        }
    }

    @Test
    fun sessDrift_blocksRolloverAndWeekendBars() {
        val nyTz = TimeZone.getTimeZone("America/New_York")
        val rolloverTs = Calendar.getInstance(nyTz).apply {
            set(2026, Calendar.JANUARY, 15, 17, 15, 0)
            set(Calendar.MILLISECOND, 0)
        }.timeInMillis
        val saturdayTs = Calendar.getInstance(nyTz).apply {
            set(2026, Calendar.JANUARY, 17, 12, 0, 0)
            set(Calendar.MILLISECOND, 0)
        }.timeInMillis

        val baseBars = makeSeries(count = 160, stepMs = 60L * 60_000L)
        val rolloverBars = baseBars.dropLast(1) + baseBars.last().copy(timestampMs = rolloverTs, close = 9999.0, high = 10000.0)
        val weekendBars = baseBars.dropLast(1) + baseBars.last().copy(timestampMs = saturdayTs, close = 9999.0, high = 10000.0)

        val rolloverSig = AcademicQuantEngines.evaluateLatest(rolloverBars).first { it.engineName == AcademicQuantEngines.NAME_SESSDRIFT }
        val weekendSig = AcademicQuantEngines.evaluateLatest(weekendBars).first { it.engineName == AcademicQuantEngines.NAME_SESSDRIFT }

        assertFalse("Rollover must block SESSDRIFT-L V1", rolloverSig.isActionable)
        assertTrue(rolloverSig.readout.contains("Rollover", ignoreCase = true))
        assertFalse("Weekend must block SESSDRIFT-L V1", weekendSig.isActionable)
        assertTrue(weekendSig.readout.contains("Akhir Pekan", ignoreCase = true))
    }

    @Test
    fun appHealthMonitor_handlesConcurrentWritesWithoutCorruption() {
        val tmpDir = createTempDirectory("zuhri_concurrent_health").toFile()
        val errorRef = AtomicReference<Throwable?>(null)
        val pool = Executors.newFixedThreadPool(8)
        val latch = CountDownLatch(8)
        try {
            AppHealthMonitor.resetForTest()
            AppHealthMonitor.init(tmpDir)
            repeat(8) { worker ->
                pool.execute {
                    try {
                        for (i in 0 until 25) {
                            AppHealthMonitor.recordHeartbeat(1_750_000_000_000L + worker * 100L + i)
                            if (i % 5 == 0) AppHealthMonitor.recordAutoRestart()
                            if (i % 10 == 0) AppHealthMonitor.recordMaintenance(1)
                        }
                    } catch (t: Throwable) {
                        errorRef.compareAndSet(null, t)
                    } finally {
                        latch.countDown()
                    }
                }
            }
            assertTrue("Concurrent writes timed out", latch.await(15, TimeUnit.SECONDS))
            assertTrue("Unexpected concurrency error: ${errorRef.get()}", errorRef.get() == null)

            // Reload from disk and verify intact state
            AppHealthMonitor.resetForTest()
            AppHealthMonitor.init(tmpDir)
            val snap = AppHealthMonitor.snapshot()
            assertEquals(40, snap.autoRestartCount)
            assertEquals(24, snap.prunedExportsCount)
            assertTrue(snap.lastHeartbeatMs >= 1_750_000_000_000L)
        } finally {
            pool.shutdownNow()
            AppHealthMonitor.resetForTest()
            tmpDir.deleteRecursively()
        }
    }
}
