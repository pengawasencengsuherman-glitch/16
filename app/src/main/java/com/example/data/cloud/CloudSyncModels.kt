package com.example.data.cloud

import androidx.annotation.Keep
import com.example.core.EngineConfig
import com.example.core.MarketRegime
import com.example.core.MarketSession
import com.example.core.PlaybookType
import com.example.core.SignalDirection
import com.example.core.SignalStatus
import com.example.core.SmtDivergenceState
import com.example.core.TradingSignal
import com.google.firebase.Timestamp
import com.google.firebase.firestore.DocumentId
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.IgnoreExtraProperties
import com.google.firebase.firestore.ServerTimestamp

private val SAFE_ID_REGEX = Regex("[^a-zA-Z0-9_\\-]")

/**
 * Sanitizes any local idempotency key into a Firestore-rule-compliant document ID (^[a-zA-Z0-9_\-]{1,128}$).
 */
fun sanitizeFirestoreDocId(raw: String): String {
    val cleaned = raw.trim().replace(SAFE_ID_REGEX, "_")
    val nonEmpty = if (cleaned.isEmpty()) "doc_${System.currentTimeMillis()}" else cleaned
    return nonEmpty.take(128)
}

@Keep
@IgnoreExtraProperties
data class CloudUserProfile(
    @DocumentId val id: String = "",
    val userId: String = "",
    val displayName: String = "",
    val lastSyncMs: Long = 0L,
    @ServerTimestamp val createdAt: Timestamp? = null,
    @ServerTimestamp val updatedAt: Timestamp? = null
)

@Keep
@IgnoreExtraProperties
data class CloudSignalDoc(
    @DocumentId val id: String = "",
    val userId: String = "",
    val idempotencyKey: String = "",
    val timestampMs: Long = 0L,
    val playbookCode: String = "A",
    val direction: String = "BUY",
    val status: String = "ACTIVE",
    val entryPrice: Double = 0.0,
    val stopLoss: Double = 0.0,
    val tp1Price: Double = 0.0,
    val tp2Price: Double = 0.0,
    val netRr: Double = 0.0,
    val suggestedLots: Double = 0.0,
    val realizedR: Double? = null,
    val rationale: String = "",
    val regime: String = "TRANSITION",
    val session: String = "INTER_SESSION",
    @ServerTimestamp val createdAt: Timestamp? = null,
    @ServerTimestamp val updatedAt: Timestamp? = null
) {
    fun toDomain(): TradingSignal = TradingSignal(
        idempotencyKey = idempotencyKey.ifBlank { id },
        timestampMs = timestampMs,
        expiresAtMs = timestampMs + 90L * 60_000L,
        playbook = PlaybookType.entries.firstOrNull { it.code == playbookCode } ?: PlaybookType.A_TREND,
        direction = if (direction == "SELL") SignalDirection.SELL else SignalDirection.BUY,
        entryPrice = entryPrice,
        stopLoss = stopLoss,
        tp1Price = tp1Price,
        tp2Price = tp2Price,
        netRr = netRr,
        grossRr = netRr,
        suggestedLots = suggestedLots,
        riskPctUsed = 0.0,
        atrM15 = 0.0,
        spreadAtSignal = 0.0,
        sRawAtSignal = 0.0,
        sNormAtSignal = 0.0,
        regime = MarketRegime.entries.firstOrNull { it.name == regime } ?: MarketRegime.TRANSITION,
        session = MarketSession.entries.firstOrNull { it.name == session } ?: MarketSession.INTER_SESSION,
        htfBias = "NETRAL",
        smtState = SmtDivergenceState.NONE,
        status = SignalStatus.entries.firstOrNull { it.name == status } ?: SignalStatus.ACTIVE,
        rationale = rationale,
        realizedR = realizedR
    )

    companion object {
        fun createMap(uid: String, signal: TradingSignal): Map<String, Any> {
            val base = mutableMapOf<String, Any>(
                "userId" to uid,
                "idempotencyKey" to signal.idempotencyKey.take(160),
                "timestampMs" to signal.timestampMs.coerceAtLeast(1L),
                "playbookCode" to signal.playbook.code,
                "direction" to signal.direction.name,
                "status" to signal.status.name,
                "entryPrice" to signal.entryPrice.coerceIn(0.01, 99999.0),
                "stopLoss" to signal.stopLoss.coerceIn(0.01, 99999.0),
                "tp1Price" to signal.tp1Price.coerceIn(0.01, 99999.0),
                "tp2Price" to signal.tp2Price.coerceIn(0.01, 99999.0),
                "netRr" to signal.netRr.coerceIn(-10.0, 100.0),
                "suggestedLots" to signal.suggestedLots.coerceIn(0.0, 1000.0),
                "rationale" to signal.rationale.take(1200),
                "regime" to signal.regime.name.take(64),
                "session" to signal.session.name.take(64),
                "createdAt" to FieldValue.serverTimestamp(),
                "updatedAt" to FieldValue.serverTimestamp()
            )
            signal.realizedR?.takeIf { it.isFinite() }?.let { r ->
                base["realizedR"] = r.coerceIn(-50.0, 50.0)
            }
            return base
        }

        fun updateOutcomeMap(signal: TradingSignal): Map<String, Any> {
            val map = mutableMapOf<String, Any>(
                "status" to signal.status.name,
                "rationale" to signal.rationale.take(1200),
                "updatedAt" to FieldValue.serverTimestamp()
            )
            signal.realizedR?.takeIf { it.isFinite() }?.let { r ->
                map["realizedR"] = r.coerceIn(-50.0, 50.0)
            }
            return map
        }
    }
}

@Keep
@IgnoreExtraProperties
data class CloudEngineSettingsDoc(
    @DocumentId val id: String = "",
    val userId: String = "",
    val equityUsd: Double = 1000.0,
    val baseRiskPct: Double = 0.5,
    val brokerPreset: String = "ECN_RAW",
    val commissionRtPerLot: Double = 7.0,
    val slippageBufferUsd: Double = 0.2,
    val brokerSpreadOffsetUsd: Double = 0.0,
    val brokerPriceOffsetUsd: Double = 0.0,
    val minConfluenceAlerts: Int = 3,
    val minStopFloorPct: Double = 0.27,
    val swapFree: Boolean = true,
    val dailySwapUsdPerOz: Double = 0.0,
    val blockNyOpenWhipsaw: Boolean = true,
    val onlyPrimeSessionsAlert: Boolean = false,
    val pollingIntervalSec: Int = 3,
    @ServerTimestamp val createdAt: Timestamp? = null,
    @ServerTimestamp val updatedAt: Timestamp? = null
) {
    fun applyTo(base: EngineConfig): EngineConfig = base.copy(
        equityUsd = equityUsd.coerceIn(0.0, 100_000_000.0),
        baseRiskPct = baseRiskPct.coerceIn(0.05, 10.0),
        brokerPreset = brokerPreset.ifBlank { base.brokerPreset },
        commissionRtPerLot = commissionRtPerLot.coerceIn(0.0, 200.0),
        slippageBufferUsd = slippageBufferUsd.coerceIn(0.0, 20.0),
        brokerSpreadOffsetUsd = brokerSpreadOffsetUsd.coerceIn(0.0, 20.0),
        brokerPriceOffsetUsd = brokerPriceOffsetUsd.coerceIn(-50.0, 50.0),
        minConfluenceAlerts = minConfluenceAlerts.coerceIn(2, 10),
        minStopFloorPct = minStopFloorPct.coerceIn(0.0, 5.0),
        isSwapFree = swapFree,
        dailySwapUsdPerOz = dailySwapUsdPerOz.coerceIn(0.0, 20.0),
        blockNyOpenWhipsaw = blockNyOpenWhipsaw,
        onlyPrimeSessionsAlert = onlyPrimeSessionsAlert,
        pollingIntervalSec = pollingIntervalSec.coerceIn(1, 60)
    )

    companion object {
        fun createMap(uid: String, cfg: EngineConfig): Map<String, Any> = mapOf(
            "userId" to uid,
            "equityUsd" to cfg.equityUsd.coerceIn(0.0, 100_000_000.0),
            "baseRiskPct" to cfg.baseRiskPct.coerceIn(0.05, 10.0),
            "brokerPreset" to cfg.brokerPreset.ifBlank { "ECN_RAW" }.take(40),
            "commissionRtPerLot" to cfg.commissionRtPerLot.coerceIn(0.0, 200.0),
            "slippageBufferUsd" to cfg.slippageBufferUsd.coerceIn(0.0, 20.0),
            "brokerSpreadOffsetUsd" to cfg.brokerSpreadOffsetUsd.coerceIn(0.0, 20.0),
            "brokerPriceOffsetUsd" to cfg.brokerPriceOffsetUsd.coerceIn(-50.0, 50.0),
            "minConfluenceAlerts" to cfg.minConfluenceAlerts.coerceIn(2, 10),
            "minStopFloorPct" to cfg.minStopFloorPct.coerceIn(0.0, 5.0),
            "swapFree" to cfg.isSwapFree,
            "dailySwapUsdPerOz" to cfg.dailySwapUsdPerOz.coerceIn(0.0, 20.0),
            "blockNyOpenWhipsaw" to cfg.blockNyOpenWhipsaw,
            "onlyPrimeSessionsAlert" to cfg.onlyPrimeSessionsAlert,
            "pollingIntervalSec" to cfg.pollingIntervalSec.coerceIn(1, 60),
            "createdAt" to FieldValue.serverTimestamp(),
            "updatedAt" to FieldValue.serverTimestamp()
        )

        fun updateMap(cfg: EngineConfig): Map<String, Any> = mapOf(
            "equityUsd" to cfg.equityUsd.coerceIn(0.0, 100_000_000.0),
            "baseRiskPct" to cfg.baseRiskPct.coerceIn(0.05, 10.0),
            "brokerPreset" to cfg.brokerPreset.ifBlank { "ECN_RAW" }.take(40),
            "commissionRtPerLot" to cfg.commissionRtPerLot.coerceIn(0.0, 200.0),
            "slippageBufferUsd" to cfg.slippageBufferUsd.coerceIn(0.0, 20.0),
            "brokerSpreadOffsetUsd" to cfg.brokerSpreadOffsetUsd.coerceIn(0.0, 20.0),
            "brokerPriceOffsetUsd" to cfg.brokerPriceOffsetUsd.coerceIn(-50.0, 50.0),
            "minConfluenceAlerts" to cfg.minConfluenceAlerts.coerceIn(2, 10),
            "minStopFloorPct" to cfg.minStopFloorPct.coerceIn(0.0, 5.0),
            "swapFree" to cfg.isSwapFree,
            "dailySwapUsdPerOz" to cfg.dailySwapUsdPerOz.coerceIn(0.0, 20.0),
            "blockNyOpenWhipsaw" to cfg.blockNyOpenWhipsaw,
            "onlyPrimeSessionsAlert" to cfg.onlyPrimeSessionsAlert,
            "pollingIntervalSec" to cfg.pollingIntervalSec.coerceIn(1, 60),
            "updatedAt" to FieldValue.serverTimestamp()
        )
    }
}

@Keep
@IgnoreExtraProperties
data class CloudAiInsightDoc(
    @DocumentId val id: String = "",
    val userId: String = "",
    val kind: String = "JOURNAL_REVIEW",
    val title: String = "",
    val body: String = "",
    val groundingStamp: String = "",
    val modelUsed: String = "",
    @ServerTimestamp val createdAt: Timestamp? = null,
    @ServerTimestamp val updatedAt: Timestamp? = null
)
