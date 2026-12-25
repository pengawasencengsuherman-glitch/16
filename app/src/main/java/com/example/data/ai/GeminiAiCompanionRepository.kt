package com.example.data.ai

import android.util.Log
import com.example.core.EngineSnapshot
import com.example.core.MarketSessionClock
import com.example.core.SignalRecapSummary
import com.example.core.SmtDivergenceState
import com.example.core.XauCommittee
import com.google.firebase.Firebase
import com.google.firebase.ai.ai
import com.google.firebase.ai.type.Content
import com.google.firebase.ai.type.QuotaExceededException
import com.google.firebase.ai.type.RequestTimeoutException
import com.google.firebase.ai.type.ServerException
import com.google.firebase.ai.type.ThinkingLevel
import com.google.firebase.ai.type.content
import com.google.firebase.ai.type.generationConfig
import com.google.firebase.ai.type.thinkingConfig
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.withTimeout
import java.util.Locale

private const val TAG = "GeminiAiCompanion"

const val GEMINI_PRIMARY_MODEL = "gemini-4-hydrogen"
const val GEMINI_FALLBACK_MODEL = "gemini-3.5-flash-lite"
private const val PRIMARY_TIMEOUT_MS = 25_000L
private const val FALLBACK_TIMEOUT_MS = 35_000L

sealed interface AiStreamState {
    data object Idle : AiStreamState
    data class Loading(val kind: String, val title: String, val modelUsed: String) : AiStreamState
    data class Streaming(
        val kind: String,
        val title: String,
        val partialText: String,
        val groundingStamp: String,
        val modelUsed: String
    ) : AiStreamState
    data class Success(
        val kind: String,
        val insight: AiInsightResult,
        val modelUsed: String
    ) : AiStreamState
    data class Error(
        val kind: String,
        val message: String,
        val causeTag: String = ""
    ) : AiStreamState
}

/**
 * Decides whether a failed Gemini call is transient and eligible for fallback model retry.
 * Never falls back on CancellationException, HTTP 400/401/403, or App Check errors.
 */
fun isTransientGeminiError(error: Throwable): Boolean {
    if (error is CancellationException && error !is TimeoutCancellationException) return false
    if (error is TimeoutCancellationException) return true
    if (error is RequestTimeoutException) return true
    if (error is QuotaExceededException) return true
    if (error is ServerException) {
        val msg = error.message.orEmpty()
        return msg.contains("429") || msg.contains("503") || msg.contains("504") ||
            msg.contains("UNAVAILABLE", ignoreCase = true) ||
            msg.contains("RESOURCE_EXHAUSTED", ignoreCase = true) ||
            msg.contains("DEADLINE_EXCEEDED", ignoreCase = true)
    }
    return false
}

class GeminiAiCompanionRepository : AiCompanionRepository {

    override val isConnected: Boolean = true

    private val systemPrompt: Content by lazy {
        content(role = "system") {
            text(
                "Kamu adalah Coach Risiko & Disiplin Kuantitatif untuk aplikasi terminal XAUUSD 'Zuhri XAU V3'. " +
                    "Jawab SELALU dalam Bahasa Indonesia yang ringkas, tajam, objektif, dan terstruktur dengan poin bullet. " +
                    "Aturan ketat: " +
                    "(1) Hanya gunakan angka/bukti yang diberikan dalam prompt; JANGAN mengarang harga, event berita, atau statistik. " +
                    "(2) Jangan pernah menyuruh all-in, martingale, atau membuka entry saat status DITAHAN/BAHAYA/akhir pekan. " +
                    "(3) Tekankan manajemen risiko (risk %, SL lantai, BE +1.0R, spread/komisi/slippage). " +
                    "(4) Ingatkan secara singkat bila data trade masih sedikit (<30 trade)."
            )
        }
    }

    private val primaryModel by lazy {
        Firebase.ai.generativeModel(
            modelName = GEMINI_PRIMARY_MODEL,
            systemInstruction = systemPrompt,
            generationConfig = generationConfig {
                maxOutputTokens = 4096
                thinkingConfig = thinkingConfig {
                    thinkingLevel = ThinkingLevel.LOW
                }
            }
        )
    }

    private val fallbackModel by lazy {
        Firebase.ai.generativeModel(
            modelName = GEMINI_FALLBACK_MODEL,
            systemInstruction = systemPrompt,
            generationConfig = generationConfig {
                maxOutputTokens = 4096
                thinkingConfig = thinkingConfig {
                    thinkingLevel = ThinkingLevel.MINIMAL
                }
            }
        )
    }

    private fun buildJournalPrompt(recap: SignalRecapSummary): Pair<String, String> {
        val stamp = String.format(
            Locale.US,
            "BUKTI JURNAL · %s · %d trade · PF %.2f · Exp %+.2fR · MaxDD %.1fR",
            recap.period.label, recap.closedCount, recap.profitFactor, recap.expectancyR, recap.maxDrawdownR
        )
        val pbSummary = recap.playbookRows.joinToString("\n") { row ->
            String.format(
                Locale.US,
                "- Playbook %s (%s): %d trade (%dW/%dL), Net %+.2fR, WR %.0f%%",
                row.playbook.code, row.playbook.title, row.totalClosed, row.wins, row.losses, row.netR, row.winRatePct
            )
        }
        val prompt = """
            Evaluasi jurnal trading XAUUSD berikut secara jujur dan berikan 4–5 langkah perbaikan praktis:
            Periode: ${recap.period.label}
            Total sinyal selesai: ${recap.closedCount} (${recap.wins} WIN / ${recap.losses} LOSS / ${recap.breakevens} BE / ${recap.timeStops} T-STOP)
            Win Rate: ${String.format(Locale.US, "%.1f%%", recap.winRatePct)}
            Total Net R: ${String.format(Locale.US, "%+.2fR", recap.totalNetR)}
            Profit Factor: ${String.format(Locale.US, "%.2f", recap.profitFactor)}
            Expectancy per trade: ${String.format(Locale.US, "%+.2fR", recap.expectancyR)}
            Max Drawdown: ${String.format(Locale.US, "%.2fR", recap.maxDrawdownR)}
            Streak loss terburuk: ${recap.worstLossStreak}x
            Bias arah: BUY ${recap.buyClosed} (${String.format(Locale.US, "%+.2fR", recap.buyNetR)}) | SELL ${recap.sellClosed} (${String.format(Locale.US, "%+.2fR", recap.sellNetR)})

            Rincian Playbook:
            $pbSummary

            Berikan: (1) Diagnosis kekuatan & kelemahan utama, (2) Kontrol lot & risiko streak loss, (3) Playbook yang diprioritaskan/ditahan, (4) Target disiplin 1 pekan ke depan.
        """.trimIndent()
        return prompt to stamp
    }

    private fun buildMacroPrompt(snapshot: EngineSnapshot): Pair<String, String> {
        val stamp = XauCommittee.buildEvidenceStamp(snapshot)
        val nextNews = snapshot.nextHighImpactNews
        val newsSummary = if (nextNews != null) {
            String.format(
                Locale.US,
                "%s (%s WIB, %.0f menit lagi, impact %s)",
                nextNews.title,
                MarketSessionClock.formatWibShortDateTime(nextNews.timestampMs),
                snapshot.minutesToNextNews ?: 0.0,
                nextNews.impact
            )
        } else {
            "Tidak ada event Tier-1 USD terdekat"
        }
        val upcoming = snapshot.economicEvents
            .filter { it.isHighImpactUsd }
            .take(5)
            .joinToString("\n") { ev ->
                "- ${MarketSessionClock.formatWibShortDateTime(ev.timestampMs)} WIB · ${ev.title} (Est ${ev.forecast}, Prev ${ev.previous})"
            }
            .ifBlank { "- Tidak ada daftar event High-Impact USD saat ini." }

        val prompt = """
            Buat ringkasan risiko makro & disiplin eksekusi XAUUSD untuk sesi sekarang:
            Harga Spot/Mid: ${snapshot.quote?.mid?.let { String.format(Locale.US, "%.2f", it) } ?: "N/A"} | Spread: ${snapshot.quote?.spreadPrice?.let { String.format(Locale.US, "%.2f", it) } ?: "N/A"}
            Sesi aktif: ${snapshot.session.label} (tradable=${snapshot.session.isTradable})
            Rezim: ${snapshot.regime.shortLabel} | HTF Bias: ${snapshot.indicators.htfBias}
            Stres pasar: ${snapshot.stress.tier.name} (S_raw=${String.format(Locale.US, "%.2f", snapshot.stress.sRaw)})
            Status proteksi global: ${if (snapshot.globalSafety.isSafeForConfluenceAlert) "AMAN" else "DITAHAN (${snapshot.globalSafety.blockingReason ?: "guard aktif"})"}
            Konfluensi 10 mesin: ${snapshot.confluence.summary}
            DXY: ${snapshot.macro.dxyChangePct?.let { String.format(Locale.US, "%+.2f%%", it) } ?: "N/A"} | US10Y: ${snapshot.macro.us10yChangePct?.let { String.format(Locale.US, "%+.2f%%", it) } ?: "N/A"} | SMT: ${if (snapshot.macro.smtDivergence != SmtDivergenceState.NONE) snapshot.macro.smtDivergence.label else "Tidak ada"}
            Berita USD terdekat: $newsSummary
            Agenda High-Impact USD pekan ini:
            $upcoming

            Berikan: (1) Risiko volatilitas/spread saat ini, (2) Sikap posisi (Tahan / Siaga BE / Selektif), (3) Hal wajib dipantau sebelum entry berikutnya.
        """.trimIndent()
        return prompt to stamp
    }

    private fun buildCoachPrompt(
        question: String,
        snapshot: EngineSnapshot,
        recap: SignalRecapSummary
    ): Pair<String, String> {
        val stamp = String.format(
            Locale.US,
            "COACH LIVE · %s · %s · %d trade",
            snapshot.session.label, snapshot.regime.shortLabel, recap.closedCount
        )
        val prompt = """
            Pertanyaan operator: ${question.trim()}

            Konteks live terminal saat ini:
            - Harga XAUUSD: ${snapshot.quote?.mid?.let { String.format(Locale.US, "%.2f", it) } ?: "N/A"}, Spread ${snapshot.quote?.spreadPrice?.let { String.format(Locale.US, "%.2f", it) } ?: "N/A"}
            - Sesi: ${snapshot.session.label}, Rezim: ${snapshot.regime.shortLabel}, HTF Bias: ${snapshot.indicators.htfBias}
            - Stres: ${snapshot.stress.tier.name} (S_raw=${String.format(Locale.US, "%.2f", snapshot.stress.sRaw)})
            - Proteksi global: ${if (snapshot.globalSafety.isSafeForConfluenceAlert) "AMAN" else "DITAHAN (${snapshot.globalSafety.blockingReason ?: "guard aktif"})"}
            - Berita USD terdekat: ${snapshot.nextHighImpactNews?.title ?: "Tidak ada"} (${snapshot.minutesToNextNews?.let { String.format(Locale.US, "%.0f mnt", it) } ?: "-"})
            - Rekap Jurnal ${recap.period.label}: ${recap.closedCount} trade, WR ${String.format(Locale.US, "%.1f%%", recap.winRatePct)}, Net ${String.format(Locale.US, "%+.2fR", recap.totalNetR)}, PF ${String.format(Locale.US, "%.2f", recap.profitFactor)}, Streak Loss ${recap.worstLossStreak}x

            Jawab langsung, singkat, dan terukur berdasarkan data di atas.
        """.trimIndent()
        return prompt to stamp
    }

    fun reviewPerformanceStream(recap: SignalRecapSummary): Flow<AiStreamState> {
        val (prompt, stamp) = buildJournalPrompt(recap)
        val title = String.format(
            Locale.US,
            "Evaluasi AI · %s (%d trade, %+.2fR)",
            recap.period.label, recap.closedCount, recap.totalNetR
        )
        return streamWithFallback(kind = "JOURNAL_REVIEW", title = title, prompt = prompt, stamp = stamp)
    }

    fun summarizeMacroRiskStream(snapshot: EngineSnapshot): Flow<AiStreamState> {
        val (prompt, stamp) = buildMacroPrompt(snapshot)
        return streamWithFallback(
            kind = "MACRO_RISK",
            title = "Intelijen Risiko & Agenda USD (AI)",
            prompt = prompt,
            stamp = stamp
        )
    }

    fun askCoachStream(
        question: String,
        snapshot: EngineSnapshot,
        recap: SignalRecapSummary
    ): Flow<AiStreamState> {
        val cleaned = question.trim()
        if (cleaned.isEmpty()) {
            return flow {
                emit(AiStreamState.Error("COACH_QA", "Tulis pertanyaan terlebih dahulu."))
            }
        }
        val (prompt, stamp) = buildCoachPrompt(cleaned, snapshot, recap)
        return streamWithFallback(
            kind = "COACH_QA",
            title = "Jawaban Coach AI",
            prompt = prompt,
            stamp = stamp
        )
    }

    private fun streamWithFallback(
        kind: String,
        title: String,
        prompt: String,
        stamp: String
    ): Flow<AiStreamState> = flow {
        emit(AiStreamState.Loading(kind, title, GEMINI_PRIMARY_MODEL))
        val firstAttempt = runCatching {
            streamModel(primaryModel, GEMINI_PRIMARY_MODEL, PRIMARY_TIMEOUT_MS, kind, title, prompt, stamp) {
                emit(it)
            }
        }
        val finalResult = if (firstAttempt.isSuccess) {
            firstAttempt.getOrThrow() to GEMINI_PRIMARY_MODEL
        } else {
            val err = firstAttempt.exceptionOrNull()!!
            if (err is CancellationException && err !is TimeoutCancellationException) throw err
            if (isTransientGeminiError(err)) {
                Log.w(TAG, "Primary model $GEMINI_PRIMARY_MODEL failed transiently (${err::class.java.simpleName}); falling back to $GEMINI_FALLBACK_MODEL", err)
                emit(AiStreamState.Loading(kind, title, GEMINI_FALLBACK_MODEL))
                val text = streamModel(fallbackModel, GEMINI_FALLBACK_MODEL, FALLBACK_TIMEOUT_MS, kind, title, prompt, stamp) {
                    emit(it)
                }
                text to GEMINI_FALLBACK_MODEL
            } else {
                throw err
            }
        }

        val (bodyText, usedModel) = finalResult
        if (bodyText.isBlank()) {
            emit(AiStreamState.Error(kind, "Gemini mengembalikan respons kosong. Silakan coba lagi.", usedModel))
            return@flow
        }
        emit(
            AiStreamState.Success(
                kind = kind,
                insight = AiInsightResult(
                    title = title,
                    body = bodyText.trim(),
                    isPlaceholder = false,
                    notice = "Dihasilkan oleh Gemini ($usedModel) melalui Firebase AI Logic.",
                    groundingStamp = stamp
                ),
                modelUsed = usedModel
            )
        )
    }.catch { err ->
        if (err is CancellationException && err !is TimeoutCancellationException) throw err
        Log.e(TAG, "Gemini inference failed for $kind", err)
        val friendly = when {
            err is TimeoutCancellationException || err is RequestTimeoutException ->
                "Koneksi ke Gemini melebihi batas waktu. Periksa jaringan lalu coba lagi."
            err is QuotaExceededException ->
                "Kuota Gemini sedang penuh sementara. Tunggu sebentar lalu coba lagi."
            err.message?.contains("App Check", ignoreCase = true) == true || err.message?.contains("403") == true ->
                "Akses Firebase App Check ditolak (HTTP 403). Pastikan app terverifikasi dan koneksi aktif."
            else ->
                "Gagal menghubungi Gemini: ${err.message ?: err::class.java.simpleName}"
        }
        emit(AiStreamState.Error(kind, friendly, err::class.java.simpleName))
    }

    private suspend fun streamModel(
        model: com.google.firebase.ai.GenerativeModel,
        modelName: String,
        timeoutMs: Long,
        kind: String,
        title: String,
        prompt: String,
        stamp: String,
        onChunk: suspend (AiStreamState.Streaming) -> Unit
    ): String {
        val sb = StringBuilder()
        withTimeout(timeoutMs) {
            model.generateContentStream(prompt).collect { chunk ->
                val text = chunk.text
                if (!text.isNullOrEmpty()) {
                    sb.append(text)
                    onChunk(
                        AiStreamState.Streaming(
                            kind = kind,
                            title = title,
                            partialText = sb.toString(),
                            groundingStamp = stamp,
                            modelUsed = modelName
                        )
                    )
                }
            }
        }
        return sb.toString()
    }

    override suspend fun reviewPerformance(recap: SignalRecapSummary): AiInsightResult {
        var result: AiInsightResult? = null
        var errorMsg: String? = null
        reviewPerformanceStream(recap).collect { state ->
            when (state) {
                is AiStreamState.Success -> result = state.insight
                is AiStreamState.Error -> errorMsg = state.message
                else -> Unit
            }
        }
        return result ?: throw IllegalStateException(errorMsg ?: "Gagal memperoleh analisis jurnal dari Gemini.")
    }

    override suspend fun summarizeMacroRisk(snapshot: EngineSnapshot): AiInsightResult {
        var result: AiInsightResult? = null
        var errorMsg: String? = null
        summarizeMacroRiskStream(snapshot).collect { state ->
            when (state) {
                is AiStreamState.Success -> result = state.insight
                is AiStreamState.Error -> errorMsg = state.message
                else -> Unit
            }
        }
        return result ?: throw IllegalStateException(errorMsg ?: "Gagal memperoleh ringkasan makro dari Gemini.")
    }
}
