package com.example.ui

import android.app.Activity
import android.app.Application
import android.util.Log
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.ZuhriApp
import com.example.core.AuditLogItem
import com.example.core.BacktestEngine
import com.example.core.BacktestHypothesisRecord
import com.example.core.BacktestPreset
import com.example.core.BacktestReport
import com.example.core.BasisCalibrator
import com.example.core.ChartTimeframe
import com.example.core.EngineConfig
import com.example.core.EngineSnapshot
import com.example.core.HypothesisRegistryCodec
import com.example.core.LotCalculationResult
import com.example.core.MonteCarloResult
import com.example.core.ResonanceMismatchResult
import com.example.core.SignalDirection
import com.example.core.SignalRecapSummary
import com.example.core.SignalStatus
import com.example.core.TradingSignal
import com.example.core.ZfCoreEngine
import com.example.data.ai.AiInsightResult
import com.example.data.ai.AiStreamState
import com.example.data.ai.GeminiAiCompanionRepository
import com.example.data.ai.OfflineDisciplineEvaluator
import com.example.data.cloud.CloudAiInsightDoc
import com.example.data.cloud.CloudSyncRepository
import com.example.data.cloud.CloudSyncState
import com.example.firebase.AuthAccountInfo
import com.example.firebase.AuthManager
import com.example.firebase.toAccountInfo
import com.example.service.ZuhriSignalService
import com.google.firebase.Firebase
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.auth.auth
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

enum class NavTab(val label: String) {
    LIVE("Live"),
    SIGNALS("Sinyal"),
    ENGINE("Engine"),
    CALC("Kalkulator"),
    CONTROL("Kontrol")
}

private const val VM_TAG = "ZuhriViewModel"

class ZuhriViewModel(application: Application) : AndroidViewModel(application) {
    private val app = application as ZuhriApp
    private val repo = app.repository
    private val offlineAi = OfflineDisciplineEvaluator()
    private val geminiAi = GeminiAiCompanionRepository()
    private val authManager = AuthManager(app)
    private val cloudSyncRepo = CloudSyncRepository(app)

    val snapshot: StateFlow<EngineSnapshot> = repo.snapshot
    val config: StateFlow<EngineConfig> = repo.configFlow.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5000),
        initialValue = EngineConfig()
    )
    val signals: StateFlow<List<TradingSignal>> = repo.signalsFlow.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5000),
        initialValue = emptyList()
    )
    val auditLogs: StateFlow<List<AuditLogItem>> = repo.auditLogsFlow.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5000),
        initialValue = emptyList()
    )

    private val _selectedTab = MutableStateFlow(NavTab.LIVE)
    val selectedTab: StateFlow<NavTab> = _selectedTab.asStateFlow()

    private val _selectedTimeframe = MutableStateFlow(ChartTimeframe.M15)
    val selectedTimeframe: StateFlow<ChartTimeframe> = _selectedTimeframe.asStateFlow()

    private val _showBlueprintSheet = MutableStateFlow(false)
    val showBlueprintSheet: StateFlow<Boolean> = _showBlueprintSheet.asStateFlow()

    private val _nowTickMs = MutableStateFlow(System.currentTimeMillis())
    val nowTickMs: StateFlow<Long> = _nowTickMs.asStateFlow()

    private val _monteCarloResult = MutableStateFlow<MonteCarloResult?>(null)
    val monteCarloResult: StateFlow<MonteCarloResult?> = _monteCarloResult.asStateFlow()

    private val _isRunningMc = MutableStateFlow(false)
    val isRunningMc: StateFlow<Boolean> = _isRunningMc.asStateFlow()

    private val _backtestReport = MutableStateFlow<BacktestReport?>(null)
    val backtestReport: StateFlow<BacktestReport?> = _backtestReport.asStateFlow()

    private val _backtestPreset = MutableStateFlow(BacktestPreset.NO_NY_WHIPSAW)
    val backtestPreset: StateFlow<BacktestPreset> = _backtestPreset.asStateFlow()

    private val _backtestUseAtrTrail = MutableStateFlow(true)
    val backtestUseAtrTrail: StateFlow<Boolean> = _backtestUseAtrTrail.asStateFlow()

    private val _isRunningBacktest = MutableStateFlow(false)
    val isRunningBacktest: StateFlow<Boolean> = _isRunningBacktest.asStateFlow()

    private val _aiInsight = MutableStateFlow<AiInsightResult?>(null)
    val aiInsight: StateFlow<AiInsightResult?> = _aiInsight.asStateFlow()

    private val _aiStreamState = MutableStateFlow<AiStreamState>(AiStreamState.Idle)
    val aiStreamState: StateFlow<AiStreamState> = _aiStreamState.asStateFlow()

    private var aiJob: Job? = null

    private val _currentUser = MutableStateFlow<AuthAccountInfo?>(null)
    val currentUser: StateFlow<AuthAccountInfo?> = _currentUser.asStateFlow()

    private val _authLoading = MutableStateFlow(false)
    val authLoading: StateFlow<Boolean> = _authLoading.asStateFlow()

    private val _authError = MutableStateFlow<String?>(null)
    val authError: StateFlow<String?> = _authError.asStateFlow()

    private val _cloudSyncState = MutableStateFlow<CloudSyncState>(CloudSyncState.Idle)
    val cloudSyncState: StateFlow<CloudSyncState> = _cloudSyncState.asStateFlow()

    private val _savedInsights = MutableStateFlow<List<CloudAiInsightDoc>>(emptyList())
    val savedInsights: StateFlow<List<CloudAiInsightDoc>> = _savedInsights.asStateFlow()

    private var insightsJob: Job? = null

    private val authStateListener = FirebaseAuth.AuthStateListener { auth ->
        val user = auth.currentUser?.toAccountInfo()
        _currentUser.value = user
        bindSavedInsightsListener(user?.uid)
    }

    private val _hypothesisHistory = MutableStateFlow<List<BacktestHypothesisRecord>>(emptyList())
    val hypothesisHistory: StateFlow<List<BacktestHypothesisRecord>> = _hypothesisHistory.asStateFlow()

    val resonanceMismatch: StateFlow<ResonanceMismatchResult> = combine(signals, config) { sigs, cfg ->
        val closed = sigs.filter {
            it.status == SignalStatus.WIN || it.status == SignalStatus.LOSS ||
                it.status == SignalStatus.BREAKEVEN || it.status == SignalStatus.TIME_STOP
        }
        val wins = closed.count { it.status == SignalStatus.WIN }
        val liveWr = if (closed.isNotEmpty()) (wins.toDouble() / closed.size) * 100.0 else cfg.oosBenchmarkWrPct
        ZfCoreEngine.computeResonanceMismatch(cfg.oosBenchmarkWrPct, liveWr, closed.size)
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5000),
        initialValue = ZfCoreEngine.computeResonanceMismatch(52.0, 52.0, 0)
    )

    init {
        repo.startEngineLoop()
        runCatching {
            Firebase.auth.addAuthStateListener(authStateListener)
            val existing = Firebase.auth.currentUser?.toAccountInfo()
            _currentUser.value = existing
            bindSavedInsightsListener(existing?.uid)
        }.onFailure { e ->
            Log.w(VM_TAG, "Firebase Auth listener unavailable in current environment", e)
        }
        viewModelScope.launch {
            while (true) {
                _nowTickMs.value = System.currentTimeMillis()
                delay(1000L)
            }
        }
        viewModelScope.launch {
            _hypothesisHistory.value = repo.loadHypothesisRegistry()
        }
        viewModelScope.launch {
            val savedCfg = runCatching { repo.configFlow.first() }.getOrDefault(EngineConfig())
            runMonteCarlo(
                winRatePct = savedCfg.oosBenchmarkWrPct.coerceIn(20.0, 90.0),
                avgRewardR = 1.65,
                riskPct = savedCfg.baseRiskPct.coerceIn(0.1, 3.0),
                costDragR = 0.08,
                iterations = 1000
            )
        }
    }

    override fun onCleared() {
        super.onCleared()
        aiJob?.cancel()
        insightsJob?.cancel()
        runCatching { Firebase.auth.removeAuthStateListener(authStateListener) }
    }

    private fun bindSavedInsightsListener(uid: String?) {
        insightsJob?.cancel()
        insightsJob = null
        if (uid.isNullOrBlank()) {
            _savedInsights.value = emptyList()
            return
        }
        insightsJob = viewModelScope.launch {
            cloudSyncRepo.observeSavedInsights(uid)
                .catch { e ->
                    if (e is CancellationException) throw e
                    Log.w(VM_TAG, "Failed observing saved cloud insights", e)
                    _savedInsights.value = emptyList()
                }
                .collect { docs ->
                    _savedInsights.value = docs
                }
        }
    }

    fun attemptAutoSignIn(activity: Activity) {
        if (_currentUser.value != null || _authLoading.value) return
        viewModelScope.launch {
            authManager.attemptAutoSignIn(activity)
                .onSuccess { account ->
                    if (account != null) {
                        _currentUser.value = account
                        bindSavedInsightsListener(account.uid)
                    }
                }
        }
    }

    fun signInWithGoogle(activity: Activity) {
        if (_authLoading.value) return
        _authLoading.value = true
        _authError.value = null
        viewModelScope.launch {
            authManager.signInWithGoogle(activity)
                .onSuccess { account ->
                    _currentUser.value = account
                    bindSavedInsightsListener(account.uid)
                    cloudSyncRepo.upsertUserProfile(account.displayName)
                }
                .onFailure { err ->
                    _authError.value = err.message ?: "Gagal masuk dengan Google."
                }
            _authLoading.value = false
        }
    }

    fun signOut() {
        if (_authLoading.value) return
        _authLoading.value = true
        _authError.value = null
        viewModelScope.launch {
            insightsJob?.cancel()
            insightsJob = null
            _savedInsights.value = emptyList()
            authManager.signOut()
                .onSuccess {
                    _currentUser.value = null
                    _cloudSyncState.value = CloudSyncState.Idle
                }
                .onFailure { err ->
                    _authError.value = err.message ?: "Gagal keluar akun."
                }
            _authLoading.value = false
        }
    }

    fun pushToCloud() {
        val user = _currentUser.value
        if (user == null) {
            _cloudSyncState.value = CloudSyncState.Error("Silakan masuk dengan Google terlebih dahulu.")
            return
        }
        if (_cloudSyncState.value is CloudSyncState.Syncing) return
        _cloudSyncState.value = CloudSyncState.Syncing("Mengunggah sinyal & pengaturan ke Cloud...")
        viewModelScope.launch {
            val allSignals = withContext(Dispatchers.IO) {
                runCatching { repo.getAllSignalsOnce() }.getOrDefault(signals.value)
            }
            val cfg = config.value
            cloudSyncRepo.pushBackupToCloud(user.displayName, allSignals, cfg)
                .onSuccess { count ->
                    _cloudSyncState.value = CloudSyncState.Success(
                        message = "Tersimpan ke Cloud ($count sinyal + pengaturan).",
                        lastSyncMs = System.currentTimeMillis()
                    )
                }
                .onFailure { err ->
                    _cloudSyncState.value = CloudSyncState.Error(
                        err.message ?: "Gagal mengunggah ke Cloud Firestore."
                    )
                }
        }
    }

    fun pullFromCloud() {
        val user = _currentUser.value
        if (user == null) {
            _cloudSyncState.value = CloudSyncState.Error("Silakan masuk dengan Google terlebih dahulu.")
            return
        }
        if (_cloudSyncState.value is CloudSyncState.Syncing) return
        _cloudSyncState.value = CloudSyncState.Syncing("Memulihkan data dari Cloud...")
        viewModelScope.launch {
            cloudSyncRepo.pullBackupFromCloud()
                .onSuccess { pulled ->
                    val merged = repo.mergeCloudBackup(pulled.signals, pulled.settings)
                    val cfgNote = if (pulled.settings != null) " + pengaturan" else ""
                    _cloudSyncState.value = CloudSyncState.Success(
                        message = "Dipulihkan dari Cloud ($merged sinyal$cfgNote, ${pulled.insightsCount} arsip AI).",
                        lastSyncMs = System.currentTimeMillis()
                    )
                }
                .onFailure { err ->
                    _cloudSyncState.value = CloudSyncState.Error(
                        err.message ?: "Gagal mengambil data dari Cloud Firestore."
                    )
                }
        }
    }

    fun saveCurrentAiInsightToCloud() {
        val user = _currentUser.value
        if (user == null) {
            _cloudSyncState.value = CloudSyncState.Error("Masuk dengan Google di tab Kontrol untuk menyimpan analisis AI ke Cloud.")
            return
        }
        val state = _aiStreamState.value as? AiStreamState.Success ?: return
        viewModelScope.launch {
            cloudSyncRepo.saveAiInsight(
                kind = state.kind,
                title = state.insight.title,
                body = state.insight.body,
                groundingStamp = state.insight.groundingStamp,
                modelUsed = state.modelUsed
            ).onSuccess {
                _cloudSyncState.value = CloudSyncState.Success(
                    message = "Analisis AI tersimpan ke Memori Cloud.",
                    lastSyncMs = System.currentTimeMillis()
                )
            }.onFailure { err ->
                _cloudSyncState.value = CloudSyncState.Error(
                    err.message ?: "Gagal menyimpan analisis AI."
                )
            }
        }
    }

    fun deleteSavedInsight(insightId: String) {
        viewModelScope.launch {
            cloudSyncRepo.deleteAiInsight(insightId)
                .onFailure { err ->
                    _cloudSyncState.value = CloudSyncState.Error(err.message ?: "Gagal menghapus arsip AI.")
                }
        }
    }

    fun selectTab(tab: NavTab) {
        _selectedTab.value = tab
    }

    fun selectTimeframe(tf: ChartTimeframe) {
        _selectedTimeframe.value = tf
    }

    fun setBlueprintSheetVisible(visible: Boolean) {
        _showBlueprintSheet.value = visible
    }

    fun refreshNow() {
        viewModelScope.launch {
            repo.refreshAllNow()
        }
    }

    fun setServiceEnabled(enabled: Boolean) {
        viewModelScope.launch {
            repo.saveConfig { it.copy(serviceEnabled = enabled) }
            if (enabled) {
                ZuhriSignalService.start(app)
            } else {
                ZuhriSignalService.stop(app)
                repo.startEngineLoop()
            }
        }
    }

    fun startServiceIfConfigured() {
        viewModelScope.launch {
            val enabled = runCatching { repo.configFlow.first().serviceEnabled }.getOrDefault(false)
            if (enabled) {
                ZuhriSignalService.start(app)
            }
        }
    }

    fun triggerManualCooldown(minutes: Int) {
        viewModelScope.launch {
            repo.triggerCooldown(minutes, "Mode Dingin diaktifkan manual oleh operator.")
        }
    }

    fun unlockCooldown() {
        viewModelScope.launch {
            repo.unlockCooldownIfAllowed()
        }
    }

    fun resetDrawdown(period: String) {
        viewModelScope.launch {
            repo.resetDrawdownPeriod(period)
        }
    }

    fun updateSignalOutcome(signal: TradingSignal, status: SignalStatus, realizedR: Double?) {
        viewModelScope.launch {
            repo.updateSignalOutcome(signal, status, realizedR)
        }
    }

    fun updateConfig(transform: (EngineConfig) -> EngineConfig) {
        viewModelScope.launch {
            repo.saveConfig(transform)
        }
    }

    fun testVoiceAlert(direction: SignalDirection) {
        repo.testVoiceAlert(direction)
    }

    fun resetAdaptiveAndShadow() {
        viewModelScope.launch {
            repo.resetAdaptiveAndShadow()
        }
    }

    fun exportBackupJson(onReady: (String) -> Unit) {
        viewModelScope.launch {
            val json = withContext(Dispatchers.IO) {
                repo.exportBackupJson()
            }
            onReady(json)
        }
    }

    fun importBackupJson(rawJson: String, onDone: (Result<Int>) -> Unit) {
        viewModelScope.launch {
            val result = withContext(Dispatchers.IO) {
                repo.importBackupJson(rawJson)
            }
            onDone(result)
        }
    }

    fun getAllSignalsForCsv(onReady: (List<TradingSignal>) -> Unit) {
        viewModelScope.launch {
            val all = withContext(Dispatchers.IO) {
                runCatching { repo.getAllSignalsOnce() }.getOrDefault(signals.value)
            }
            onReady(all)
        }
    }

    fun requestAiJournalReview(recap: SignalRecapSummary) {
        aiJob?.cancel()
        aiJob = viewModelScope.launch {
            geminiAi.reviewPerformanceStream(recap).collect { state ->
                _aiStreamState.value = state
                if (state is AiStreamState.Success) {
                    _aiInsight.value = state.insight
                }
            }
        }
    }

    fun requestAiMacroSummary() {
        aiJob?.cancel()
        aiJob = viewModelScope.launch {
            geminiAi.summarizeMacroRiskStream(snapshot.value).collect { state ->
                _aiStreamState.value = state
                if (state is AiStreamState.Success) {
                    _aiInsight.value = state.insight
                }
            }
        }
    }

    fun askAiCoach(question: String, recap: SignalRecapSummary) {
        aiJob?.cancel()
        aiJob = viewModelScope.launch {
            geminiAi.askCoachStream(question, snapshot.value, recap).collect { state ->
                _aiStreamState.value = state
                if (state is AiStreamState.Success) {
                    _aiInsight.value = state.insight
                }
            }
        }
    }

    fun requestOfflineJournalReview(recap: SignalRecapSummary) {
        aiJob?.cancel()
        viewModelScope.launch {
            val res = offlineAi.reviewPerformance(recap)
            _aiInsight.value = res
            _aiStreamState.value = AiStreamState.Idle
        }
    }

    fun requestOfflineMacroSummary() {
        aiJob?.cancel()
        viewModelScope.launch {
            val res = offlineAi.summarizeMacroRisk(snapshot.value)
            _aiInsight.value = res
            _aiStreamState.value = AiStreamState.Idle
        }
    }

    fun dismissAiInsight() {
        aiJob?.cancel()
        _aiInsight.value = null
        _aiStreamState.value = AiStreamState.Idle
    }

    fun computeLotPreview(
        equityUsd: Double,
        riskPct: Double,
        entry: Double,
        stopLoss: Double,
        slippageUsd: Double,
        contractSize: Double,
        commissionRt: Double,
        lotStep: Double,
        minLot: Double,
        openCorrRiskPct: Double
    ): LotCalculationResult {
        return ZfCoreEngine.calculateSafeLotSize(
            equityUsd = equityUsd,
            riskPct = riskPct,
            entry = entry,
            stopLoss = stopLoss,
            slippageBufferUsd = slippageUsd,
            contractSizeOz = contractSize,
            commissionRtPerLot = commissionRt,
            lotStep = lotStep,
            minLot = minLot,
            openCorrelatedRiskPct = openCorrRiskPct
        )
    }

    fun runMonteCarlo(
        winRatePct: Double,
        avgRewardR: Double,
        riskPct: Double,
        costDragR: Double,
        iterations: Int = 1000
    ) {
        if (_isRunningMc.value) return
        _isRunningMc.value = true
        viewModelScope.launch {
            val result = withContext(Dispatchers.Default) {
                ZfCoreEngine.runMonteCarloSimulation(
                    winRatePct = winRatePct,
                    avgRewardR = avgRewardR,
                    riskPerTradePct = riskPct,
                    costDragR = costDragR,
                    iterations = iterations
                )
            }
            _monteCarloResult.value = result
            _isRunningMc.value = false
        }
    }

    fun selectBacktestPreset(preset: BacktestPreset) {
        _backtestPreset.value = preset
    }

    fun setBacktestUseAtrTrail(useTrail: Boolean) {
        _backtestUseAtrTrail.value = useTrail
    }

    fun runHistoricalBacktest() {
        if (_isRunningBacktest.value) return
        _isRunningBacktest.value = true
        val preset = _backtestPreset.value
        val useAtrTrail = _backtestUseAtrTrail.value
        viewModelScope.launch {
            val snap = snapshot.value
            val cfg = config.value
            val effectiveSpread = (snap.quote?.spreadPrice ?: 0.25) + cfg.brokerSpreadOffsetUsd.coerceAtLeast(0.0)
            val commPerOz = cfg.commissionRtPerLot / cfg.contractSizeOz.coerceAtLeast(1.0)
            var wasAnomaly = false
            val report = withContext(Dispatchers.Default) {
                val sourceM15 = if (app.repository.warmupM15Cache.size > snap.candlesM15.size) {
                    app.repository.warmupM15Cache
                } else snap.candlesM15
                val sourceH1 = if (app.repository.warmupH1Cache.size > snap.candlesH1.size) {
                    app.repository.warmupH1Cache
                } else snap.candlesH1
                val calResM15 = BasisCalibrator.alignToSpot(sourceM15, snap.quote)
                wasAnomaly = calResM15.wasSkippedAnomaly
                val calM15 = calResM15.candles
                val calH1 = when {
                    sourceM15.isEmpty() -> BasisCalibrator.alignToSpot(sourceH1, snap.quote).candles
                    calResM15.wasSkippedAnomaly -> sourceH1
                    else -> BasisCalibrator.applyOffset(sourceH1, calResM15.offsetUsd)
                }
                val effectiveDailySwap = if (cfg.isSwapFree) 0.0 else cfg.dailySwapUsdPerOz.coerceIn(0.0, 5.0)
                val rawReport = BacktestEngine.run(
                    candlesM15 = calM15,
                    candlesH1 = calH1,
                    spreadUsd = effectiveSpread,
                    slippageUsd = cfg.slippageBufferUsd,
                    commissionPerOzUsd = commPerOz,
                    basisOffsetUsd = calResM15.offsetUsd,
                    minSlPct = preset.minSlPct,
                    minConsensusEngines = preset.minConsensusEngines,
                    includePulseV = preset.includePulseV,
                    onlyPrimeSessions = preset.onlyPrimeSessions,
                    disableBeEngines = preset.disableBeEngines,
                    profileLabel = preset.shortLabel,
                    blockNyOpenWhipsaw = preset.blockNyOpenWhipsaw,
                    closeBeforeGap = true,
                    skipHighVoteExhaustion = preset.skipHighVoteExhaustion,
                    useOrthogonalV2 = preset == BacktestPreset.ORTHOGONAL_V2,
                    useAcademicV3 = preset == BacktestPreset.ACADEMIC_V3,
                    useAllEnginesRecap = preset == BacktestPreset.ALL_ENGINES_RECAP,
                    useTop5Proven = preset == BacktestPreset.TOP5_PROVEN,
                    useAtrTrailingStop = useAtrTrail,
                    dailySwapUsdPerOz = effectiveDailySwap
                )
                if (calResM15.wasSkippedAnomaly) {
                    rawReport.copy(
                        note = "PERINGATAN: Basis anomali dilewati (selisih raw ${String.format(Locale.US, "%+.0f", calResM15.rawOffsetUsd)} USD). ${rawReport.note}"
                    )
                } else {
                    rawReport
                }
            }
            _backtestReport.value = report
            val isRow = report.inSampleRow
            val oosRow = report.outOfSampleRow
            if (report.barsTested >= 65 && isRow != null && oosRow != null) {
                val nowMs = System.currentTimeMillis()
                val idFmt = SimpleDateFormat("yyMMdd-HHmmss-SSS", Locale.US).apply {
                    timeZone = TimeZone.getTimeZone("UTC")
                }
                val rec = BacktestHypothesisRecord(
                    id = "HYP-${idFmt.format(Date(nowMs))}",
                    timestampMs = nowMs,
                    barsTested = report.barsTested,
                    spreadUsd = effectiveSpread,
                    slippageUsd = cfg.slippageBufferUsd,
                    commissionPerOzUsd = commPerOz,
                    isNetR = isRow.totalNetR,
                    oosNetR = oosRow.totalNetR,
                    oosWinRatePct = oosRow.winRatePct,
                    oosProfitFactor = oosRow.profitFactor,
                    oosMaxDdR = oosRow.maxDrawdownR,
                    costDragPerTradeR = report.costDragPerTradeR,
                    sourceTag = snap.ohlcvSource.shortLabel,
                    basisAnomalySkipped = wasAnomaly
                )
                val updated = (listOf(rec) + _hypothesisHistory.value).take(HypothesisRegistryCodec.MAX_RECORDS)
                _hypothesisHistory.value = updated
                runCatching { repo.saveHypothesisRegistry(updated) }
            }
            _isRunningBacktest.value = false
        }
    }

    fun clearHypothesisHistory() {
        viewModelScope.launch {
            _hypothesisHistory.value = emptyList()
            runCatching { repo.saveHypothesisRegistry(emptyList()) }
        }
    }

    fun warmupM15CacheSize(): Int = maxOf(app.repository.warmupM15Cache.size, snapshot.value.candlesM15.size)

    fun warmupH1CacheSize(): Int = maxOf(app.repository.warmupH1Cache.size, snapshot.value.candlesH1.size)

    fun enginePerfTelemetry(): Triple<Long, Long, Long> = repo.performanceTelemetry()
}