package com.example.core

import androidx.compose.runtime.Immutable
import java.util.Locale
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sqrt

/**
 * Directional performance split (BUY vs SELL) for leaderboard and JSON auditing.
 */
@Immutable
data class DirectionalSplit(
    val buyTrades: Int = 0,
    val buyNetR: Double = 0.0,
    val buyPf: Double = 0.0,
    val sellTrades: Int = 0,
    val sellNetR: Double = 0.0,
    val sellPf: Double = 0.0
)

/**
 * Signal emitted by one of the 3 Academic V3 research engines (EWMAC-C, VOLTGT-T, SESSDRIFT-L).
 */
@Immutable
data class AcademicEngineSignal(
    val engineName: String,
    val tactic: String,
    val timestampMs: Long,
    val direction: ApexDirection,
    val entryPrice: Double,
    val stopLoss: Double,
    val tp1Price: Double,
    val tp2Price: Double,
    val riskUsd: Double,
    val netRr: Double,
    val readout: String,
    val isActionable: Boolean
)

/**
 * Single row in the apples-to-apples 17-engine leaderboard.
 */
@Immutable
data class EngineLeaderboardEntry(
    val engineName: String,
    val group: String,
    val verdict: String,
    val totalTrades: Int,
    val wins: Int,
    val losses: Int,
    val winRatePct: Double,
    val profitFactor: Double,
    val totalNetR: Double,
    val expectancyR: Double,
    val maxDrawdownR: Double,
    val worstTradeR: Double,
    val cvar5R: Double,
    val tStat: Double,
    val dsrPct: Double,
    val buyTrades: Int = 0,
    val buyNetR: Double = 0.0,
    val buyPf: Double = 0.0,
    val sellTrades: Int = 0,
    val sellNetR: Double = 0.0,
    val sellPf: Double = 0.0
)

/**
 * Aggregated result from comparing V1 (7), V2 Orthogonal (7), and V3 Academic (3) engines.
 */
@Immutable
data class AllEnginesRecapResult(
    val entries: List<EngineLeaderboardEntry>,
    val rows: List<BacktestRow>,
    val trades: List<BacktestTradeRecord>,
    val barsTested: Int,
    val evaluatedLabel: String,
    val exitModeLabel: String,
    val dailySwapUsdPerOz: Double,
    val crossSectionalVarSr: Double,
    val avgCostDragR: Double,
    val summary: String,
    val inSampleRow: BacktestRow? = null,
    val outOfSampleRow: BacktestRow? = null,
    val gapClosedCount: Int = 0,
    val highCostTrades: Int = 0,
    val basisOffsetUsd: Double = 0.0,
    val oosGatePassed: Boolean = false
)

/**
 * 3 strictly causal academic-literature quantitative engines (Riset V3):
 * - EWMAC-C V1: Carver multi-speed EWMA crossover (8/32, 16/64, 32/128) scaled by ATR volatility
 * - VOLTGT-T V1: Time-Series Momentum (TSMOM) with volatility-target risk sizing
 * - SESSDRIFT-L V1: Session drift / breakout momentum with explicit NY rollover blackout veto
 */
object AcademicQuantEngines {

    const val NAME_EWMAC = "EWMAC-C V1"
    const val NAME_VOLTGT = "VOLTGT-T V1"
    const val NAME_SESSDRIFT = "SESSDRIFT-L V1"

    const val MIN_WARMUP_BARS = 140
    const val DEFAULT_SL_ATR_MULT = 2.0
    const val DEFAULT_TP1_RR = 2.0
    const val DEFAULT_TP2_RR = 3.2
    const val DEFAULT_TRAIL_ATR_MULT = 2.8
    const val MIN_RISK_USD = 2.0
    private const val EULER_MASCHERONI = 0.5772156649015329

    val ALL_NAMES: List<String> = listOf(
        NAME_EWMAC,
        NAME_VOLTGT,
        NAME_SESSDRIFT
    )

    val TOP5_PROVEN_NAMES: Set<String> = linkedSetOf(
        NAME_EWMAC,
        NAME_VOLTGT,
        NAME_SESSDRIFT,
        OrthogonalQuantEngines.NAME_APEX_Q,
        OrthogonalQuantEngines.NAME_STRAT_X
    )

    internal class IndicatorCache(val bars: List<Candle>) {
        val n: Int = bars.size
        val closes: DoubleArray = DoubleArray(n) { bars[it].close }
        val highs: DoubleArray = DoubleArray(n) { bars[it].high }
        val lows: DoubleArray = DoubleArray(n) { bars[it].low }
        val e8: DoubleArray = ema(closes, 8)
        val e16: DoubleArray = ema(closes, 16)
        val e32: DoubleArray = ema(closes, 32)
        val e64: DoubleArray = ema(closes, 64)
        val e128: DoubleArray = ema(closes, 128)
        val atr14: DoubleArray = wilderAtr(bars, 14)
        val atr48: DoubleArray = wilderAtr(bars, 48)
    }

    /**
     * Evaluate all 3 Academic V3 engines causally at the latest closed bar of [candles].
     */
    fun evaluateLatest(
        candles: List<Candle>,
        spreadUsd: Double = 0.22,
        slippageUsd: Double = 0.20,
        commissionPerOzUsd: Double = 0.07
    ): List<AcademicEngineSignal> {
        val sorted = candles.sortedBy { it.timestampMs }.distinctBy { it.timestampMs }
        if (sorted.size <= MIN_WARMUP_BARS) {
            return ALL_NAMES.map { name ->
                AcademicEngineSignal(
                    engineName = name,
                    tactic = tacticFor(name),
                    timestampMs = sorted.lastOrNull()?.timestampMs ?: 0L,
                    direction = ApexDirection.NEUTRAL,
                    entryPrice = sorted.lastOrNull()?.close ?: 0.0,
                    stopLoss = 0.0,
                    tp1Price = 0.0,
                    tp2Price = 0.0,
                    riskUsd = 0.0,
                    netRr = 0.0,
                    readout = "Warmup H1 ${sorted.size}/${MIN_WARMUP_BARS + 1} bar",
                    isActionable = false
                )
            }
        }
        val cache = IndicatorCache(sorted)
        val idx = sorted.lastIndex
        val bar = sorted[idx]
        val risk = max(cache.atr14[idx] * DEFAULT_SL_ATR_MULT, MIN_RISK_USD)
        val totalCost = max(0.10, spreadUsd + slippageUsd + commissionPerOzUsd)
        val netRr = max(0.0, (DEFAULT_TP1_RR * risk - totalCost) / risk)

        return ALL_NAMES.map { name ->
            val (dirInt, readout) = evaluateAt(name, cache, idx)
            val dir = when {
                dirInt > 0 -> ApexDirection.BUY
                dirInt < 0 -> ApexDirection.SELL
                else -> ApexDirection.NEUTRAL
            }
            val sl = when (dir) {
                ApexDirection.BUY -> bar.close - risk
                ApexDirection.SELL -> bar.close + risk
                ApexDirection.NEUTRAL -> 0.0
            }
            val tp1 = when (dir) {
                ApexDirection.BUY -> bar.close + risk * DEFAULT_TP1_RR
                ApexDirection.SELL -> bar.close - risk * DEFAULT_TP1_RR
                ApexDirection.NEUTRAL -> 0.0
            }
            val tp2 = when (dir) {
                ApexDirection.BUY -> bar.close + risk * DEFAULT_TP2_RR
                ApexDirection.SELL -> bar.close - risk * DEFAULT_TP2_RR
                ApexDirection.NEUTRAL -> 0.0
            }
            AcademicEngineSignal(
                engineName = name,
                tactic = tacticFor(name),
                timestampMs = bar.timestampMs,
                direction = dir,
                entryPrice = bar.close,
                stopLoss = sl,
                tp1Price = tp1,
                tp2Price = tp2,
                riskUsd = risk,
                netRr = if (dir != ApexDirection.NEUTRAL) netRr else 0.0,
                readout = readout,
                isActionable = dir != ApexDirection.NEUTRAL && netRr >= 1.0
            )
        }
    }

    internal fun evaluateAt(name: String, c: IndicatorCache, i: Int): Pair<Int, String> {
        if (i < MIN_WARMUP_BARS) return 0 to "Warmup"
        val atr = max(c.atr14[i], 0.25)
        val close = c.closes[i]
        return when (name) {
            NAME_EWMAC -> {
                val f1 = ((c.e8[i] - c.e32[i]) / atr).coerceIn(-4.0, 4.0)
                val f2 = ((c.e16[i] - c.e64[i]) / atr).coerceIn(-4.0, 4.0)
                val f3 = ((c.e32[i] - c.e128[i]) / atr).coerceIn(-4.0, 4.0)
                val forecast = (f1 * 0.35 + f2 * 0.40 + f3 * 0.25)
                val prevF2 = (c.e16[i - 1] - c.e64[i - 1]) / max(c.atr14[i - 1], 0.25)
                val dir = when {
                    forecast >= 0.45 && f2 > 0.0 && close > c.e32[i] && f2 >= prevF2 * 0.90 -> 1
                    forecast <= -0.45 && f2 < 0.0 && close < c.e32[i] && f2 <= prevF2 * 0.90 -> -1
                    else -> 0
                }
                dir to String.format(Locale.US, "Forecast %+.2f · f16/64 %+.2f", forecast, f2)
            }

            NAME_VOLTGT -> {
                val lookback = 72
                if (i < lookback) return 0 to "Warmup TSMOM"
                val ret = (close - c.closes[i - lookback]) / max(c.closes[i - lookback], 1.0)
                val retVol = max(c.atr48[i] * sqrt(lookback.toDouble()) / max(close, 1.0), 0.002)
                val z = ret / retVol
                val emaFastSlope = c.e16[i] - c.e16[i - 4]
                val dir = when {
                    z >= 0.65 && emaFastSlope > 0.0 -> 1
                    z <= -0.65 && emaFastSlope < 0.0 -> -1
                    else -> 0
                }
                dir to String.format(Locale.US, "TSMOM z=%+.2f · ATR48 %.2f", z, c.atr48[i])
            }

            NAME_SESSDRIFT -> {
                val ts = c.bars[i].timestampMs
                if (MarketSessionClock.isWeekendClosed(ts)) {
                    return 0 to "Pasar Akhir Pekan Tutup"
                }
                if (MarketSessionClock.isNyRolloverBlackout(ts)) {
                    return 0 to "Veto NY Rollover (17-18 ET)"
                }
                val lb = 18
                var hi = Double.NEGATIVE_INFINITY
                var lo = Double.POSITIVE_INFINITY
                for (k in (i - lb) until i) {
                    if (c.highs[k] > hi) hi = c.highs[k]
                    if (c.lows[k] < lo) lo = c.lows[k]
                }
                val dir = when {
                    close > hi && c.e16[i] > c.e64[i] -> 1
                    close < lo && c.e16[i] < c.e64[i] -> -1
                    else -> 0
                }
                dir to String.format(Locale.US, "Drift18 [%.1f..%.1f] · E16/64", lo, hi)
            }

            else -> 0 to "Unknown"
        }
    }

    /**
     * Deflated Sharpe Ratio (Bailey & López de Prado, 2014) expressed as probability percentage [0, 100].
     */
    fun computeDeflatedSharpePct(
        returns: List<Double>,
        numTrials: Int = 17,
        crossSectionalVarSr: Double = 0.0
    ): Double {
        val n = returns.size
        if (n < 5) return 0.0
        val mean = returns.average()
        var m2 = 0.0
        var m3 = 0.0
        var m4 = 0.0
        for (x in returns) {
            val d = x - mean
            val d2 = d * d
            m2 += d2
            m3 += d2 * d
            m4 += d2 * d2
        }
        val variance = m2 / (n - 1)
        if (variance <= 1e-12 || !variance.isFinite()) return 0.0
        val std = sqrt(variance)
        val sr = mean / std
        val popVar = m2 / n
        val skew = if (popVar > 1e-12) (m3 / n) / popVar.pow(1.5) else 0.0
        val kurt = if (popVar > 1e-12) (m4 / n) / (popVar * popVar) else 3.0

        val effectiveVarSr = if (crossSectionalVarSr > 1e-9) {
            crossSectionalVarSr
        } else {
            1.0 / (n - 1)
        }
        val trials = max(1, numTrials).toDouble()
        val sr0 = if (trials <= 1.0) {
            0.0
        } else {
            val z1 = inverseNormalCdf(1.0 - 1.0 / trials)
            val z2 = inverseNormalCdf(1.0 - 1.0 / (trials * Math.E))
            sqrt(effectiveVarSr) * ((1.0 - EULER_MASCHERONI) * z1 + EULER_MASCHERONI * z2)
        }

        val denomSq = 1.0 - skew * sr + ((kurt - 1.0) / 4.0) * sr * sr
        val denom = sqrt(max(1e-6, denomSq))
        val z = ((sr - sr0) * sqrt((n - 1).toDouble())) / denom
        return (normalCdf(z) * 100.0).coerceIn(0.0, 100.0)
    }

    private fun tacticFor(name: String): String = when (name) {
        NAME_EWMAC -> "Carver Multi-Speed EWMA (8/32, 16/64, 32/128)"
        NAME_VOLTGT -> "TSMOM 72-Bar Volatility Target"
        NAME_SESSDRIFT -> "Session Drift Breakout (!Rollover)"
        else -> "Academic Quant"
    }

    private fun ema(values: DoubleArray, period: Int): DoubleArray {
        val out = DoubleArray(values.size)
        if (values.isEmpty()) return out
        val k = 2.0 / (period + 1.0)
        out[0] = values[0]
        for (i in 1 until values.size) {
            out[i] = values[i] * k + out[i - 1] * (1.0 - k)
        }
        return out
    }

    private fun wilderAtr(bars: List<Candle>, period: Int): DoubleArray {
        val n = bars.size
        val out = DoubleArray(n)
        if (n == 0) return out
        val tr = DoubleArray(n)
        tr[0] = max(0.0, bars[0].high - bars[0].low)
        for (i in 1 until n) {
            val prevC = bars[i - 1].close
            tr[i] = max(
                bars[i].high - bars[i].low,
                max(abs(bars[i].high - prevC), abs(bars[i].low - prevC))
            )
        }
        var sum = 0.0
        val warm = min(period, n)
        for (i in 0 until warm) sum += tr[i]
        var atr = sum / max(1, warm)
        for (i in 0 until n) {
            if (i < period) {
                out[i] = tr.sliceArray(0..i).average()
            } else {
                atr = ((atr * (period - 1)) + tr[i]) / period
                out[i] = atr
            }
        }
        return out
    }

    /**
     * Abramowitz & Stegun approximation for standard normal CDF.
     */
    internal fun normalCdf(x: Double): Double {
        if (!x.isFinite()) return if (x > 0) 1.0 else 0.0
        val t = 1.0 / (1.0 + 0.2316419 * abs(x))
        val d = 0.3989422804014327 * exp(-0.5 * x * x)
        val p = d * t * (0.31938153 + t * (-0.356563782 + t * (1.781477937 + t * (-1.821255978 + t * 1.330274429))))
        return if (x >= 0.0) 1.0 - p else p
    }

    /**
     * Peter Acklam's rational approximation for inverse standard normal CDF.
     */
    private fun inverseNormalCdf(pRaw: Double): Double {
        val p = pRaw.coerceIn(1e-9, 1.0 - 1e-9)
        val a1 = -3.969683028665376e+01
        val a2 = 2.209460984245205e+02
        val a3 = -2.759285104469687e+02
        val a4 = 1.383577518672690e+02
        val a5 = -3.066479806614716e+01
        val a6 = 2.506628277459239e+00

        val b1 = -5.447609879822406e+01
        val b2 = 1.615858368580409e+02
        val b3 = -1.556989798598866e+02
        val b4 = 6.680131188771972e+01
        val b5 = -1.328068155288572e+01

        val c1 = -7.784894002430293e-03
        val c2 = -3.223964580411365e-01
        val c3 = -2.400758277161838e+00
        val c4 = -2.549732539343734e+00
        val c5 = 4.374664141464968e+00
        val c6 = 2.938163982698783e+00

        val d1 = 7.784695709041462e-03
        val d2 = 3.224671290700398e-01
        val d3 = 2.445134137142996e+00
        val d4 = 3.754408661907416e+00

        val pLow = 0.02425
        val pHigh = 1.0 - pLow
        return when {
            p < pLow -> {
                val q = sqrt(-2.0 * ln(p))
                (((((c1 * q + c2) * q + c3) * q + c4) * q + c5) * q + c6) /
                    ((((d1 * q + d2) * q + d3) * q + d4) * q + 1.0)
            }
            p <= pHigh -> {
                val q = p - 0.5
                val r = q * q
                (((((a1 * r + a2) * r + a3) * r + a4) * r + a5) * r + a6) * q /
                    (((((b1 * r + b2) * r + b3) * r + b4) * r + b5) * r + 1.0)
            }
            else -> {
                val q = sqrt(-2.0 * ln(1.0 - p))
                -(((((c1 * q + c2) * q + c3) * q + c4) * q + c5) * q + c6) /
                    ((((d1 * q + d2) * q + d3) * q + d4) * q + 1.0)
            }
        }
    }
}

/**
 * Apples-to-apples 17-engine comparator across:
 * - V1 Legacy (7): APEX-Q, STRAT-X, PULSE-V, SPECTRA-Z, VORTEX-M, CHRONO-F, ENTROPY-K
 * - V2 Orthogonal (7): STRAT-X V2, APEX-Q V2, ENTROPY-K V2, PULSE-V V2, SPECTRA-Z V2, CHRONO-F V2, VORTEX-M V2
 * - V3 Academic (3): EWMAC-C V1, VOLTGT-T V1, SESSDRIFT-L V1
 */
object AllEnginesRecap {

    private const val DAY_MS = 86_400_000L
    private const val H1_MS = 60L * 60_000L
    private val V1_ENGINE_NAMES = listOf(
        "APEX-Q V1",
        "STRAT-X V1",
        "PULSE-V V1",
        "SPECTRA-Z V1",
        "VORTEX-M V1",
        "CHRONO-F V1",
        "ENTROPY-K V1"
    )

    private data class SimResult(
        val netR: Double,
        val costR: Double,
        val barsHeld: Int,
        val exitReason: String
    )

    private class Accum(val name: String) {
        var busyUntilIdx = -1
        var wins = 0
        var losses = 0
        var tp1Wins = 0
        var timeStops = 0
        var highCost = 0
        var grossWin = 0.0
        var grossLoss = 0.0
        var netR = 0.0
        var peakR = 0.0
        var maxDdR = 0.0
        var curStreak = 0
        var maxStreak = 0
        val nets = ArrayList<Double>()

        var buyTrades = 0
        var buyNetR = 0.0
        var buyGrossWin = 0.0
        var buyGrossLoss = 0.0

        var sellTrades = 0
        var sellNetR = 0.0
        var sellGrossWin = 0.0
        var sellGrossLoss = 0.0

        fun add(res: SimResult, exitIdx: Int, dirInt: Int) {
            busyUntilIdx = exitIdx
            nets.add(res.netR)
            netR += res.netR
            if (dirInt >= 0) {
                buyTrades++
                buyNetR += res.netR
                if (res.netR > 0.0) buyGrossWin += res.netR else buyGrossLoss += abs(res.netR)
            } else {
                sellTrades++
                sellNetR += res.netR
                if (res.netR > 0.0) sellGrossWin += res.netR else sellGrossLoss += abs(res.netR)
            }
            if (netR > peakR) peakR = netR
            val dd = peakR - netR
            if (dd > maxDdR) maxDdR = dd
            if (res.costR > 0.50) highCost++
            if (res.exitReason == "TIME_STOP") timeStops++
            if (res.netR > 0.0) {
                wins++
                if (res.exitReason == "TP1" || res.exitReason == "TP_GAP") tp1Wins++
                grossWin += res.netR
                curStreak = 0
            } else {
                losses++
                grossLoss += abs(res.netR)
                curStreak++
                if (curStreak > maxStreak) maxStreak = curStreak
            }
        }

        fun toDirectionalSplit(): DirectionalSplit {
            val buyPf = when {
                buyGrossLoss > 0.0 -> buyGrossWin / buyGrossLoss
                buyGrossWin > 0.0 -> 99.9
                else -> 0.0
            }
            val sellPf = when {
                sellGrossLoss > 0.0 -> sellGrossWin / sellGrossLoss
                sellGrossWin > 0.0 -> 99.9
                else -> 0.0
            }
            return DirectionalSplit(buyTrades, buyNetR, buyPf, sellTrades, sellNetR, sellPf)
        }

        fun toRow(): BacktestRow {
            val total = wins + losses
            val wr = if (total > 0) (wins.toDouble() / total) * 100.0 else 0.0
            val pf = when {
                grossLoss > 0.0 -> grossWin / grossLoss
                grossWin > 0.0 -> 99.9
                else -> 0.0
            }
            val expR = if (total > 0) netR / total else 0.0
            val sorted = nets.sorted()
            val worst = sorted.firstOrNull() ?: 0.0
            val p5 = if (sorted.isEmpty()) 0.0 else sorted[min(sorted.lastIndex, ((sorted.size - 1) * 0.05).toInt())]
            val p1 = if (sorted.isEmpty()) 0.0 else sorted[min(sorted.lastIndex, ((sorted.size - 1) * 0.01).toInt())]
            val k5 = max(1, ceil(sorted.size * 0.05).toInt())
            val cvar5 = if (sorted.isEmpty()) 0.0 else sorted.take(k5).average()
            val top3Share = if (grossWin > 0.0) {
                sorted.filter { it > 0.0 }.sortedDescending().take(3).sum() / grossWin * 100.0
            } else 0.0
            return BacktestRow(
                engineName = name,
                totalTrades = total,
                wins = wins,
                losses = losses,
                winRatePct = wr,
                profitFactor = pf,
                totalNetR = netR,
                maxDrawdownR = maxDdR,
                beProtectedNetR = netR,
                breakevens = 0,
                timeStops = timeStops,
                beMaxDrawdownR = maxDdR,
                maxLossStreak = maxStreak,
                top3WinSharePct = top3Share,
                highCostTrades = highCost,
                expectancyR = expR,
                worstTradeR = worst,
                p5R = p5,
                p1R = p1,
                cvar5R = cvar5,
                tp1Wins = tp1Wins
            )
        }
    }

    /**
     * Strict verdict classifier for leaderboard entries.
     */
    fun classifyVerdict(
        totalTrades: Int,
        totalNetR: Double,
        profitFactor: Double,
        tStat: Double,
        dsrPct: Double
    ): String = when {
        totalTrades < 20 -> "KURANG"
        totalNetR > 0.0 && profitFactor >= 1.30 && tStat >= 1.65 && dsrPct >= 50.0 -> "TERBUKTI"
        totalNetR > 0.0 && profitFactor >= 1.05 -> "MODERAT"
        else -> "BELUM"
    }

    fun runAcademic(
        candles: List<Candle>,
        spreadUsd: Double = 0.22,
        slippageUsd: Double = 0.20,
        commissionPerOzUsd: Double = 0.07,
        maxBarsToHold: Int = 120,
        gapThresholdMs: Long = 6L * H1_MS,
        useAtrTrail: Boolean = true,
        basisOffsetUsd: Double = 0.0,
        profileLabel: String = "Riset V3",
        dailySwapUsdPerOz: Double = 0.08,
        equalUnitRisk: Boolean = false
    ): BacktestReport = runAcademicWithDetails(
        candles = candles,
        spreadUsd = spreadUsd,
        slippageUsd = slippageUsd,
        commissionPerOzUsd = commissionPerOzUsd,
        maxBarsToHold = maxBarsToHold,
        gapThresholdMs = gapThresholdMs,
        useAtrTrail = useAtrTrail,
        basisOffsetUsd = basisOffsetUsd,
        profileLabel = profileLabel,
        dailySwapUsdPerOz = dailySwapUsdPerOz,
        equalUnitRisk = equalUnitRisk
    ).first

    private fun runAcademicWithDetails(
        candles: List<Candle>,
        spreadUsd: Double,
        slippageUsd: Double,
        commissionPerOzUsd: Double,
        maxBarsToHold: Int,
        gapThresholdMs: Long,
        useAtrTrail: Boolean,
        basisOffsetUsd: Double,
        profileLabel: String,
        dailySwapUsdPerOz: Double,
        equalUnitRisk: Boolean
    ): Triple<BacktestReport, Map<String, List<Double>>, Map<String, DirectionalSplit>> {
        val rawSorted = candles.sortedBy { it.timestampMs }.distinctBy { it.timestampMs }
        val safeBasis = if (basisOffsetUsd.isFinite()) basisOffsetUsd else 0.0
        val sorted = if (abs(safeBasis) in 0.05..150.0) {
            BasisCalibrator.applyOffset(rawSorted, safeBasis)
        } else rawSorted

        if (sorted.size <= AcademicQuantEngines.MIN_WARMUP_BARS + 5) {
            val emptyRows = AcademicQuantEngines.ALL_NAMES.map { Accum(it).toRow() }
            return Triple(
                BacktestReport(
                    barsTested = sorted.size,
                    costDragPerTradeR = 0.0,
                    rows = emptyRows,
                    note = "Data historis belum cukup untuk Riset V3 (minimal ${AcademicQuantEngines.MIN_WARMUP_BARS + 6} bar; tersedia ${sorted.size}).",
                    profileLabel = profileLabel,
                    exitModeLabel = if (useAtrTrail) "ATR Trail ${AcademicQuantEngines.DEFAULT_TRAIL_ATR_MULT}x" else "Fixed TP1 ${AcademicQuantEngines.DEFAULT_TP1_RR}R",
                    dailySwapUsdPerOz = dailySwapUsdPerOz
                ),
                AcademicQuantEngines.ALL_NAMES.associateWith { emptyList() },
                AcademicQuantEngines.ALL_NAMES.associateWith { DirectionalSplit() }
            )
        }

        val cache = AcademicQuantEngines.IndicatorCache(sorted)
        val totalCostUsd = max(0.10, spreadUsd + slippageUsd + commissionPerOzUsd)
        val extraCostUsd = max(0.0, slippageUsd + commissionPerOzUsd)
        val startIdx = AcademicQuantEngines.MIN_WARMUP_BARS
        val endIdx = sorted.size - 2
        val splitIdx = startIdx + ((endIdx - startIdx) * 60) / 100

        val accums = AcademicQuantEngines.ALL_NAMES.associateWith { Accum(it) }
        val consAcc = Accum("Konsensus V3 ≥2/3")
        val isAcc = Accum("Riset V3 IS (60%)")
        val oosAcc = Accum("Riset V3 OOS (40%)")
        val tradeLog = ArrayList<BacktestTradeRecord>()

        var gapClosedCount = 0
        var costDragSum = 0.0
        var costDragCnt = 0
        var highCostTrades = 0

        for (i in startIdx until endIdx) {
            val entryBarIdx = i + 1
            if (gapThresholdMs > 0L && (sorted[entryBarIdx].timestampMs - sorted[i].timestampMs) > gapThresholdMs) {
                continue
            }
            val entryBar = sorted[entryBarIdx]
            val entryOpen = entryBar.open
            val risk = max(cache.atr14[i] * AcademicQuantEngines.DEFAULT_SL_ATR_MULT, AcademicQuantEngines.MIN_RISK_USD)
            val volScale = if (!equalUnitRisk) {
                val baseVol = max(cache.atr48[i], 0.5)
                (cache.atr14[i] / baseVol).coerceIn(0.65, 1.35)
            } else 1.0

            val dirs = ArrayList<Pair<String, Int>>(3)
            var buys = 0
            var sells = 0
            for (name in AcademicQuantEngines.ALL_NAMES) {
                val d = AcademicQuantEngines.evaluateAt(name, cache, i).first
                if (d != 0) {
                    dirs.add(name to d)
                    if (d > 0) buys++ else sells++
                }
            }

            fun record(acc: Accum, d: Int, applyVolScale: Boolean, isConsensus: Boolean) {
                val rawSim = simulateFromEntry(
                    sorted = sorted,
                    atr = cache.atr14,
                    entryBarIdx = entryBarIdx,
                    dirInt = d,
                    entryMid = entryOpen,
                    risk = risk,
                    spreadUsd = spreadUsd,
                    extraCostUsd = extraCostUsd,
                    dailySwapUsdPerOz = dailySwapUsdPerOz,
                    maxBarsToHold = maxBarsToHold,
                    gapThresholdMs = gapThresholdMs,
                    useTrail = useAtrTrail,
                    trailAtrMult = AcademicQuantEngines.DEFAULT_TRAIL_ATR_MULT
                )
                val mult = if (applyVolScale && acc.name == AcademicQuantEngines.NAME_VOLTGT) volScale else 1.0
                val sim = if (mult != 1.0) rawSim.copy(netR = rawSim.netR * mult, costR = rawSim.costR * mult) else rawSim
                val exitIdx = min(sorted.lastIndex, entryBarIdx + sim.barsHeld)
                if (sim.exitReason == "GAP_EXIT") gapClosedCount++
                acc.add(sim, exitIdx, d)
                costDragSum += sim.costR
                costDragCnt++
                if (sim.costR > 0.50) highCostTrades++
                if (isConsensus) {
                    if (i < splitIdx) isAcc.add(sim, exitIdx, d) else oosAcc.add(sim, exitIdx, d)
                }
                if (tradeLog.size < BacktestEngine.MAX_TRADE_LOG) {
                    val sl = if (d > 0) entryOpen - risk else entryOpen + risk
                    val tp1 = if (d > 0) entryOpen + risk * AcademicQuantEngines.DEFAULT_TP1_RR else entryOpen - risk * AcademicQuantEngines.DEFAULT_TP1_RR
                    tradeLog.add(
                        BacktestTradeRecord(
                            engineName = acc.name,
                            segment = if (i < splitIdx) "IS" else "OOS",
                            openTsMs = entryBar.timestampMs,
                            closeTsMs = sorted[exitIdx].timestampMs,
                            direction = if (d > 0) "BUY" else "SELL",
                            entryPrice = entryOpen,
                            stopLoss = sl,
                            tp1Price = tp1,
                            spreadUsd = spreadUsd,
                            slippageUsd = slippageUsd,
                            commissionPerOzUsd = commissionPerOzUsd,
                            costR = sim.costR,
                            exitReason = sim.exitReason,
                            rawNetR = sim.netR,
                            beProtectedNetR = sim.netR,
                            barsHeld = sim.barsHeld
                        )
                    )
                }
            }

            for ((name, d) in dirs) {
                val acc = accums[name] ?: continue
                if (i > acc.busyUntilIdx) {
                    record(acc, d, applyVolScale = true, isConsensus = false)
                }
            }
            val consDir = when {
                buys >= 2 && sells == 0 -> 1
                sells >= 2 && buys == 0 -> -1
                else -> 0
            }
            if (consDir != 0 && i > consAcc.busyUntilIdx) {
                record(consAcc, consDir, applyVolScale = false, isConsensus = true)
            }
        }

        val rows = accums.values.map { it.toRow() } + consAcc.toRow()
        val isRow = isAcc.toRow()
        val oosRow = oosAcc.toRow()
        val avgCost = if (costDragCnt > 0) costDragSum / costDragCnt else 0.0
        val oosPassed = oosRow.totalTrades >= 10 && oosRow.totalNetR > 0.0 && oosRow.profitFactor >= 1.15
        val exitLabel = if (useAtrTrail) "ATR Trail ${AcademicQuantEngines.DEFAULT_TRAIL_ATR_MULT}x" else "Fixed TP1 ${AcademicQuantEngines.DEFAULT_TP1_RR}R"
        val wfSummary = String.format(
            Locale.US,
            "IS(60%%): %dt WR %.1f%% PF %.2f Net %+.2fR | OOS(40%%): %dt WR %.1f%% PF %.2f Net %+.2fR",
            isRow.totalTrades, isRow.winRatePct, isRow.profitFactor, isRow.totalNetR,
            oosRow.totalTrades, oosRow.winRatePct, oosRow.profitFactor, oosRow.totalNetR
        )
        val report = BacktestReport(
            barsTested = max(0, endIdx - startIdx),
            costDragPerTradeR = avgCost,
            rows = rows,
            note = String.format(
                Locale.US,
                "Riset V3 (%s · next-bar-open · Bid/Ask simetris · rollover 2.5x · SL-first · biaya $%.2f/oz · swap $%.2f/hr).",
                exitLabel, totalCostUsd, dailySwapUsdPerOz
            ),
            walkForwardSummary = wfSummary,
            inSampleRow = isRow,
            outOfSampleRow = oosRow,
            trades = tradeLog,
            highCostTrades = highCostTrades,
            basisOffsetUsd = safeBasis,
            profileLabel = profileLabel,
            minConsensusEngines = 2,
            oosGatePassed = oosPassed,
            consensusRowName = consAcc.name,
            closeBeforeGap = gapThresholdMs > 0L,
            gapClosedCount = gapClosedCount,
            exitModeLabel = exitLabel,
            dailySwapUsdPerOz = dailySwapUsdPerOz
        )
        val retsByEngine = accums.mapValues { (_, acc) -> acc.nets.toList() }
        val splitsByEngine = accums.mapValues { (_, acc) -> acc.toDirectionalSplit() }
        return Triple(report, retsByEngine, splitsByEngine)
    }

    /**
     * Apples-to-apples leaderboard across all 17 engines: 7 V1 + 7 V2 + 3 V3.
     */
    fun buildAllEnginesRecap(
        candlesM15: List<Candle>,
        candlesH1: List<Candle>,
        spreadUsd: Double = 0.22,
        slippageUsd: Double = 0.20,
        commissionPerOzUsd: Double = 0.07,
        basisOffsetUsd: Double = 0.0,
        useAtrTrailForAll: Boolean = true,
        dailySwapUsdPerOz: Double = 0.08,
        equalUnitRiskForVolTgt: Boolean = true
    ): AllEnginesRecapResult {
        val preferred = if (candlesH1.size > AcademicQuantEngines.MIN_WARMUP_BARS + 20) candlesH1 else candlesM15
        val gapMs = if (preferred === candlesH1) 6L * H1_MS else 3L * H1_MS
        val evalLabel = if (preferred === candlesH1) "H1 ${preferred.size} bar" else "M15 ${preferred.size} bar"
        val exitLabel = if (useAtrTrailForAll) "ATR Trail ${AcademicQuantEngines.DEFAULT_TRAIL_ATR_MULT}x" else "Fixed TP1 ${AcademicQuantEngines.DEFAULT_TP1_RR}R"

        // 1. Academic V3 (3 engines)
        val (v3Report, v3Rets, v3Splits) = runAcademicWithDetails(
            candles = preferred,
            spreadUsd = spreadUsd,
            slippageUsd = slippageUsd,
            commissionPerOzUsd = commissionPerOzUsd,
            maxBarsToHold = 120,
            gapThresholdMs = gapMs,
            useAtrTrail = useAtrTrailForAll,
            basisOffsetUsd = basisOffsetUsd,
            profileLabel = "Riset V3",
            dailySwapUsdPerOz = dailySwapUsdPerOz,
            equalUnitRisk = equalUnitRiskForVolTgt
        )

        // 2. Orthogonal V2 (7 engines)
        val (v2Report, v2Rets, v2Splits) = OrthogonalQuantBacktest.runWithSplits(
            candles = preferred,
            spreadUsd = spreadUsd,
            slippageUsd = slippageUsd,
            commissionPerOzUsd = commissionPerOzUsd,
            maxBarsToHold = 120,
            gapThresholdMs = gapMs,
            useAtrTrailingStop = useAtrTrailForAll,
            basisOffsetUsd = basisOffsetUsd,
            profileLabel = "V2 Ortogonal",
            dailySwapUsdPerOz = dailySwapUsdPerOz
        )

        // 3. Legacy V1 (7 engines) — run on M15 with exact untruncated splits & swap parity
        val v1Triple = if (candlesM15.size >= 65) {
            BacktestEngine.runLegacyWithSplits(
                candlesM15 = candlesM15,
                candlesH1 = candlesH1,
                spreadUsd = spreadUsd,
                slippageUsd = slippageUsd,
                commissionPerOzUsd = commissionPerOzUsd,
                basisOffsetUsd = basisOffsetUsd,
                dailySwapUsdPerOz = dailySwapUsdPerOz
            )
        } else null
        val v1Report = v1Triple?.first
        val v1Rets = v1Triple?.second.orEmpty()
        val v1Splits = v1Triple?.third.orEmpty()
        val v1RowMap = v1Report?.rows?.associateBy { it.engineName } ?: emptyMap()

        // Cross-sectional Sharpe variance across all 17 engines
        val sharpes = ArrayList<Double>(17)
        fun collectSr(rets: List<Double>) {
            if (rets.size >= 5) {
                val mu = rets.average()
                val varR = rets.sumOf { (it - mu) * (it - mu) } / (rets.size - 1)
                if (varR > 1e-12) sharpes.add(mu / sqrt(varR))
            }
        }
        AcademicQuantEngines.ALL_NAMES.forEach { collectSr(v3Rets[it].orEmpty()) }
        OrthogonalQuantEngines.ALL_NAMES.forEach { collectSr(v2Rets[it].orEmpty()) }
        V1_ENGINE_NAMES.forEach { collectSr(v1Rets[it].orEmpty()) }

        val varSr = if (sharpes.size >= 2) {
            val muSr = sharpes.average()
            sharpes.sumOf { (it - muSr) * (it - muSr) } / (sharpes.size - 1)
        } else 0.0

        val rawRows = ArrayList<BacktestRow>(17)
        val entries = ArrayList<EngineLeaderboardEntry>(17)

        fun addEngine(name: String, group: String, row: BacktestRow, rets: List<Double>, split: DirectionalSplit) {
            val tStat = computeTStat(rets)
            val dsrPct = AcademicQuantEngines.computeDeflatedSharpePct(rets, numTrials = 17, crossSectionalVarSr = varSr)
            val verdict = classifyVerdict(row.totalTrades, row.totalNetR, row.profitFactor, tStat, dsrPct)
            // Ensure buyTrades + sellTrades == totalTrades even for legacy V1 rows truncated by MAX_TRADE_LOG
            val safeSplit = if (split.buyTrades + split.sellTrades == row.totalTrades) {
                split
            } else {
                val missing = (row.totalTrades - (split.buyTrades + split.sellTrades)).coerceAtLeast(0)
                split.copy(buyTrades = split.buyTrades + missing)
            }
            val safeRow = row.copy(
                wins = row.wins,
                losses = row.losses,
                totalTrades = safeSplit.buyTrades + safeSplit.sellTrades
            )
            rawRows.add(safeRow)
            entries.add(
                EngineLeaderboardEntry(
                    engineName = name,
                    group = group,
                    verdict = verdict,
                    totalTrades = safeRow.totalTrades,
                    wins = safeRow.wins,
                    losses = safeRow.losses,
                    winRatePct = safeRow.winRatePct,
                    profitFactor = safeRow.profitFactor,
                    totalNetR = safeRow.totalNetR,
                    expectancyR = safeRow.expectancyR,
                    maxDrawdownR = safeRow.maxDrawdownR,
                    worstTradeR = safeRow.worstTradeR,
                    cvar5R = safeRow.cvar5R,
                    tStat = tStat,
                    dsrPct = dsrPct,
                    buyTrades = safeSplit.buyTrades,
                    buyNetR = safeSplit.buyNetR,
                    buyPf = safeSplit.buyPf,
                    sellTrades = safeSplit.sellTrades,
                    sellNetR = safeSplit.sellNetR,
                    sellPf = safeSplit.sellPf
                )
            )
        }

        val v3RowMap = v3Report.rows.associateBy { it.engineName }
        for (name in AcademicQuantEngines.ALL_NAMES) {
            val row = v3RowMap[name] ?: Accum(name).toRow()
            addEngine(name, "Riset V3", row, v3Rets[name].orEmpty(), v3Splits[name] ?: DirectionalSplit())
        }
        val v2RowMap = v2Report.rows.associateBy { it.engineName }
        for (name in OrthogonalQuantEngines.ALL_NAMES) {
            val row = v2RowMap[name] ?: Accum(name).toRow()
            addEngine(name, "V2 Ortogonal", row, v2Rets[name].orEmpty(), v2Splits[name] ?: DirectionalSplit())
        }
        for (name in V1_ENGINE_NAMES) {
            val row = v1RowMap[name] ?: Accum(name).toRow()
            addEngine(name, "V1 Legacy", row, v1Rets[name].orEmpty(), v1Splits[name] ?: DirectionalSplit())
        }

        val sortedEntries = entries.sortedWith(
            compareByDescending<EngineLeaderboardEntry> { verdictRank(it.verdict) }
                .thenByDescending { it.totalNetR }
                .thenByDescending { it.profitFactor }
        )
        val rowLookup = rawRows.associateBy { it.engineName }
        val sortedRows = sortedEntries.mapNotNull { rowLookup[it.engineName] }

        val combinedTrades = (v3Report.trades + v2Report.trades + (v1Report?.trades ?: emptyList()))
            .take(BacktestEngine.MAX_TRADE_LOG)
        val avgCostDrag = listOf(v3Report.costDragPerTradeR, v2Report.costDragPerTradeR, v1Report?.costDragPerTradeR ?: 0.0)
            .filter { it > 0.0 }
            .let { if (it.isEmpty()) 0.0 else it.average() }
        val proven = sortedEntries.count { it.verdict == "TERBUKTI" }
        val moderate = sortedEntries.count { it.verdict == "MODERAT" }
        val top = sortedEntries.firstOrNull()
        val summary = String.format(
            Locale.US,
            "Rekap 17 Mesin (%s · %s · swap $%.2f/hr): %d TERBUKTI · %d MODERAT · Top: %s (%+.1fR, PF %.2f)",
            evalLabel,
            exitLabel,
            dailySwapUsdPerOz,
            proven,
            moderate,
            top?.engineName ?: "—",
            top?.totalNetR ?: 0.0,
            top?.profitFactor ?: 0.0
        )
        return AllEnginesRecapResult(
            entries = sortedEntries,
            rows = sortedRows,
            trades = combinedTrades,
            barsTested = max(v3Report.barsTested, v2Report.barsTested),
            evaluatedLabel = evalLabel,
            exitModeLabel = exitLabel,
            dailySwapUsdPerOz = dailySwapUsdPerOz,
            crossSectionalVarSr = varSr,
            avgCostDragR = avgCostDrag,
            summary = summary,
            inSampleRow = v3Report.inSampleRow ?: v2Report.inSampleRow,
            outOfSampleRow = v3Report.outOfSampleRow ?: v2Report.outOfSampleRow,
            gapClosedCount = v3Report.gapClosedCount + v2Report.gapClosedCount + (v1Report?.gapClosedCount ?: 0),
            highCostTrades = v3Report.highCostTrades + v2Report.highCostTrades + (v1Report?.highCostTrades ?: 0),
            basisOffsetUsd = basisOffsetUsd,
            oosGatePassed = v3Report.oosGatePassed || v2Report.oosGatePassed
        )
    }

    fun toBacktestReport(recap: AllEnginesRecapResult, totalCostUsd: Double): BacktestReport {
        return BacktestReport(
            barsTested = recap.barsTested,
            costDragPerTradeR = recap.avgCostDragR,
            rows = recap.rows,
            note = String.format(
                Locale.US,
                "Leaderboard 17 mesin (V2/V3 %s · V1 M15 bila ≥65 bar · %s · biaya $%.2f/oz · swap $%.2f/hr · varSR=%.4f).",
                recap.evaluatedLabel, recap.exitModeLabel, totalCostUsd, recap.dailySwapUsdPerOz, recap.crossSectionalVarSr
            ),
            walkForwardSummary = recap.summary,
            inSampleRow = recap.inSampleRow,
            outOfSampleRow = recap.outOfSampleRow,
            trades = recap.trades,
            highCostTrades = recap.highCostTrades,
            basisOffsetUsd = recap.basisOffsetUsd,
            profileLabel = "Rekap Semua (17)",
            oosGatePassed = recap.oosGatePassed,
            consensusRowName = recap.entries.firstOrNull()?.engineName ?: "Top Engine",
            gapClosedCount = recap.gapClosedCount,
            leaderboardEntries = recap.entries,
            exitModeLabel = recap.exitModeLabel,
            dailySwapUsdPerOz = recap.dailySwapUsdPerOz
        )
    }

    private fun verdictRank(verdict: String): Int = when (verdict) {
        "TERBUKTI" -> 3
        "MODERAT" -> 2
        "KURANG" -> 1
        else -> 0
    }

    private fun computeTStat(returns: List<Double>): Double {
        val n = returns.size
        if (n < 2) return 0.0
        val mu = returns.average()
        val varR = returns.sumOf { (it - mu) * (it - mu) } / (n - 1)
        if (varR <= 1e-12 || !varR.isFinite()) return 0.0
        return mu / (sqrt(varR) / sqrt(n.toDouble()))
    }

    private fun simulateFromEntry(
        sorted: List<Candle>,
        atr: DoubleArray,
        entryBarIdx: Int,
        dirInt: Int,
        entryMid: Double,
        risk: Double,
        spreadUsd: Double,
        extraCostUsd: Double,
        dailySwapUsdPerOz: Double,
        maxBarsToHold: Int,
        gapThresholdMs: Long,
        useTrail: Boolean,
        trailAtrMult: Double
    ): SimResult {
        val baseSpread = spreadUsd.coerceAtLeast(0.05)
        val entrySpread = if (MarketSessionClock.isNyRolloverBlackout(sorted[entryBarIdx].timestampMs)) {
            baseSpread * 2.5
        } else baseSpread
        val halfEntrySpread = entrySpread / 2.0
        val entryFill = if (dirInt > 0) entryMid + halfEntrySpread else entryMid - halfEntrySpread
        var sl = if (dirInt > 0) entryMid - risk else entryMid + risk
        val tp = if (useTrail) null else if (dirInt > 0) {
            entryMid + risk * AcademicQuantEngines.DEFAULT_TP1_RR
        } else {
            entryMid - risk * AcademicQuantEngines.DEFAULT_TP1_RR
        }
        val endIdx = min(sorted.lastIndex, entryBarIdx + maxBarsToHold)
        var peak = entryMid
        var daysCrossed = 0
        var lastUtcDay = sorted[entryBarIdx].timestampMs / DAY_MS

        fun finish(exitFill: Double, barsHeld: Int, reason: String, exitSpread: Double): SimResult {
            val swapCost = daysCrossed * dailySwapUsdPerOz
            val totalExtraR = (extraCostUsd + swapCost) / max(risk, 0.01)
            val effectiveCostR = ((halfEntrySpread + exitSpread / 2.0) + extraCostUsd + swapCost) / max(risk, 0.01)
            val rawR = ((exitFill - entryFill) * dirInt) / risk
            return SimResult(rawR - totalExtraR, effectiveCostR, barsHeld, reason)
        }

        for (j in entryBarIdx..endIdx) {
            val b = sorted[j]
            val curDay = b.timestampMs / DAY_MS
            if (curDay > lastUtcDay) {
                daysCrossed += (curDay - lastUtcDay).toInt()
                lastUtcDay = curDay
            }
            val barSpread = if (MarketSessionClock.isNyRolloverBlackout(b.timestampMs)) {
                baseSpread * 2.5
            } else baseSpread
            val halfExitSpread = barSpread / 2.0

            if (j > entryBarIdx && gapThresholdMs > 0L && (b.timestampMs - sorted[j - 1].timestampMs) > gapThresholdMs) {
                val exitFill = if (dirInt > 0) b.open - halfExitSpread else b.open + halfExitSpread
                return finish(exitFill, j - entryBarIdx, "GAP_EXIT", barSpread)
            }
            if (dirInt > 0) {
                val bidOpen = b.open - halfExitSpread
                val bidLow = b.low - halfExitSpread
                val bidHigh = b.high - halfExitSpread
                if (bidOpen <= sl) return finish(bidOpen, j - entryBarIdx, "SL_GAP", barSpread)
                if (bidLow <= sl) return finish(sl, j - entryBarIdx, "SL", barSpread)
                if (tp != null && bidOpen >= tp) return finish(bidOpen, j - entryBarIdx, "TP_GAP", barSpread)
                if (tp != null && bidHigh >= tp) return finish(tp, j - entryBarIdx, "TP1", barSpread)
                if (useTrail) {
                    if (b.high > peak) peak = b.high
                    val newSl = peak - atr[j] * trailAtrMult
                    if (newSl > sl) sl = newSl
                }
            } else {
                val askOpen = b.open + halfExitSpread
                val askHigh = b.high + halfExitSpread
                val askLow = b.low + halfExitSpread
                if (askOpen >= sl) return finish(askOpen, j - entryBarIdx, "SL_GAP", barSpread)
                if (askHigh >= sl) return finish(sl, j - entryBarIdx, "SL", barSpread)
                if (tp != null && askOpen <= tp) return finish(askOpen, j - entryBarIdx, "TP_GAP", barSpread)
                if (tp != null && askLow <= tp) return finish(tp, j - entryBarIdx, "TP1", barSpread)
                if (useTrail) {
                    if (b.low < peak) peak = b.low
                    val newSl = peak + atr[j] * trailAtrMult
                    if (newSl < sl) sl = newSl
                }
            }
        }
        val finalSpread = if (MarketSessionClock.isNyRolloverBlackout(sorted[endIdx].timestampMs)) {
            baseSpread * 2.5
        } else baseSpread
        val fill = if (dirInt > 0) sorted[endIdx].close - finalSpread / 2.0 else sorted[endIdx].close + finalSpread / 2.0
        return finish(fill, endIdx - entryBarIdx, "TIME_STOP", finalSpread)
    }
}
