package com.howmuch.app.ui

import android.content.Intent
import androidx.compose.ui.unit.dp
import com.howmuch.app.HowMuchApplication
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AccountBalanceWallet
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Undo
import androidx.compose.material.icons.filled.BarChart
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.ReceiptLong
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.core.app.NotificationManagerCompat
import androidx.fragment.app.FragmentActivity
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import com.howmuch.app.data.local.entity.TransactionEntity
import com.howmuch.app.service.HowMuchNotificationListenerService
import com.howmuch.app.service.ListenerDiagnostics
import com.howmuch.app.service.NotificationHubManager
import com.howmuch.app.ui.components.AddTransactionSheet
import com.howmuch.app.ui.screens.AccountsScreen
import com.howmuch.app.ui.screens.HomeScreen
import com.howmuch.app.ui.screens.LedgerFilter
import com.howmuch.app.domain.engine.LedgerQuery
import com.howmuch.app.domain.engine.LedgerPeriod
import com.howmuch.app.domain.engine.ledgerDate
import com.howmuch.app.ui.screens.LedgerScreen
import com.howmuch.app.ui.screens.StatsScreen
import com.howmuch.app.ui.screens.TransactionDetailSheet
import com.howmuch.app.ui.security.AppLockManager
import com.howmuch.app.ui.security.BackgroundPrivacyShield
import com.howmuch.app.ui.security.BiometricHelper
import com.howmuch.app.ui.security.LockScreenGate
import com.howmuch.app.ui.settings.SettingsFlowHost
import com.howmuch.app.ui.settings.SettingsSubPage
import com.howmuch.app.ui.theme.HowMuchTheme
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.launch
import javax.inject.Inject

private enum class MainTab(val label: String) {
    HOME("首页"),
    LEDGER("流水"),
    STATS("统计"),
    ACCOUNTS("账户")
}

@AndroidEntryPoint
class MainActivity : FragmentActivity() {

    @Inject lateinit var appLockManager: AppLockManager
    @Inject lateinit var listenerDiagnostics: ListenerDiagnostics

    private var deepLinkTxId = mutableStateOf<String?>(null)
    private var deepLinkSettingsPage = mutableStateOf<SettingsSubPage?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        handleIntent(intent)
        lifecycleScope.launch {
            appLockManager.evaluateInitialLaunch()
        }

        setContent {
            HowMuchTheme {
                val app = application as HowMuchApplication
                val startup by app.startup.collectAsStateWithLifecycle()
                if (startup != HowMuchApplication.Startup.READY) {
                    androidx.compose.material3.Surface(Modifier.fillMaxSize()) {
                        Box(Modifier.fillMaxSize().padding(24.dp), contentAlignment = androidx.compose.ui.Alignment.Center) {
                            if (startup == HowMuchApplication.Startup.RETRY) {
                                androidx.compose.foundation.layout.Column {
                                    Text("暂时无法打开账本。请保留应用和数据，检查可用空间并解锁设备后重试。请勿卸载或清除应用数据。")
                                    androidx.compose.material3.Button(onClick = app::retryOpening) { Text("重试打开账本") }
                                }
                            } else Text("正在打开账本，升级前会先保护已有流水。大账本可能需要一些时间。")
                        }
                    }
                    return@HowMuchTheme
                }
                val viewModel: MainViewModel = hiltViewModel()
                val state by viewModel.uiState.collectAsStateWithLifecycle()
                val isLocked by appLockManager.isLocked.collectAsStateWithLifecycle()
                val showBackgroundShield by appLockManager.showBackgroundShield.collectAsStateWithLifecycle()

                LaunchedEffect(state.settings.flagSecureEnabled) {
                    if (state.settings.flagSecureEnabled) {
                        window.setFlags(
                            WindowManager.LayoutParams.FLAG_SECURE,
                            WindowManager.LayoutParams.FLAG_SECURE
                        )
                    } else {
                        window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
                    }
                }

                LaunchedEffect(isLocked, state.settings.biometricLockEnabled) {
                    if (isLocked && state.settings.biometricLockEnabled && BiometricHelper.canAuthenticate(this@MainActivity)) {
                        BiometricHelper.prompt(
                            activity = this@MainActivity,
                            lockManager = appLockManager,
                            onSuccess = {}
                        )
                    }
                }

                Box(modifier = Modifier.fillMaxSize()) {
                    if (!isLocked) HowMuchMainShell(
                        state = state,
                        viewModel = viewModel,
                        appLockManager = appLockManager,
                        activity = this@MainActivity,
                        deepLinkTxId = deepLinkTxId.value,
                        onClearDeepLink = { deepLinkTxId.value = null },
                        deepLinkSettingsPage = deepLinkSettingsPage.value,
                        onClearDeepLinkSettings = { deepLinkSettingsPage.value = null }
                    )

                    if (isLocked) {
                        LockScreenGate(
                            onRequestUnlock = {
                                if (BiometricHelper.canAuthenticate(this@MainActivity)) {
                                    BiometricHelper.prompt(
                                        activity = this@MainActivity,
                                        lockManager = appLockManager,
                                        onSuccess = {}
                                    )
                                } else {
                                    android.widget.Toast.makeText(this@MainActivity, "系统验证不可用，请检查设备锁屏设置", android.widget.Toast.LENGTH_LONG).show()
                                }
                            }
                        )
                    } else if (showBackgroundShield && !state.settings.flagSecureEnabled) {
                        BackgroundPrivacyShield()
                    }
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleIntent(intent)
    }

    private fun handleIntent(intent: Intent?) {
        val txId = intent?.getStringExtra(NotificationHubManager.EXTRA_TX_ID)
        if (!txId.isNullOrBlank()) {
            deepLinkTxId.value = txId
        }
        val targetSettings = intent?.getStringExtra(NotificationHubManager.EXTRA_OPEN_SETTINGS_PAGE)
        if (targetPageMatchesPermissionHealth(targetSettings)) {
            deepLinkSettingsPage.value = SettingsSubPage.PERMISSIONS
        }
    }

    private fun targetPageMatchesPermissionHealth(value: String?): Boolean =
        value == "PERMISSION_HEALTH" || value == SettingsSubPage.PERMISSIONS.name

    override fun onPause() {
        super.onPause()
        lifecycleScope.launch { appLockManager.onPauseOrBackground() }
    }

    override fun onResume() {
        super.onResume()
        lifecycleScope.launch { appLockManager.onResumeForeground() }
        if (NotificationManagerCompat.getEnabledListenerPackages(this).contains(packageName) &&
            !listenerDiagnostics.state.value.notificationListenerConnected
        ) {
            HowMuchNotificationListenerService.requestRebindSafe(this)
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun HowMuchMainShell(
    state: MainUiState,
    viewModel: MainViewModel,
    appLockManager: AppLockManager,
    activity: FragmentActivity,
    deepLinkTxId: String?,
    onClearDeepLink: () -> Unit,
    deepLinkSettingsPage: SettingsSubPage?,
    onClearDeepLinkSettings: () -> Unit
) {
    val plans by viewModel.plans.collectAsStateWithLifecycle()
    var planOpen by remember { mutableStateOf(false) }
    if(planOpen) com.howmuch.app.ui.components.PlanDialog(viewModel,state,plans) { planOpen=false }
    viewModel.undoPreview?.let { preview ->
        androidx.compose.material3.AlertDialog(onDismissRequest={viewModel.finishUndo(false)},
            title={Text("撤销批量改时？")},
            text={Text("可恢复 ${preview.proposed.size} 笔，跳过 ${preview.conflicts} 笔冲突。将重新计算余额和统计。")},
            confirmButton={androidx.compose.material3.TextButton(onClick={viewModel.finishUndo(true)}){Text("确认恢复")}},
            dismissButton={androidx.compose.material3.TextButton(onClick={viewModel.finishUndo(false)}){Text("取消")}})
    }
    val latest by viewModel.lastOperation.collectAsStateWithLifecycle()
    var undoing by remember { mutableStateOf<String?>(null) }
    undoing?.let { token ->
        androidx.compose.material3.AlertDialog(
            onDismissRequest = { undoing = null },
            title = { Text("撤销最近一次账务操作？") },
            text = { Text("这会恢复该次操作影响的流水、账户、标签和对账差额。批量操作将整批撤销。仅保留最近一次，若有新记账，本次确认失效。") },
            confirmButton = { androidx.compose.material3.TextButton(onClick = { viewModel.undo(token); undoing = null }) { Text("确认撤销") } },
            dismissButton = { androidx.compose.material3.TextButton(onClick = { undoing = null }) { Text("取消") } }
        )
    }
    var ledgerQuery by remember { mutableStateOf<LedgerQuery?>(null) }
    var visibleIds by remember { mutableStateOf<List<String>>(emptyList()) }
    val ledgerHolder = androidx.compose.runtime.saveable.rememberSaveableStateHolder()
    var activeTab by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf(MainTab.HOME) }
    var showSettings by remember { mutableStateOf(false) }
    var initialSettingsSubPage by remember { mutableStateOf<SettingsSubPage?>(null) }
    val navigationScope = androidx.compose.runtime.rememberCoroutineScope()
    var chosenDay by remember { mutableStateOf<java.time.LocalDate?>(null) }
    var showAddSheet by remember { mutableStateOf(false) }
    var selectedTx by remember { mutableStateOf<TransactionEntity?>(null) }
    var ledgerInitialFilter by remember { mutableStateOf(LedgerFilter.ALL) }

    LaunchedEffect(deepLinkTxId, state.transactions) {
        if (!deepLinkTxId.isNullOrBlank()) {
            val found = viewModel.fetch(deepLinkTxId)
            if (found != null) {
                selectedTx = found
                onClearDeepLink()
            }
        }
    }

    LaunchedEffect(deepLinkSettingsPage) {
        if (deepLinkSettingsPage != null) {
            initialSettingsSubPage = deepLinkSettingsPage
            showSettings = true
            onClearDeepLinkSettings()
        }
    }

    if (showSettings) {
        SettingsFlowHost(
            state = state,
            viewModel = viewModel,
            appLockManager = appLockManager,
            activity = activity,
            initialSubPage = initialSettingsSubPage,
            onCloseSettings = {
                showSettings = false
                initialSettingsSubPage = null
            }
        )
        return
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("HowMuch") },
                actions = {
                    androidx.compose.material3.TextButton(
                        modifier = androidx.compose.ui.Modifier.testTag("nav_plans"),
                        onClick = { planOpen = true }
                    ) { Text(if(plans.isEmpty()) "计划" else "计划 ${plans.size}") }
                    if (latest != null) IconButton(
                        modifier = androidx.compose.ui.Modifier.testTag("nav_undo"),
                        onClick = { undoing = latest }
                    ) { Icon(Icons.Default.Undo, "撤销最近一次账务操作") }
                    IconButton(
                        modifier = androidx.compose.ui.Modifier.testTag("nav_settings"),
                        onClick = {
                            initialSettingsSubPage = null
                            showSettings = true
                        }
                    ) {
                        Icon(Icons.Default.Settings, contentDescription = "设置与运维")
                    }
                }
            )
        },
        floatingActionButton = {
            FloatingActionButton(
                modifier = androidx.compose.ui.Modifier.testTag("fab_add_tx"),
                onClick = { showAddSheet = true }
            ) {
                Icon(Icons.Default.Add, contentDescription = "手动记一笔")
            }
        },
        bottomBar = {
            NavigationBar {
                MainTab.entries.forEach { tab ->
                    val icon = when (tab) {
                        MainTab.HOME -> Icons.Default.Home
                        MainTab.LEDGER -> Icons.Default.ReceiptLong
                        MainTab.STATS -> Icons.Default.BarChart
                        MainTab.ACCOUNTS -> Icons.Default.AccountBalanceWallet
                    }
                    NavigationBarItem(
                        modifier = androidx.compose.ui.Modifier.testTag("nav_tab_${tab.name.lowercase()}"),
                        selected = activeTab == tab,
                        onClick = {
                            if (tab == MainTab.LEDGER) ledgerInitialFilter = LedgerFilter.ALL
                            activeTab = tab
                        },
                        icon = { Icon(icon, contentDescription = tab.label) },
                        label = { Text(tab.label) }
                    )
                }
            }
        }
    ) { padding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
        ) {
            when (activeTab) {
                MainTab.HOME -> HomeScreen(
                    state = state,
                    onOpenPendingFilter = {
                        ledgerHolder.removeState("ledger")
                        ledgerQuery = if (state.pendingReviewCount==0) LedgerQuery(LedgerPeriod.ALL).toggle("待分类","待分类") else null
                        ledgerInitialFilter = LedgerFilter.PENDING
                        activeTab = MainTab.LEDGER
                    },
                    onOpenTransaction = { selectedTx = it },
                    onSetNotificationMode = { viewModel.setNotificationMode(it) },
                    onSaveDashboardCards = { viewModel.setDashboardCards(it) },
                    onClearAutoTag = { viewModel.setActiveAutoTag(null) },
                    onOpenStats = { activeTab = MainTab.STATS },
                    onOpenAccounts = { activeTab = MainTab.ACCOUNTS },
                    onMergeDuplicateGroup = { viewModel.mergeDuplicateGroup(it) },
                    onMergeAllHighConfidenceDuplicates = { viewModel.mergeAllHighConfidenceDuplicates() },
                    onDismissDuplicateGroup = { viewModel.dismissDuplicateGroup(it) }
                )

                MainTab.LEDGER -> ledgerHolder.SaveableStateProvider("ledger") {
                    LedgerScreen(
                    vm = viewModel, onDay={ chosenDay=it },
                    state = state,
                    initialQuery = ledgerQuery,
                    onVisibleIds = { visibleIds = it },
                    initialFilter = ledgerInitialFilter,
                    onOpenTransaction = { selectedTx = it },
                    onBatchCategorize = { ids, catId -> viewModel.batchCategorize(ids, catId) },
                    onManualMerge = { p, s -> viewModel.mergeTransactionsManually(p, s) },
                    onMergeDuplicateGroup = { viewModel.mergeDuplicateGroup(it) },
                    onMergeAllHighConfidenceDuplicates = { viewModel.mergeAllHighConfidenceDuplicates() },
                    onDismissDuplicateGroup = { viewModel.dismissDuplicateGroup(it) }
                )
                }

                MainTab.STATS -> StatsScreen(
                    state = state,
                    onViewCategory = { category, type,cash ->
                        state.cycleStats?.cycle?.let { cycle ->
                            ledgerHolder.removeState("ledger")
                            ledgerQuery = LedgerQuery(LedgerPeriod.CUSTOM,
                                cycle.startMs.ledgerDate().toString(),cycle.endMs.ledgerDate().toString(),cashDates=cash)
                                .toggle("分类",category).toggle("类型",type.name).toggle("状态","BOOKED")
                            activeTab = MainTab.LEDGER
                        }
                    },
                    onChangeCycleOffset = { viewModel.setCycleOffset(it) },
                    onSetCycleStartDay = { viewModel.setBudgetCycleStartDay(it) },
                    onUpsertBudget = { viewModel.upsertBudget(it) },
                    onDeleteBudget = { viewModel.deleteBudget(it) }
                )

                MainTab.ACCOUNTS -> AccountsScreen(
                    state = state,
                    onUpsertAccount = { viewModel.upsertAccount(it) },
                    onViewLedger = { id ->
                        ledgerHolder.removeState("ledger")
                        ledgerQuery = LedgerQuery(LedgerPeriod.ALL).toggle("账户",id)
                        activeTab = MainTab.LEDGER
                    },
                    onRepayCreditCard = { fromId, cardId, amt, note ->
                        viewModel.repayCreditCard(fromId, cardId, amt, note)
                    },
                    onResolveCalibrationLog = { viewModel.resolveCalibrationLog(it) },
                    onCalibrateInvestmentEquity = { accountId, newEquityCents, note ->
                        viewModel.calibrateInvestmentEquity(accountId, newEquityCents, note)
                    }
                )
            }
        }
    }

    if (showAddSheet) {
        AddTransactionSheet(
            initialDay=chosenDay.takeIf { activeTab==MainTab.LEDGER },
            accounts = state.accounts,
            categories = state.categories,
            tags = state.tags,
            activeAutoTagId = state.settings.activeAutoTagId,
            onDismiss = { showAddSheet = false },
            onSave = { type, title, origCents, cur, rate, accId, targetId, catId, tagIds, note,time ->
                viewModel.addManualTransaction(
                    type = type,
                    title = title,
                    originalAmountCents = origCents,
                    originalCurrency = cur,
                    exchangeRate = rate,
                    accountId = accId,
                    targetAccountId = targetId,
                    categoryId = catId,
                    tagIds = tagIds,
                    userNote = note,occurredAt=time.ms,dayOnly=time.dayOnly
                )
                showAddSheet = false
            }
        )
    }

    selectedTx?.let { tx ->
        androidx.compose.runtime.key(tx.id, tx.syncVersion) {
        TransactionDetailSheet(
            vm=viewModel,
            tx = tx,
            visibleIds = if (activeTab == MainTab.LEDGER) visibleIds else emptyList(),
            onNavigate = { id -> navigationScope.launch { selectedTx=viewModel.fetch(id) } },
            onReloadLatest = { latest -> selectedTx = latest },
            state = state,
            loadRawEvents = { viewModel.getRawEventsForTransaction(it) },
            onDismiss = { selectedTx = null },
            onSave = { newType, newTitle, newCatId, newAccId, newTargetId, newNote, newTagIds, learn, newAmountCents,time ->
                viewModel.updateTransactionDetails(
                    txId = tx.id,
                    expectedVersion = tx.syncVersion,
                    newType = newType,
                    newTitle = newTitle,
                    newCategoryId = newCatId,
                    newAccountId = newAccId,
                    newTargetAccountId = newTargetId,
                    newUserNote = newNote,
                    newTagIds = newTagIds,
                    learnMerchant = learn,
                    newAmountCents = newAmountCents,time=time
                )
            },
            onConfirmPending = { viewModel.confirmPendingTransaction(tx.id) },
            onRefund = { original -> viewModel.assignRefund(tx,original) },
            onSame = { primary -> viewModel.mergeTransactionsManually(primary, tx.id) },
            onSplit = { viewModel.splitMergedTransaction(tx.id) },
            onDelete = { viewModel.deleteTransaction(tx.id) }
        )
        }
    }
}
