package com.howmuch.app.ui

import android.content.Intent
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AccountBalanceWallet
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.BarChart
import androidx.compose.material.icons.rounded.Category
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.Home
import androidx.compose.material.icons.rounded.MergeType
import androidx.compose.material.icons.rounded.Notifications
import androidx.compose.material.icons.rounded.ReceiptLong
import androidx.compose.material.icons.rounded.Schedule
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.Undo
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.app.NotificationManagerCompat
import androidx.fragment.app.FragmentActivity
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import com.howmuch.app.HowMuchApplication
import com.howmuch.app.data.local.entity.TransactionEntity
import com.howmuch.app.domain.engine.DuplicateSuspectGroup
import com.howmuch.app.domain.engine.LedgerPeriod
import com.howmuch.app.domain.engine.LedgerQuery
import com.howmuch.app.domain.engine.ledgerDate
import com.howmuch.app.domain.model.TransactionType
import com.howmuch.app.service.HowMuchNotificationListenerService
import com.howmuch.app.service.ListenerDiagnostics
import com.howmuch.app.service.NotificationHubManager
import com.howmuch.app.ui.components.AddTransactionSheet
import com.howmuch.app.ui.screens.AccountsScreen
import com.howmuch.app.ui.screens.HomeScreen
import com.howmuch.app.ui.screens.LedgerActionDockState
import com.howmuch.app.ui.screens.LedgerFilter
import com.howmuch.app.ui.screens.LedgerScreen
import com.howmuch.app.ui.screens.PendingCenterSheet
import com.howmuch.app.ui.screens.PendingCenterTab
import com.howmuch.app.ui.screens.SingleDuplicateReconcileSheet
import com.howmuch.app.ui.screens.StatsScreen
import com.howmuch.app.ui.screens.TransactionDetailSheet
import com.howmuch.app.ui.screens.UndoCenterSheet
import com.howmuch.app.ui.security.AppLockManager
import com.howmuch.app.ui.security.BackgroundPrivacyShield
import com.howmuch.app.ui.security.BiometricHelper
import com.howmuch.app.ui.security.LockScreenGate
import com.howmuch.app.ui.settings.SettingsFlowHost
import com.howmuch.app.ui.settings.SettingsSubPage
import com.howmuch.app.ui.theme.HowMuchTheme
import com.howmuch.app.ui.theme.colorForTransactionType
import com.howmuch.app.ui.theme.warningColor
import com.howmuch.app.ui.theme.warningContainerColor
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.launch
import java.time.LocalDate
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

    private val shortcut = mutableStateOf<String?>(null)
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
                    Surface(Modifier.fillMaxSize()) {
                        Box(
                            Modifier.fillMaxSize().padding(24.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            if (startup == HowMuchApplication.Startup.RETRY) {
                                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                                    Text("暂时无法打开账本。请保留应用和数据，检查可用空间并解锁设备后重试。请勿卸载或清除应用数据。")
                                    Button(onClick = app::retryOpening) { Text("重试打开账本") }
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
                        shortcut=shortcut,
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
                                    android.widget.Toast.makeText(
                                        this@MainActivity,
                                        "系统验证不可用，请检查设备锁屏设置",
                                        android.widget.Toast.LENGTH_LONG
                                    ).show()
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
        if(intent?.action in setOf("howmuch.add","howmuch.review","howmuch.plans")) {
            shortcut.value=intent?.action
            intent?.action=null
        }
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
    shortcut:androidx.compose.runtime.MutableState<String?>,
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
    val latest by viewModel.lastOperation.collectAsStateWithLifecycle()
    val navigationScope = rememberCoroutineScope()

    var undoing by remember { mutableStateOf<String?>(null) }
    var showUndoCenter by remember { mutableStateOf(false) }
    var pendingCenterTab by remember { mutableStateOf<PendingCenterTab?>(null) }
    var activeDuplicateGroup by remember { mutableStateOf<DuplicateSuspectGroup?>(null) }
    var ledgerActionDock by remember { mutableStateOf<LedgerActionDockState?>(null) }

    var ledgerQuery by remember { mutableStateOf<LedgerQuery?>(null) }
    var visibleIds by remember { mutableStateOf<List<String>>(emptyList()) }
    val ledgerHolder = rememberSaveableStateHolder()
    var activeTab by rememberSaveable { mutableStateOf(MainTab.HOME) }
    var showSettings by remember { mutableStateOf(false) }
    var initialSettingsSubPage by remember { mutableStateOf<SettingsSubPage?>(null) }
    var chosenDay by remember { mutableStateOf<LocalDate?>(null) }
    var showAddSheet by remember { mutableStateOf(false) }
    var addSheetInitialDay by remember { mutableStateOf<LocalDate?>(null) }
    var selectedTx by remember { mutableStateOf<TransactionEntity?>(null) }
    var ledgerInitialFilter by remember { mutableStateOf(LedgerFilter.ALL) }

    viewModel.undoPreview?.let { preview ->
        AlertDialog(
            onDismissRequest = { viewModel.finishUndo(false) },
            title = { Text("撤销批量改时？") },
            text = { Text("可恢复 ${preview.proposed.size} 笔，跳过 ${preview.conflicts} 笔冲突。将重新计算余额和统计。") },
            confirmButton = { TextButton(onClick = { viewModel.finishUndo(true) }) { Text("确认恢复") } },
            dismissButton = { TextButton(onClick = { viewModel.finishUndo(false) }) { Text("取消") } }
        )
    }
    undoing?.let { token ->
        AlertDialog(
            onDismissRequest = { undoing = null },
            title = { Text("撤销最近一次账务操作？") },
            text = { Text("这会恢复该次操作影响的流水、账户、标签和对账差额。批量操作将整批撤销。仅保留最近一次，若有新记账，本次确认失效。") },
            confirmButton = { TextButton(onClick = { viewModel.undo(token); undoing = null }) { Text("确认撤销") } },
            dismissButton = { TextButton(onClick = { undoing = null }) { Text("取消") } }
        )
    }

    LaunchedEffect(deepLinkTxId, state.transactions) {
        if (!deepLinkTxId.isNullOrBlank()) {
            val found = viewModel.fetch(deepLinkTxId)
            if (found != null) {
                selectedTx = found
                onClearDeepLink()
            }
        }
    }

    LaunchedEffect(shortcut.value) {
        when(shortcut.value) {
            "howmuch.add" -> { showSettings=false; showAddSheet=true }
            "howmuch.review" -> { showSettings=false; pendingCenterTab=PendingCenterTab.REVIEW }
            "howmuch.plans" -> { showSettings=false; pendingCenterTab=PendingCenterTab.PLANS }
        }
        shortcut.value=null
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
            onOpenUndoCenter = {
                showSettings = false
                initialSettingsSubPage = null
                showUndoCenter = true
            },
            onCloseSettings = {
                showSettings = false
                initialSettingsSubPage = null
            }
        )
        return
    }

    val listenerConnected = state.diagnostics.notificationListenerConnected
    val hasUnresolvedCalibration = state.calibrationLogs.any { !it.resolved }
    val hasAttentionDot = state.duplicateSuspects.isNotEmpty() ||
        state.pendingReviewCount > 0 ||
        state.pendingUncategorizedCount > 0 ||
        plans.isNotEmpty() ||
        hasUnresolvedCalibration

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Text(
                            text = "HowMuch",
                            style = MaterialTheme.typography.titleLarge,
                            maxLines = 1,
                            softWrap = false,
                            overflow = TextOverflow.Ellipsis
                        )
                        // Verifiable listener connection status only (notification modes live inside Settings).
                        Surface(
                            shape = RoundedCornerShape(999.dp),
                            color = if (listenerConnected) {
                                colorForTransactionType(TransactionType.INCOME).copy(alpha = 0.14f)
                            } else {
                                warningContainerColor()
                            },
                            modifier = Modifier.clickable {
                                initialSettingsSubPage = SettingsSubPage.PERMISSIONS
                                showSettings = true
                            }
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(5.dp)
                            ) {
                                Box(
                                    modifier = Modifier
                                        .size(6.dp)
                                        .clip(CircleShape)
                                        .background(
                                            if (listenerConnected) colorForTransactionType(TransactionType.INCOME)
                                            else warningColor()
                                        )
                                )
                                Text(
                                    text = if (listenerConnected) "监听中" else "未连接",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = if (listenerConnected) colorForTransactionType(TransactionType.INCOME)
                                    else warningColor(),
                                    maxLines = 1,
                                    softWrap = false,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                    }
                },
                actions = {
                    IconButton(
                        modifier = Modifier.size(40.dp),
                        onClick = { viewModel.toggleHideAmounts() }
                    ) {
                        Icon(
                            imageVector = if (state.hideAmounts) Icons.Rounded.VisibilityOff else Icons.Rounded.Visibility,
                            contentDescription = if (state.hideAmounts) "显示金额" else "隐藏金额"
                        )
                    }
                    IconButton(
                        modifier = Modifier.size(40.dp).testTag("nav_plans"),
                        onClick = {
                            if (state.duplicateSuspects.size == 1 &&
                                state.pendingReviewCount == 0 &&
                                state.pendingUncategorizedCount == 0 &&
                                plans.isEmpty() &&
                                !hasUnresolvedCalibration
                            ) {
                                activeDuplicateGroup = state.duplicateSuspects.first()
                            } else {
                                pendingCenterTab = when {
                                    state.duplicateSuspects.isNotEmpty() -> PendingCenterTab.DUPLICATES
                                    state.pendingReviewCount > 0 -> PendingCenterTab.REVIEW
                                    state.pendingUncategorizedCount > 0 -> PendingCenterTab.UNCATEGORIZED
                                    else -> PendingCenterTab.PLANS
                                }
                            }
                        }
                    ) {
                        BadgedBox(
                            badge = {
                                if (hasAttentionDot) {
                                    Badge(containerColor = MaterialTheme.colorScheme.error)
                                }
                            }
                        ) {
                            Icon(Icons.Rounded.Notifications, contentDescription = "待处理中心")
                        }
                    }
                    IconButton(
                        modifier = Modifier.size(40.dp).testTag("nav_undo"),
                        onClick = { showUndoCenter = true }
                    ) {
                        Icon(Icons.Rounded.Undo, contentDescription = "最近操作与撤回")
                    }
                    IconButton(
                        modifier = Modifier.size(40.dp).testTag("nav_settings"),
                        onClick = {
                            initialSettingsSubPage = null
                            showSettings = true
                        }
                    ) {
                        Icon(Icons.Rounded.Settings, contentDescription = "设置与运维")
                    }
                }
            )
        },
        bottomBar = {
            val dock = if (activeTab == MainTab.LEDGER) ledgerActionDock else null
            if (dock != null) {
                ContextualLedgerActionDock(dock)
            } else {
                CenteredPlusBottomBar(
                    activeTab = activeTab,
                    onSelectTab = { tab ->
                        if (tab == MainTab.LEDGER) ledgerInitialFilter = LedgerFilter.ALL
                        if (tab != MainTab.LEDGER) ledgerActionDock = null
                        activeTab = tab
                    },
                    onAddClick = {
                        addSheetInitialDay = chosenDay.takeIf { activeTab == MainTab.LEDGER }
                        showAddSheet = true
                    }
                )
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
                    onOpenPendingCenter = { tab -> pendingCenterTab = tab },
                    onOpenTransaction = { selectedTx = it },
                    onOpenDuplicateGroup = { activeDuplicateGroup = it },
                    onSetNotificationMode = { viewModel.setNotificationMode(it) },
                    onSaveDashboardCards = { viewModel.setDashboardCards(it) },
                    onClearAutoTag = { viewModel.setActiveAutoTag(null) },
                    onOpenLedger = {
                        ledgerInitialFilter = LedgerFilter.ALL
                        activeTab = MainTab.LEDGER
                    },
                    onOpenStats = { activeTab = MainTab.STATS },
                    onOpenAccounts = { activeTab = MainTab.ACCOUNTS }
                )

                MainTab.LEDGER -> ledgerHolder.SaveableStateProvider("ledger") {
                    LedgerScreen(
                        vm = viewModel,
                        state = state,
                        onDay = { chosenDay = it },
                        initialQuery = ledgerQuery,
                        onVisibleIds = { visibleIds = it },
                        initialFilter = ledgerInitialFilter,
                        onOpenTransaction = { selectedTx = it },
                        onOpenDuplicateGroup = { activeDuplicateGroup = it },
                        onQuickAddDay = { day ->
                            addSheetInitialDay = day
                            showAddSheet = true
                        },
                        onActionDockChange = { ledgerActionDock = it },
                        onBatchCategorize = { ids, catId ->
                            if (ledgerActionDock != null) viewModel.batchCategorizeSelected(ids, catId)
                            else viewModel.batchCategorize(ids, catId)
                        }
                    )
                }

                MainTab.STATS -> StatsScreen(
                    vm=viewModel,
                    state = state,
                    onViewCategory = { category, type, cash ->
                        state.cycleStats?.cycle?.let { cycle ->
                            ledgerHolder.removeState("ledger")
                            ledgerQuery = LedgerQuery(
                                LedgerPeriod.CUSTOM,
                                cycle.startMs.ledgerDate().toString(),
                                cycle.endMs.ledgerDate().toString(),
                                cashDates = cash
                            ).toggle("分类", category).toggle("类型", type.name).toggle("状态", "BOOKED")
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
                        ledgerQuery = LedgerQuery(LedgerPeriod.ALL).toggle("账户", id)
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
            initialDay = addSheetInitialDay,
            accounts = state.accounts,
            categories = state.categories,
            tags = state.tags,
            activeAutoTagId = state.settings.activeAutoTagId,
            onDismiss = {
                showAddSheet = false
                addSheetInitialDay = null
            },
            onSave = { type, title, origCents, cur, rate, accId, targetId, catId, tagIds, note, time ->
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
                    userNote = note,
                    occurredAt = time.ms,
                    dayOnly = time.dayOnly
                )
                showAddSheet = false
                addSheetInitialDay = null
            }
        )
    }

    if (showUndoCenter) {
        UndoCenterSheet(
            lastOperationToken = latest,
            onUndoLastOperation = { token -> undoing = token },
            onPreviewUndoBatchTime = { viewModel.previewUndoTimes() },
            onUndoHistoryRepair = {
                viewModel.feedback {
                    runCatching {
                        viewModel.undoRepair()
                        "已撤回最近一次历史账单修复"
                    }.getOrElse { it.message ?: "没有可撤回的历史修复" }
                }
            },
            onOpenBackupRestore = {
                initialSettingsSubPage = SettingsSubPage.BACKUP_EXTENSIONS
                showSettings = true
            },
            onDismiss = { showUndoCenter = false }
        )
    }

    pendingCenterTab?.let { startTab ->
        PendingCenterSheet(
            vm = viewModel,
            state = state,
            plans = plans,
            initialTab = startTab,
            onDismiss = { pendingCenterTab = null },
            onOpenTransaction = { selectedTx = it },
            onOpenDuplicateGroup = { group ->
                pendingCenterTab = null
                activeDuplicateGroup = group
            },
            onResolveCalibrationLog = { viewModel.resolveCalibrationLog(it) },
            onBatchCategorize = { ids, catId -> viewModel.batchCategorizeSelected(ids, catId) }
        )
    }

    activeDuplicateGroup?.let { group ->
        SingleDuplicateReconcileSheet(
            vm = viewModel,
            state = state,
            group = group,
            lastOperationToken = latest,
            onDismiss = { activeDuplicateGroup = null },
            onViewLedger = {
                ledgerInitialFilter = LedgerFilter.ALL
                activeTab = MainTab.LEDGER
            },
            onUndoLastOp = { token -> undoing = token },
            onDismissPair = { pairKey -> viewModel.dismissDuplicateGroup(pairKey) }
        )
    }

    selectedTx?.let { tx ->
        androidx.compose.runtime.key(tx.id, tx.syncVersion) {
            TransactionDetailSheet(
                vm = viewModel,
                tx = tx,
                visibleIds = if (activeTab == MainTab.LEDGER) visibleIds else emptyList(),
                onNavigate = { id -> navigationScope.launch { selectedTx = viewModel.fetch(id) } },
                onReloadLatest = { latestTx -> selectedTx = latestTx },
                state = state,
                loadRawEvents = { viewModel.getRawEventsForTransaction(it) },
                onDismiss = { selectedTx = null },
                onSave = { newType, newTitle, newCatId, newAccId, newTargetId, newNote, newTagIds, learn, newAmountCents, time ->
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
                        newAmountCents = newAmountCents,
                        time = time
                    )
                },
                onConfirmPending = { viewModel.confirmPendingTransactionChecked(tx.id, tx.syncVersion) },
                onRefund = { original -> viewModel.assignRefund(tx, original) },
                onSame = { primary -> viewModel.mergeTransactionsManually(primary, tx.id) },
                onSplit = { viewModel.splitMergedTransactionChecked(tx.id, tx.syncVersion) },
                onDelete = { viewModel.deleteTransactionChecked(tx.id, tx.syncVersion) }
            )
        }
    }
}

@Composable
private fun CenteredPlusBottomBar(
    activeTab: MainTab,
    onSelectTab: (MainTab) -> Unit,
    onAddClick: () -> Unit
) {
    Surface(
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        tonalElevation = 1.dp,
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(modifier = Modifier.navigationBarsPadding()) {
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f))
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(68.dp)
                    .padding(horizontal = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceAround
            ) {
                BottomNavSlot(MainTab.HOME, activeTab == MainTab.HOME, Icons.Rounded.Home, Modifier.weight(1f)) { onSelectTab(MainTab.HOME) }
                BottomNavSlot(MainTab.LEDGER, activeTab == MainTab.LEDGER, Icons.Rounded.ReceiptLong, Modifier.weight(1f)) { onSelectTab(MainTab.LEDGER) }

                // Embedded centered "+" button (replaces bottom-right floating FAB so list amounts are never obscured).
                Box(
                    modifier = Modifier
                        .padding(horizontal = 6.dp)
                        .size(width = 52.dp, height = 46.dp)
                        .clip(RoundedCornerShape(16.dp))
                        .background(MaterialTheme.colorScheme.primary)
                        .testTag("fab_add_tx")
                        .clickable(onClick = onAddClick),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Add,
                        contentDescription = "手动记一笔",
                        tint = MaterialTheme.colorScheme.onPrimary,
                        modifier = Modifier.size(26.dp)
                    )
                }

                BottomNavSlot(MainTab.STATS, activeTab == MainTab.STATS, Icons.Rounded.BarChart, Modifier.weight(1f)) { onSelectTab(MainTab.STATS) }
                BottomNavSlot(MainTab.ACCOUNTS, activeTab == MainTab.ACCOUNTS, Icons.Rounded.AccountBalanceWallet, Modifier.weight(1f)) { onSelectTab(MainTab.ACCOUNTS) }
            }
        }
    }
}

@Composable
private fun BottomNavSlot(
    tab: MainTab,
    selected: Boolean,
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    Column(
        modifier = modifier
            .heightIn(min = 52.dp)
            .clip(RoundedCornerShape(14.dp))
            .testTag("nav_tab_${tab.name.lowercase()}")
            .clickable(onClick = onClick)
            .padding(vertical = 4.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        Box(
            modifier = Modifier
                .clip(RoundedCornerShape(999.dp))
                .background(if (selected) MaterialTheme.colorScheme.primaryContainer else androidx.compose.ui.graphics.Color.Transparent)
                .padding(horizontal = 14.dp, vertical = 3.dp),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = if (selected) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(22.dp)
            )
        }
        Text(
            text = tab.label,
            style = MaterialTheme.typography.labelSmall,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
            color = if (selected) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

@Composable
private fun ContextualLedgerActionDock(dock: LedgerActionDockState) {
    Surface(
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(modifier = Modifier.navigationBarsPadding()) {
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            Row(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 4.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    "已选 ${dock.selectedCount} / ${dock.totalVisibleCount} 笔",
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.SemiBold
                )
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    TextButton(onClick = dock.onSelectAll) { Text("全选结果 ${dock.totalVisibleCount} 笔") }
                    TextButton(onClick = dock.onCancel) { Text("取消") }
                }
            }
            Row(
                modifier = Modifier.fillMaxWidth().padding(start = 10.dp, end = 10.dp, bottom = 10.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                DockActionItem("归类", Icons.Rounded.Category, dock.selectedCount > 0, Modifier.weight(1f), dock.onBatchCategorize)
                DockActionItem("改时", Icons.Rounded.Schedule, dock.selectedCount > 0, Modifier.weight(1f), dock.onBatchTime)
                DockActionItem("合并", Icons.Rounded.MergeType, dock.canMerge, Modifier.weight(1f), dock.onMergeSelected)
                DockActionItem("导出", Icons.Rounded.Download, dock.selectedCount > 0, Modifier.weight(1f), dock.onExportSelected)
            }
        }
    }
}

@Composable
private fun DockActionItem(
    label: String,
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    enabled: Boolean,
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    Surface(
        modifier = modifier
            .heightIn(min = 50.dp)
            .clip(RoundedCornerShape(14.dp))
            .clickable(enabled = enabled, onClick = onClick),
        shape = RoundedCornerShape(14.dp),
        color = if (enabled) MaterialTheme.colorScheme.surfaceContainerLow else MaterialTheme.colorScheme.surfaceContainer
    ) {
        Column(
            modifier = Modifier.padding(vertical = 8.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(2.dp)
        ) {
            Icon(
                imageVector = icon,
                contentDescription = label,
                tint = if (enabled) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.45f),
                modifier = Modifier.size(19.dp)
            )
            Text(
                text = label,
                style = MaterialTheme.typography.labelSmall,
                color = if (enabled) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.45f)
            )
        }
    }
}
