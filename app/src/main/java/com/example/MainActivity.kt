package com.example

import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.util.Log
import android.util.TypedValue
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Analytics
import androidx.compose.material.icons.outlined.AutoGraph
import androidx.compose.material.icons.outlined.Calculate
import androidx.compose.material.icons.outlined.CandlestickChart
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material.icons.rounded.Analytics
import androidx.compose.material.icons.rounded.AutoGraph
import androidx.compose.material.icons.rounded.Calculate
import androidx.compose.material.icons.rounded.CandlestickChart
import androidx.compose.material.icons.automirrored.rounded.MenuBook
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.NavigationRailItemDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.R
import com.example.firebase.findActivity
import com.example.ui.NavTab
import com.example.ui.ZuhriViewModel
import com.example.ui.screens.BlueprintSheet
import com.example.ui.screens.CalculatorScreen
import com.example.ui.screens.ControlScreen
import com.example.ui.screens.EngineScreen
import com.example.ui.screens.LiveScreen
import com.example.ui.screens.SignalsScreen
import com.example.ui.theme.BullionGold
import com.example.ui.theme.DeepSlate
import com.example.ui.theme.EmeraldBuy
import com.example.ui.theme.GoldContainer
import com.example.ui.theme.InkPrimary
import com.example.ui.theme.InkSecondary
import com.example.ui.theme.InkTertiary
import com.example.ui.theme.VoidObsidian
import com.example.ui.theme.ZuhriTheme

class MainActivity : ComponentActivity() {
    private val viewModel: ZuhriViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        try {
            // Must execute before ViewModel initialization, setContent, or any Firebase call.
            com.example.firebase.configureAppCheck(this, intent)
            enableEdgeToEdge(
                statusBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
                navigationBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT)
            )
            val vm = viewModel
            setContent {
                ZuhriTheme {
                    ZuhriTerminalRoot(viewModel = vm)
                }
            }
        } catch (t: Throwable) {
            Log.e("MainActivity", "Fatal startup error", t)
            com.example.core.AppHealthMonitor.recordCrash(t, "MainActivity.onCreate")
            showEmergencyErrorView(t)
        }
    }

    private fun showEmergencyErrorView(error: Throwable) {
        val report = buildString {
            appendLine("Zuhri XAU V3 gagal membuka layar utama.")
            appendLine("Perangkat: ${Build.MANUFACTURER} ${Build.MODEL} (Android ${Build.VERSION.RELEASE}, API ${Build.VERSION.SDK_INT})")
            appendLine("Error: ${error::class.java.name}: ${error.message.orEmpty()}")
            appendLine()
            appendLine(Log.getStackTraceString(error).take(3500))
        }
        val pad = TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_DIP, 20f, resources.displayMetrics
        ).toInt()
        val scroll = ScrollView(this).apply {
            setBackgroundColor(android.graphics.Color.parseColor("#07090D"))
        }
        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad * 2, pad, pad)
        }
        val title = TextView(this).apply {
            text = "Diagnostik Startup — Zuhri XAU V3"
            setTextColor(android.graphics.Color.parseColor("#E5B54D"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 18f)
        }
        val copyBtn = Button(this).apply {
            text = "Salin Detail Error"
            setOnClickListener {
                val cm = getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                cm?.setPrimaryClip(ClipData.newPlainText("zuhri_crash", report))
                Toast.makeText(this@MainActivity, "Detail error disalin.", Toast.LENGTH_SHORT).show()
            }
        }
        val body = TextView(this).apply {
            text = report
            setTextColor(android.graphics.Color.parseColor("#E6EAF2"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            setTextIsSelectable(true)
            setPadding(0, pad / 2, 0, 0)
        }
        container.addView(title)
        container.addView(copyBtn)
        container.addView(body)
        scroll.addView(container)
        setContentView(scroll)
    }
}

private data class TabItem(
    val tab: NavTab,
    val label: String,
    val selectedIcon: ImageVector,
    val unselectedIcon: ImageVector
)

private val NAV_ITEMS = listOf(
    TabItem(NavTab.LIVE, "Live", Icons.Rounded.CandlestickChart, Icons.Outlined.CandlestickChart),
    TabItem(NavTab.SIGNALS, "Sinyal", Icons.Rounded.AutoGraph, Icons.Outlined.AutoGraph),
    TabItem(NavTab.ENGINE, "Engine", Icons.Rounded.Analytics, Icons.Outlined.Analytics),
    TabItem(NavTab.CALC, "Kalkulator", Icons.Rounded.Calculate, Icons.Outlined.Calculate),
    TabItem(NavTab.CONTROL, "Kontrol", Icons.Rounded.Tune, Icons.Outlined.Tune)
)

@Composable
private fun ZuhriTerminalRoot(viewModel: ZuhriViewModel) {
    val context = LocalContext.current
    val snapshot by viewModel.snapshot.collectAsStateWithLifecycle()
    val config by viewModel.config.collectAsStateWithLifecycle()
    val signals by viewModel.signals.collectAsStateWithLifecycle()
    val auditLogs by viewModel.auditLogs.collectAsStateWithLifecycle()
    val selectedTab by viewModel.selectedTab.collectAsStateWithLifecycle()
    val selectedTimeframe by viewModel.selectedTimeframe.collectAsStateWithLifecycle()
    val showBlueprint by viewModel.showBlueprintSheet.collectAsStateWithLifecycle()
    val nowTickMs by viewModel.nowTickMs.collectAsStateWithLifecycle()
    val monteCarlo by viewModel.monteCarloResult.collectAsStateWithLifecycle()
    val isRunningMc by viewModel.isRunningMc.collectAsStateWithLifecycle()
    val backtestReport by viewModel.backtestReport.collectAsStateWithLifecycle()
    val isRunningBacktest by viewModel.isRunningBacktest.collectAsStateWithLifecycle()
    val resonance by viewModel.resonanceMismatch.collectAsStateWithLifecycle()
    val aiInsight by viewModel.aiInsight.collectAsStateWithLifecycle()
    val aiStreamState by viewModel.aiStreamState.collectAsStateWithLifecycle()
    val currentUser by viewModel.currentUser.collectAsStateWithLifecycle()
    val authLoading by viewModel.authLoading.collectAsStateWithLifecycle()
    val authError by viewModel.authError.collectAsStateWithLifecycle()
    val cloudSyncState by viewModel.cloudSyncState.collectAsStateWithLifecycle()
    val savedInsights by viewModel.savedInsights.collectAsStateWithLifecycle()
    val hypothesisHistory by viewModel.hypothesisHistory.collectAsStateWithLifecycle()
    val backtestPreset by viewModel.backtestPreset.collectAsStateWithLifecycle()
    val backtestUseAtrTrail by viewModel.backtestUseAtrTrail.collectAsStateWithLifecycle()

    // Request POST_NOTIFICATIONS cleanly on Android 13+ before starting 24/5 service
    val notifPermLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { _ ->
        viewModel.startServiceIfConfigured()
    }

    LaunchedEffect(Unit) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val granted = ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED
            if (granted) {
                viewModel.startServiceIfConfigured()
            } else {
                notifPermLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            }
        } else {
            viewModel.startServiceIfConfigured()
        }
        // Delay silent Google Credential Manager check so it never competes with permission dialogs on OEM ROMs (e.g. Vivo).
        kotlinx.coroutines.delay(1500L)
        context.findActivity()?.let { act ->
            runCatching { viewModel.attemptAutoSignIn(act) }
        }
    }

    BackHandler(enabled = selectedTab != NavTab.LIVE) {
        viewModel.selectTab(NavTab.LIVE)
    }

    BoxWithConstraints(
        modifier = Modifier
            .fillMaxSize()
            .background(VoidObsidian)
    ) {
        val isWide = maxWidth >= 700.dp

        if (isWide) {
            Row(modifier = Modifier.fillMaxSize()) {
                NavigationRail(
                    containerColor = DeepSlate,
                    modifier = Modifier
                        .fillMaxHeight()
                        .windowInsetsPadding(WindowInsets.statusBars)
                        .windowInsetsPadding(WindowInsets.navigationBars)
                ) {
                    Spacer(modifier = Modifier.size(12.dp))
                    NAV_ITEMS.forEach { item ->
                        val active = selectedTab == item.tab
                        NavigationRailItem(
                            selected = active,
                            onClick = { viewModel.selectTab(item.tab) },
                            icon = {
                                Icon(
                                    imageVector = if (active) item.selectedIcon else item.unselectedIcon,
                                    contentDescription = item.label
                                )
                            },
                            label = { Text(item.label, maxLines = 1) },
                            colors = NavigationRailItemDefaults.colors(
                                selectedIconColor = BullionGold,
                                selectedTextColor = BullionGold,
                                indicatorColor = GoldContainer,
                                unselectedIconColor = InkTertiary,
                                unselectedTextColor = InkTertiary
                            ),
                            modifier = Modifier.testTag("nav_${item.tab.name.lowercase()}")
                        )
                    }
                }
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxHeight()
                        .windowInsetsPadding(WindowInsets.statusBars)
                        .windowInsetsPadding(WindowInsets.navigationBars),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .widthIn(max = 840.dp)
                            .padding(horizontal = 16.dp)
                    ) {
                        TerminalTopBar(
                            isSyncing = snapshot.isSyncing,
                            serviceEnabled = config.serviceEnabled,
                            onRefresh = { viewModel.refreshNow() },
                            onOpenBlueprint = { viewModel.setBlueprintSheetVisible(true) }
                        )
                        TabContentArea(
                            selectedTab = selectedTab,
                            snapshot = snapshot,
                            config = config,
                            signals = signals,
                            auditLogs = auditLogs,
                            selectedTimeframe = selectedTimeframe,
                            nowTickMs = nowTickMs,
                            monteCarlo = monteCarlo,
                            isRunningMc = isRunningMc,
                            backtestReport = backtestReport,
                            backtestPreset = backtestPreset,
                            backtestUseAtrTrail = backtestUseAtrTrail,
                            isRunningBacktest = isRunningBacktest,
                            resonance = resonance,
                            aiInsight = aiInsight,
                            aiStreamState = aiStreamState,
                            currentUser = currentUser,
                            authLoading = authLoading,
                            authError = authError,
                            cloudSyncState = cloudSyncState,
                            savedInsightsCount = savedInsights.size,
                            hypothesisHistory = hypothesisHistory,
                            viewModel = viewModel
                        )
                    }
                }
            }
        } else {
            Scaffold(
                containerColor = VoidObsidian,
                contentWindowInsets = WindowInsets.statusBars,
                topBar = {
                    Box(modifier = Modifier.windowInsetsPadding(WindowInsets.statusBars)) {
                        TerminalTopBar(
                            isSyncing = snapshot.isSyncing,
                            serviceEnabled = config.serviceEnabled,
                            onRefresh = { viewModel.refreshNow() },
                            onOpenBlueprint = { viewModel.setBlueprintSheetVisible(true) },
                            modifier = Modifier.padding(horizontal = 14.dp)
                        )
                    }
                },
                bottomBar = {
                    NavigationBar(
                        containerColor = DeepSlate,
                        windowInsets = WindowInsets.navigationBars
                    ) {
                        NAV_ITEMS.forEach { item ->
                            val active = selectedTab == item.tab
                            NavigationBarItem(
                                selected = active,
                                onClick = { viewModel.selectTab(item.tab) },
                                icon = {
                                    Icon(
                                        imageVector = if (active) item.selectedIcon else item.unselectedIcon,
                                        contentDescription = item.label
                                    )
                                },
                                label = {
                                    Text(
                                        text = item.label,
                                        style = MaterialTheme.typography.labelSmall,
                                        maxLines = 1,
                                        fontWeight = if (active) FontWeight.Bold else FontWeight.Medium
                                    )
                                },
                                colors = NavigationBarItemDefaults.colors(
                                    selectedIconColor = BullionGold,
                                    selectedTextColor = BullionGold,
                                    indicatorColor = GoldContainer,
                                    unselectedIconColor = InkTertiary,
                                    unselectedTextColor = InkTertiary
                                ),
                                modifier = Modifier.testTag("nav_${item.tab.name.lowercase()}")
                            )
                        }
                    }
                }
            ) { innerPadding ->
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(innerPadding)
                        .padding(horizontal = 14.dp)
                ) {
                    TabContentArea(
                        selectedTab = selectedTab,
                        snapshot = snapshot,
                        config = config,
                        signals = signals,
                        auditLogs = auditLogs,
                        selectedTimeframe = selectedTimeframe,
                        nowTickMs = nowTickMs,
                        monteCarlo = monteCarlo,
                        isRunningMc = isRunningMc,
                        backtestReport = backtestReport,
                        backtestPreset = backtestPreset,
                        backtestUseAtrTrail = backtestUseAtrTrail,
                        isRunningBacktest = isRunningBacktest,
                        resonance = resonance,
                        aiInsight = aiInsight,
                        aiStreamState = aiStreamState,
                        currentUser = currentUser,
                        authLoading = authLoading,
                        authError = authError,
                        cloudSyncState = cloudSyncState,
                        savedInsightsCount = savedInsights.size,
                        hypothesisHistory = hypothesisHistory,
                        viewModel = viewModel
                    )
                }
            }
        }
    }

    if (showBlueprint) {
        BlueprintSheet(onDismiss = { viewModel.setBlueprintSheetVisible(false) })
    }
}

@Composable
private fun TerminalTopBar(
    isSyncing: Boolean,
    serviceEnabled: Boolean,
    onRefresh: () -> Unit,
    onOpenBlueprint: () -> Unit,
    modifier: Modifier = Modifier
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(vertical = 8.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(
                modifier = Modifier
                    .size(8.dp)
                    .clip(CircleShape)
                    .background(if (serviceEnabled) EmeraldBuy else BullionGold)
            )
            Spacer(modifier = Modifier.width(8.dp))
            Column {
                Text(
                    text = "Zuhri XAU V3",
                    style = MaterialTheme.typography.titleMedium,
                    color = InkPrimary,
                    fontWeight = FontWeight.Bold
                )
                Text(
                    text = if (serviceEnabled) "v4.2 · 24/5 · 10 MESIN LIVE" else "v4.2 · MODE UI · 10 MESIN LIVE",
                    style = MaterialTheme.typography.labelSmall,
                    color = InkSecondary
                )
            }
        }

        Row(verticalAlignment = Alignment.CenterVertically) {
            IconButton(
                onClick = onOpenBlueprint,
                modifier = Modifier.testTag("blueprint_button")
            ) {
                Icon(
                    imageVector = Icons.AutoMirrored.Rounded.MenuBook,
                    contentDescription = stringResource(R.string.cd_blueprint_info),
                    tint = BullionGold,
                    modifier = Modifier.size(22.dp)
                )
            }
            IconButton(
                onClick = onRefresh,
                enabled = !isSyncing,
                modifier = Modifier.testTag("refresh_feed_button")
            ) {
                if (isSyncing) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(18.dp),
                        color = BullionGold,
                        strokeWidth = 2.dp
                    )
                } else {
                    Icon(
                        imageVector = Icons.Rounded.Refresh,
                        contentDescription = stringResource(R.string.cd_refresh_feed),
                        tint = Color.White,
                        modifier = Modifier.size(22.dp)
                    )
                }
            }
        }
    }
}

@Composable
private fun TabContentArea(
    selectedTab: NavTab,
    snapshot: com.example.core.EngineSnapshot,
    config: com.example.core.EngineConfig,
    signals: List<com.example.core.TradingSignal>,
    auditLogs: List<com.example.core.AuditLogItem>,
    selectedTimeframe: com.example.core.ChartTimeframe,
    nowTickMs: Long,
    monteCarlo: com.example.core.MonteCarloResult?,
    isRunningMc: Boolean,
    backtestReport: com.example.core.BacktestReport?,
    backtestPreset: com.example.core.BacktestPreset,
    backtestUseAtrTrail: Boolean,
    isRunningBacktest: Boolean,
    resonance: com.example.core.ResonanceMismatchResult,
    aiInsight: com.example.data.ai.AiInsightResult?,
    aiStreamState: com.example.data.ai.AiStreamState,
    currentUser: com.example.firebase.AuthAccountInfo?,
    authLoading: Boolean,
    authError: String?,
    cloudSyncState: com.example.data.cloud.CloudSyncState,
    savedInsightsCount: Int,
    hypothesisHistory: List<com.example.core.BacktestHypothesisRecord>,
    viewModel: ZuhriViewModel
) {
    val activityContext = LocalContext.current
    when (selectedTab) {
        NavTab.LIVE -> LiveScreen(
            snapshot = snapshot,
            config = config,
            selectedTimeframe = selectedTimeframe,
            nowTickMs = nowTickMs,
            onSelectTimeframe = viewModel::selectTimeframe,
            onMarkSignalOutcome = viewModel::updateSignalOutcome,
            onOpenEngineTab = { viewModel.selectTab(NavTab.ENGINE) },
            onOpenControlTab = { viewModel.selectTab(NavTab.CONTROL) }
        )
        NavTab.SIGNALS -> SignalsScreen(
            snapshot = snapshot,
            signals = signals,
            nowTickMs = nowTickMs,
            aiInsight = aiInsight,
            onUpdateOutcome = viewModel::updateSignalOutcome,
            onRequestAiReview = viewModel::requestAiJournalReview,
            onRequestAiMacro = viewModel::requestAiMacroSummary,
            onDismissAiInsight = viewModel::dismissAiInsight,
            brokerPriceOffsetUsd = config.brokerPriceOffsetUsd,
            aiStreamState = aiStreamState,
            isSignedIn = currentUser != null,
            onAskCoach = { q ->
                val recap = com.example.core.SignalRecapCalculator.compute(
                    signals,
                    com.example.core.RecapPeriod.DAYS_30,
                    nowTickMs
                )
                viewModel.askAiCoach(q, recap)
            },
            onRequestOfflineReview = viewModel::requestOfflineJournalReview,
            onSaveInsightToCloud = viewModel::saveCurrentAiInsightToCloud
        )
        NavTab.ENGINE -> EngineScreen(snapshot = snapshot)
        NavTab.CALC -> CalculatorScreen(
            snapshot = snapshot,
            config = config,
            monteCarloResult = monteCarlo,
            isRunningMc = isRunningMc,
            backtestReport = backtestReport,
            selectedBacktestPreset = backtestPreset,
            useAtrTrailForBacktest = backtestUseAtrTrail,
            isRunningBacktest = isRunningBacktest,
            resonance = resonance,
            hypothesisHistory = hypothesisHistory,
            onComputeLot = viewModel::computeLotPreview,
            onRunMonteCarlo = viewModel::runMonteCarlo,
            onSelectBacktestPreset = viewModel::selectBacktestPreset,
            onToggleAtrTrailForBacktest = viewModel::setBacktestUseAtrTrail,
            onRunBacktest = viewModel::runHistoricalBacktest,
            onClearHypotheses = viewModel::clearHypothesisHistory
        )
        NavTab.CONTROL -> ControlScreen(
            snapshot = snapshot,
            config = config,
            signals = signals,
            auditLogs = auditLogs,
            nowTickMs = nowTickMs,
            onToggleService = viewModel::setServiceEnabled,
            onUpdateConfig = viewModel::updateConfig,
            onTriggerCooldown = viewModel::triggerManualCooldown,
            onUnlockCooldown = viewModel::unlockCooldown,
            onResetDrawdown = viewModel::resetDrawdown,
            onTestVoiceAlert = viewModel::testVoiceAlert,
            onResetAdaptiveAndShadow = viewModel::resetAdaptiveAndShadow,
            onExportBackupJson = viewModel::exportBackupJson,
            onImportBackupJson = viewModel::importBackupJson,
            onExportAllCsv = viewModel::getAllSignalsForCsv,
            warmupM15Count = viewModel.warmupM15CacheSize(),
            warmupH1Count = viewModel.warmupH1CacheSize(),
            onOpenBlueprint = { viewModel.setBlueprintSheetVisible(true) },
            currentUser = currentUser,
            authLoading = authLoading,
            authError = authError,
            cloudSyncState = cloudSyncState,
            savedInsightsCount = savedInsightsCount,
            enginePerfTelemetry = viewModel.enginePerfTelemetry(),
            onSignInGoogle = {
                activityContext.findActivity()?.let { viewModel.signInWithGoogle(it) }
            },
            onSignOut = viewModel::signOut,
            onPushCloud = viewModel::pushToCloud,
            onPullCloud = viewModel::pullFromCloud
        )
    }
}
