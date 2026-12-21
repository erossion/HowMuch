package com.howmuch.app.ui.settings

import com.howmuch.app.domain.engine.readBounded

import android.Manifest
import android.accessibilityservice.AccessibilityServiceInfo
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.provider.OpenableColumns
import android.provider.Settings
import android.view.accessibility.AccessibilityManager
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Backup
import androidx.compose.material.icons.filled.Category
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.FileUpload
import androidx.compose.material.icons.filled.HealthAndSafety
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Notifications
import androidx.compose.material.icons.filled.Rule
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.howmuch.app.data.local.entity.AccountEntity
import com.howmuch.app.data.local.entity.ParseRuleEntity
import com.howmuch.app.data.local.entity.RawEventEntity
import com.howmuch.app.domain.engine.BillParseReport
import com.howmuch.app.domain.engine.ReconciliationPreview
import com.howmuch.app.domain.engine.RuleTestResult
import com.howmuch.app.domain.model.AmountFormatter
import com.howmuch.app.domain.model.DataSource
import com.howmuch.app.domain.model.NotificationMode
import com.howmuch.app.domain.model.TransactionType
import com.howmuch.app.service.HowMuchNotificationListenerService
import com.howmuch.app.service.PaymentAccessibilityService
import com.howmuch.app.ui.BillImportPreviewUiResult
import com.howmuch.app.ui.MainUiState
import com.howmuch.app.ui.MainViewModel
import com.howmuch.app.ui.security.AppLockManager
import com.howmuch.app.ui.security.BiometricHelper
import com.howmuch.app.ui.theme.HowMuchColors
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.roundToLong

enum class SettingsSubPage(val title: String) {
    HUB("设置与运维中心"),
    NOTIFICATIONS("通知聚合与降噪设置"),
    PERMISSIONS("OriginOS 7 权限与保活体检"),
    RULE_SANDBOX("通知收件箱与规则沙盒"),
    BILL_IMPORT("多平台账单导入与对账"),
    CATEGORIES_TAGS("收支分类与自定义标签"),
    SECURITY("生物识别锁与隐私防窥"),
    BACKUP_EXTENSIONS("备份与存储")
}

@Composable
fun SettingsFlowHost(
    state: MainUiState,
    viewModel: MainViewModel,
    appLockManager: AppLockManager,
    activity: FragmentActivity,
    initialSubPage: SettingsSubPage? = null,
    onCloseSettings: () -> Unit
) {
    var currentPage by remember(initialSubPage) { mutableStateOf(initialSubPage ?: SettingsSubPage.HUB) }

    BackHandler {
        if (currentPage == SettingsSubPage.HUB) onCloseSettings()
        else currentPage = SettingsSubPage.HUB
    }

    Column(modifier = Modifier.fillMaxSize()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 8.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            IconButton(onClick = {
                if (currentPage == SettingsSubPage.HUB) onCloseSettings()
                else currentPage = SettingsSubPage.HUB
            }) {
                Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "返回")
            }
            Text(
                text = currentPage.title,
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.Bold
            )
        }
        HorizontalDivider()

        when (currentPage) {
            SettingsSubPage.HUB -> SettingsHubList(state, viewModel) { currentPage = it }
            SettingsSubPage.NOTIFICATIONS -> NotificationSettingsPage(state, viewModel, appLockManager)
            SettingsSubPage.PERMISSIONS -> PermissionHealthPage(state, viewModel, appLockManager)
            SettingsSubPage.RULE_SANDBOX -> RuleSandboxPage(state, viewModel)
            SettingsSubPage.BILL_IMPORT -> BillImportPage(viewModel, appLockManager)
            SettingsSubPage.CATEGORIES_TAGS -> CategoryTagPage(state, viewModel)
            SettingsSubPage.SECURITY -> SecuritySettingsPage(state, viewModel, activity)
            SettingsSubPage.BACKUP_EXTENSIONS -> BackupExtensionsPage(state, viewModel, appLockManager)
        }
    }
}

@Composable
private fun SettingsHubList(state: MainUiState, viewModel: MainViewModel, onNavigate: (SettingsSubPage) -> Unit) {
    val entries = listOf(
        Triple(
            SettingsSubPage.NOTIFICATIONS,
            Icons.Default.Notifications,
            "当前模式：${state.settings.notificationMode.label} · 自定义监听 ${state.settings.customMonitoredPackages.size} 个App"
        ),
        Triple(SettingsSubPage.PERMISSIONS, Icons.Default.HealthAndSafety, "通知监听实时诊断 / 短信 / 无障碍三态 / 电池白名单"),
        Triple(SettingsSubPage.RULE_SANDBOX, Icons.Default.Rule, "通知收件箱(${state.rawEvents.size}) · 一键转记账 · 测试与自定义正则"),
        Triple(SettingsSubPage.BILL_IMPORT, Icons.Default.FileUpload, "微信/支付宝(.xlsx/.csv/.zip) · 工行/招行(.xlsx/.csv/.pdf)"),
        Triple(SettingsSubPage.CATEGORIES_TAGS, Icons.Default.Category, "分别管理支出/收入分类、标签与自动旅行标签"),
        Triple(SettingsSubPage.SECURITY, Icons.Default.Lock, "生物解锁(${if (state.settings.biometricLockEnabled) "开" else "关"}) · 宽限期 ${state.settings.lockGracePeriodSeconds}s · 防截屏"),
        Triple(SettingsSubPage.BACKUP_EXTENSIONS, Icons.Default.Backup, "自动加密备份 · 恢复 · 存储管理 · CSV 导出 · AI 分类")
    )

    LazyColumn(
        modifier = Modifier.fillMaxSize().padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        item {
            var show by remember { mutableStateOf(false) }
            val periods = com.howmuch.app.domain.engine.LedgerPeriod.entries.filter { it.name != "CUSTOM" }
            val selected = periods.find { it.name == state.settings.ledgerDefault } ?: periods.first()
            Card(Modifier.fillMaxWidth().clickable { show = true }) {
                Row(Modifier.fillMaxWidth().padding(16.dp), horizontalArrangement = Arrangement.SpaceBetween) {
                    Text("流水默认时间范围")
                    Text(selected.label, color = MaterialTheme.colorScheme.primary)
                }
            }
            if (show) AlertDialog(
                onDismissRequest = { show = false },
                title = { Text("流水默认时间范围") },
                text = {
                    LazyColumn {
                        items(periods) { period ->
                            TextButton(onClick = { viewModel.setLedgerDefault(period.name); show = false }) {
                                Text((if (period == selected) "✓ " else "") + period.label)
                            }
                        }
                    }
                }, confirmButton = { TextButton(onClick = { show = false }) { Text("关闭") } }
            )
        }
        items(entries) { (page, icon, subtitle) ->
            Card(modifier = Modifier.fillMaxWidth().clickable { onNavigate(page) }) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(14.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(icon, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                    Spacer(Modifier.width(12.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(page.title, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
                        Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    Icon(Icons.Default.ChevronRight, contentDescription = null)
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun NotificationSettingsPage(
    state: MainUiState,
    viewModel: MainViewModel,
    appLockManager: AppLockManager
) {
    val ctx = LocalContext.current
    val s = state.settings
    var thresholdText by remember(s.hybridExpenseThresholdCents) {
        mutableStateOf((s.hybridExpenseThresholdCents / 100L).toString())
    }
    var timesText by remember(s.periodicTimes) {
        mutableStateOf(s.periodicTimes.joinToString(", "))
    }
    var countText by remember(s.periodicCountThreshold) {
        mutableStateOf(s.periodicCountThreshold.toString())
    }
    var debounceText by remember(s.debounceWindowSeconds) { mutableStateOf(s.debounceWindowSeconds.toString()) }
    var backfillText by remember(s.delayedBackfillMinutes) { mutableStateOf(s.delayedBackfillMinutes.toString()) }

    LazyColumn(
        modifier = Modifier.fillMaxSize().padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        item {
            Text("通知推送模式（随时可切换）", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
            Spacer(Modifier.height(6.dp))
            NotificationMode.entries.forEach { mode ->
                Card(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 3.dp)
                        .clickable { viewModel.setNotificationMode(mode) }
                ) {
                    Row(
                        modifier = Modifier.padding(12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(mode.label, fontWeight = FontWeight.Bold)
                            Text(mode.description, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        FilterChip(
                            selected = s.notificationMode == mode,
                            onClick = { viewModel.setNotificationMode(mode) },
                            label = { Text(if (s.notificationMode == mode) "当前使用" else "切换") }
                        )
                    }
                }
            }
        }

        item {
            Card(modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("智能混合模式独立触发条件", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
                    ToggleRow("单笔支出 ≥ 阈值时即时提醒", s.hybridNotifyLargeExpense) {
                        viewModel.updateHybridSettings(notifyLarge = it)
                    }
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedTextField(
                            value = thresholdText,
                            onValueChange = { thresholdText = it.filter(Char::isDigit) },
                            label = { Text("大额支出阈值 (元)") },
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                            modifier = Modifier.weight(1f),
                            singleLine = true
                        )
                        Button(onClick = {
                            val yuan = thresholdText.toLongOrNull() ?: 500L
                            viewModel.updateHybridSettings(thresholdCents = yuan * 100L)
                            Toast.makeText(ctx, "阈值已更新为 ¥$yuan", Toast.LENGTH_SHORT).show()
                        }) { Text("应用") }
                    }
                    ToggleRow("所有收入/退款到账即时提醒", s.hybridNotifyIncome) {
                        viewModel.updateHybridSettings(notifyIncome = it)
                    }
                    ToggleRow("低置信度/异常待确认即时提醒", s.hybridNotifyLowConfidence) {
                        viewModel.updateHybridSettings(notifyLowConf = it)
                    }
                    ToggleRow("预算超支/到达预警线即时提醒", s.hybridNotifyBudgetAlert) {
                        viewModel.updateHybridSettings(notifyBudget = it)
                    }
                }
            }
        }

        item {
            Card(modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("周期汇总触发设置（定时 & 满笔数可同时启用）", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
                    ToggleRow("按固定时间点推送汇总", s.periodicTimeEnabled) {
                        viewModel.updatePeriodicSettings(timeEnabled = it)
                    }
                    OutlinedTextField(
                        value = timesText,
                        onValueChange = { timesText = it },
                        label = { Text("推送时间点（24h格式，逗号分隔，如 12:30, 21:30）") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    ToggleRow("按累计未读笔数触发汇总", s.periodicCountEnabled) {
                        viewModel.updatePeriodicSettings(countEnabled = it)
                    }
                    OutlinedTextField(
                        value = countText,
                        onValueChange = { countText = it.filter(Char::isDigit).take(2) },
                        label = { Text("每满 N 笔自动发一次汇总") },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(onClick = {
                            val parsedTimes = timesText.split(",").map { it.trim() }.filter { it.matches(Regex("\\d{2}:\\d{2}")) }
                            val cnt = (countText.toIntOrNull() ?: 5).coerceIn(1, 50)
                            viewModel.updatePeriodicSettings(times = parsedTimes.ifEmpty { listOf("12:30", "21:30") }, countThreshold = cnt)
                            Toast.makeText(ctx, "周期汇总策略已保存", Toast.LENGTH_SHORT).show()
                        }) { Text("保存汇总配置") }
                        OutlinedButton(onClick = {
                            viewModel.triggerSummaryNow { sent ->
                                Toast.makeText(ctx, if (sent) "已发送当前汇总通知" else "暂无新流水可汇总", Toast.LENGTH_SHORT).show()
                            }
                        }) { Text("立即推送一次汇总") }
                    }
                }
            }
        }

        item {
            Card(modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("分 App 自动清除原通知开关（先落库再清理）", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
                    Text("建议配合下方按钮将银行 App 通知渠道设为“静默”，只留 HowMuch 统一发声。", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    ToggleRow("清除中国工商银行原通知", s.cancelIcbcNotify) { viewModel.updateCancelNotify(icbc = it) }
                    ToggleRow("清除招商银行原通知", s.cancelCmbNotify) { viewModel.updateCancelNotify(cmb = it) }
                    ToggleRow("清除云闪付原通知", s.cancelUnionPayNotify) { viewModel.updateCancelNotify(unionPay = it) }
                    ToggleRow("清除支付宝原通知", s.cancelAlipayNotify) { viewModel.updateCancelNotify(alipay = it) }
                    ToggleRow("清除短信通知", s.cancelSmsNotify) { viewModel.updateCancelNotify(sms = it) }
                    ToggleRow("清除微信独立支付通知（群聊永不误删）", s.cancelWeChatPayNotify) { viewModel.updateCancelNotify(wechat = it) }
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        listOf("com.icbc" to "工行通知设置", "cmb.pb" to "招行通知设置", "com.unionpay" to "云闪付通知设置").forEach { (pkg, label) ->
                            OutlinedButton(onClick = {
                                appLockManager.setExternalFlowExempt(true)
                                val i = Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).apply {
                                    putExtra(Settings.EXTRA_APP_PACKAGE, pkg)
                                }
                                runCatching { ctx.startActivity(i) }.onFailure {
                                    Toast.makeText(ctx, "未检测到该 App 或无法跳转", Toast.LENGTH_SHORT).show()
                                }
                            }) { Text(label) }
                        }
                    }
                }
            }
        }

        item {
            var showAppPicker by remember { mutableStateOf(false) }
            Card(modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("监听 App 范围与自定义追加", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
                    Text(
                        "内置已覆盖：工商银行 / 融e联 / 招商银行 / 掌上生活 / 云闪付 / 支付宝 / 微信 / 系统短信。如需监控其他银行或钱包 App 通知，可点击下方勾选（系统将自动用通用金融语义解析并留存通知收件箱）。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    if (s.customMonitoredPackages.isNotEmpty()) {
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            s.customMonitoredPackages.forEach { customPkg ->
                                FilterChip(
                                    selected = true,
                                    onClick = {
                                        viewModel.setCustomMonitoredPackages(s.customMonitoredPackages - customPkg)
                                    },
                                    label = { Text("$customPkg ✕") }
                                )
                            }
                        }
                    }
                    OutlinedButton(onClick = { showAppPicker = true }) {
                        Icon(Icons.Default.Add, contentDescription = null)
                        Spacer(Modifier.width(6.dp))
                        Text("选择手机上其他已安装 App (${s.customMonitoredPackages.size})")
                    }
                }
            }
            if (showAppPicker) {
                InstalledAppPickerDialog(
                    selectedPackages = s.customMonitoredPackages,
                    onDismiss = { showAppPicker = false },
                    onConfirm = { newSet ->
                        viewModel.setCustomMonitoredPackages(newSet)
                        showAppPicker = false
                        Toast.makeText(ctx, "已更新自定义监听列表 (${newSet.size} 个)", Toast.LENGTH_SHORT).show()
                    }
                )
            }
        }

        item {
            Card(modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("跨渠道合并时间窗", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedTextField(
                            value = debounceText,
                            onValueChange = { debounceText = it.filter(Char::isDigit).take(2) },
                            label = { Text("实时防抖(秒)") },
                            modifier = Modifier.weight(1f),
                            singleLine = true
                        )
                        OutlinedTextField(
                            value = backfillText,
                            onValueChange = { backfillText = it.filter(Char::isDigit).take(2) },
                            label = { Text("延迟回溯(分)") },
                            modifier = Modifier.weight(1f),
                            singleLine = true
                        )
                    }
                    Button(onClick = {
                        viewModel.updateMergeWindows(
                            debounceText.toIntOrNull() ?: 8,
                            backfillText.toIntOrNull() ?: 5
                        )
                        Toast.makeText(ctx, "时间窗已保存", Toast.LENGTH_SHORT).show()
                    }) { Text("保存时间窗") }
                }
            }
        }
    }
}

private data class InstalledAppItem(
    val label: String,
    val packageName: String,
    val isSystem: Boolean
)

@Composable
private fun InstalledAppPickerDialog(
    selectedPackages: Set<String>,
    onDismiss: () -> Unit,
    onConfirm: (Set<String>) -> Unit
) {
    val ctx = LocalContext.current
    var loading by remember { mutableStateOf(true) }
    var apps by remember { mutableStateOf<List<InstalledAppItem>>(emptyList()) }
    var search by remember { mutableStateOf("") }
    var currentSelection by remember(selectedPackages) { mutableStateOf(selectedPackages) }

    val builtInFinancialPkgs = remember {
        setOf(
            "com.icbc", "com.icbc.im", "com.icbc.elife",
            "cmb.pb", "com.cmbchina.pb", "com.cmbchina.ccd.pluto.cmbActivity",
            "com.tencent.mm", "com.eg.android.AlipayGphone", "com.unionpay"
        )
    }

    LaunchedEffect(Unit) {
        apps = withContext(Dispatchers.IO) {
            val pm = ctx.packageManager
            val mainIntent = Intent(Intent.ACTION_MAIN, null).addCategory(Intent.CATEGORY_LAUNCHER)
            val resolved = runCatching {
                @Suppress("DEPRECATION")
                pm.queryIntentActivities(mainIntent, 0)
            }.getOrElse { emptyList() }
            resolved
                .mapNotNull { info ->
                    val ai = info.activityInfo?.applicationInfo ?: return@mapNotNull null
                    val pkg = ai.packageName
                    if (pkg == ctx.packageName || pkg in builtInFinancialPkgs) return@mapNotNull null
                    val label = runCatching { info.loadLabel(pm).toString() }.getOrElse { pkg }
                    val isSys = (ai.flags and ApplicationInfo.FLAG_SYSTEM) != 0
                    InstalledAppItem(label = label, packageName = pkg, isSystem = isSys)
                }
                .distinctBy { it.packageName }
                .sortedWith(compareBy({ it.isSystem }, { it.label.lowercase() }))
        }
        loading = false
    }

    val filtered = remember(apps, search, currentSelection) {
        val q = search.trim()
        val list = if (q.isBlank()) apps else apps.filter {
            it.label.contains(q, ignoreCase = true) || it.packageName.contains(q, ignoreCase = true)
        }
        list.sortedByDescending { it.packageName in currentSelection }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("选择额外监听的 App") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = search,
                    onValueChange = { search = it },
                    label = { Text("搜索 App 名称或包名") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                if (loading) {
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(16.dp),
                        horizontalArrangement = Arrangement.Center
                    ) { CircularProgressIndicator(modifier = Modifier.size(28.dp)) }
                } else {
                    LazyColumn(modifier = Modifier.fillMaxWidth().heightIn(max = 320.dp)) {
                        items(filtered, key = { it.packageName }) { item ->
                            val checked = item.packageName in currentSelection
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable {
                                        currentSelection = if (checked) {
                                            currentSelection - item.packageName
                                        } else {
                                            currentSelection + item.packageName
                                        }
                                    }
                                    .padding(vertical = 4.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Checkbox(
                                    checked = checked,
                                    onCheckedChange = { isChecked ->
                                        currentSelection = if (isChecked) {
                                            currentSelection + item.packageName
                                        } else {
                                            currentSelection - item.packageName
                                        }
                                    }
                                )
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(item.label, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
                                    Text(item.packageName, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = { onConfirm(currentSelection) }) { Text("确定 (${currentSelection.size})") }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("取消") }
        }
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun PermissionHealthPage(
    state: MainUiState,
    viewModel: MainViewModel,
    appLockManager: AppLockManager
) {
    val ctx = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    var resumeTick by remember { mutableIntStateOf(0) }
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                resumeTick++
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    val notifListenerGranted = remember(resumeTick) { isNotificationListenerEnabled(ctx) }
    val a11yGranted = remember(resumeTick) { isAccessibilityServiceEnabled(ctx) }
    val a11yManagerRunning = remember(resumeTick) { isAccessibilityActuallyRunning(ctx) }
    val smsGranted = remember(resumeTick) {
        ContextCompat.checkSelfPermission(ctx, Manifest.permission.RECEIVE_SMS) == PackageManager.PERMISSION_GRANTED
    }
    val postNotifGranted = remember(resumeTick) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            ContextCompat.checkSelfPermission(ctx, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
        } else true
    }
    val batteryIgnored = remember(resumeTick) {
        val pm = ctx.getSystemService(Context.POWER_SERVICE) as PowerManager
        pm.isIgnoringBatteryOptimizations(ctx.packageName)
    }

    val runtimePermLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { resumeTick++ }

    val diag = state.diagnostics
    val a11yRunning = diag.accessibilityConnected || a11yManagerRunning

    LazyColumn(
        modifier = Modifier.fillMaxSize().padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        item {
            Card(modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("实时服务连接诊断", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
                    val notifDiagText = when {
                        !notifListenerGranted -> "未授予系统通知使用权"
                        diag.notificationListenerConnected -> "已连接 ✓（系统正常投递通知中）"
                        else -> "系统开关已开启但尚未绑定 ⚠（侧载常见：请点“允许受限设置”后点“强制重启监听组件”）"
                    }
                    Text(
                        text = "通知监听真实状态：$notifDiagText",
                        style = MaterialTheme.typography.bodySmall,
                        color = if (diag.notificationListenerConnected) HowMuchColors.IncomeLight else HowMuchColors.WarningAmber
                    )
                    val a11yDiagText = when {
                        a11yGranted && a11yRunning -> "运行中 ✓"
                        a11yGranted && !a11yRunning -> "开关开着但后台被 OriginOS 暂停/回收 ⚠"
                        else -> "未开启（可选补盲，不影响通知监听记账）"
                    }
                    Text(
                        text = "无障碍真实状态：$a11yDiagText",
                        style = MaterialTheme.typography.bodySmall,
                        color = when {
                            a11yGranted && a11yRunning -> HowMuchColors.IncomeLight
                            a11yGranted && !a11yRunning -> HowMuchColors.WarningAmber
                            else -> MaterialTheme.colorScheme.onSurfaceVariant
                        }
                    )
                    Text(
                        text = "本次启动已收到通知数：${diag.totalNotificationsSeen} 条" +
                            if (diag.lastSeenPackage.isNotBlank()) "\n最近捕获：${diag.lastSeenPackage} (${diag.lastSeenTitle})" else "",
                        style = MaterialTheme.typography.bodySmall
                    )
                    diag.lastError?.let { err ->
                        Text("最近异常：$err", style = MaterialTheme.typography.bodySmall, color = HowMuchColors.ExpenseLight)
                    }
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(onClick = {
                            HowMuchNotificationListenerService.requestRebindSafe(ctx)
                            Toast.makeText(ctx, "已请求重新绑定通知监听", Toast.LENGTH_SHORT).show()
                        }) { Text("重新绑定通知监听") }
                        OutlinedButton(onClick = {
                            HowMuchNotificationListenerService.forceRestartListener(ctx)
                            Toast.makeText(ctx, "已强制重启通知监听组件", Toast.LENGTH_SHORT).show()
                        }) { Text("强制重启监听组件") }
                        OutlinedButton(onClick = {
                            appLockManager.setExternalFlowExempt(true)
                            val intent = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
                                data = Uri.parse("package:${ctx.packageName}")
                            }
                            ctx.startActivity(intent)
                        }) { Text("应用信息（允许受限设置）") }
                    }
                }
            }
        }
        item {
            PermissionStatusCard(
                title = "1. 通知使用权（核心必选）",
                desc = "系统开关=${if (notifListenerGranted) "开" else "关"} · 实时绑定=${if (diag.notificationListenerConnected) "已连接" else "未绑定"}。读取工行/招行/云闪付/支付宝/微信/短信与自定义 App 通知。",
                granted = notifListenerGranted && diag.notificationListenerConnected,
                buttonText = if (notifListenerGranted) "去重新开关一次" else "前往授权"
            ) {
                appLockManager.setExternalFlowExempt(true)
                ctx.startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
            }
        }
        item {
            PermissionStatusCard(
                title = "2. 短信直读与发送通知权限",
                desc = "防止 OriginOS 锁屏隐藏短信金额，并确保汇总通知正常发出。",
                granted = smsGranted && postNotifGranted,
                buttonText = "一键授权"
            ) {
                appLockManager.setExternalFlowExempt(true)
                val perms = buildList {
                    add(Manifest.permission.RECEIVE_SMS)
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                        add(Manifest.permission.POST_NOTIFICATIONS)
                    }
                }.toTypedArray()
                runtimePermLauncher.launch(perms)
            }
        }
        item {
            PermissionStatusCard(
                title = "3. 无障碍补盲（可选 · 仅微信/支付宝/云闪付）",
                desc = "系统开关=${if (a11yGranted) "开" else "关"} · 服务存活=${if (a11yRunning) "运行中" else "未运行"}。注：Android 微信 8.0.81 部分账号已被微信服务端屏蔽无障碍读取，建议主要依靠通知与账单对账。",
                granted = a11yGranted && a11yRunning,
                buttonText = if (a11yGranted) "系统无障碍页" else "打开无障碍设置"
            ) {
                appLockManager.setExternalFlowExempt(true)
                ctx.startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
            }
            Card(modifier = Modifier.fillMaxWidth().padding(top = 6.dp)) {
                Column(modifier = Modifier.padding(14.dp)) {
                    ToggleRow("在 App 内启用无障碍支付页识别", state.settings.accessibilityEnabledByUser) {
                        viewModel.setAccessibilityEnabledByUser(it)
                    }
                }
            }
        }
        item {
            PermissionStatusCard(
                title = "4. 忽略电池优化（OriginOS 7 防杀后台）",
                desc = "系统的电池策略可能影响后台接收和汇总时间，请按需调整。",
                granted = batteryIgnored,
                buttonText = "打开电池设置"
            ) {
                appLockManager.setExternalFlowExempt(true)
                runCatching { ctx.startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)) }.onFailure {
                    appLockManager.setExternalFlowExempt(false)
                    Toast.makeText(ctx, "请在系统设置中检查电池优化", Toast.LENGTH_LONG).show()
                }
            }
        }
        item {
            Card(modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("iQOO 15 / OriginOS 7 排查与保活提示", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
                    Text(
                        "· 侧载 APK（尤其启用“应用信息 → 右上角⋮ → 允许受限设置”前）：系统虽允许打开通知开关，但可能拒绝绑定服务，开启受限设置后点上方「强制重启监听组件」即可接通。\n" +
                            "· OriginOS 切到后台若仍清理无障碍服务，属系统节能机制；已在无障碍服务加入异常保护与多态运行检测。\n" +
                            "· 当前通知模式为「${state.settings.notificationMode.label}」：智能混合模式下默认单笔支出 ≥ ¥${state.settings.hybridExpenseThresholdCents / 100} 才即时提醒，小额会静默进入「流水」页。",
                        style = MaterialTheme.typography.bodySmall
                    )
                    ToggleRow("启用轻量常驻保活前台通知（推荐在 OriginOS 开启）", state.settings.keepAliveServiceEnabled) {
                        viewModel.toggleKeepAlive(ctx, it)
                    }
                    HorizontalDivider()
                    Text("后台监听低功耗巡检（WorkManager · 不联网零唤醒）", style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        listOf(15 to "每 15 分钟", 30 to "每 30 分钟", 0 to "关闭").forEach { (mins, label) ->
                            FilterChip(
                                selected = state.settings.healthCheckIntervalMinutes == mins,
                                onClick = {
                                    viewModel.setHealthCheckIntervalMinutes(mins)
                                    Toast.makeText(ctx, if (mins > 0) "已设为每${mins}分钟自动巡检重绑" else "已关闭定时巡检", Toast.LENGTH_SHORT).show()
                                },
                                label = { Text(label) }
                            )
                        }
                    }
                    ToggleRow("连续巡检失联时发送恢复提醒通知", state.settings.notifyOnListenerDisconnect) {
                        viewModel.setNotifyOnListenerDisconnect(it)
                    }
                }
            }
        }
    }
}

@Composable
private fun PermissionStatusCard(
    title: String,
    desc: String,
    granted: Boolean,
    buttonText: String,
    onClick: () -> Unit
) {
    Card(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(14.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                imageVector = if (granted) Icons.Default.CheckCircle else Icons.Default.Warning,
                contentDescription = null,
                tint = if (granted) HowMuchColors.IncomeLight else HowMuchColors.WarningAmber
            )
            Spacer(Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(title, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
                Text(desc, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Spacer(Modifier.width(8.dp))
            OutlinedButton(onClick = onClick) {
                Text(if (granted) "已就绪" else buttonText)
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun RuleSandboxPage(state: MainUiState, viewModel: MainViewModel) {
    val ctx = LocalContext.current
    var pkg by remember { mutableStateOf("cmb.pb") }
    var title by remember { mutableStateOf("招商银行动账提醒") }
    var content by remember { mutableStateOf("您账户0565于12月10日16:37在【拼多多支付-拼多多平台商户】发生快捷支付扣款，人民币47.99") }
    var testResult by remember { mutableStateOf<RuleTestResult?>(null) }
    var showAddRule by remember { mutableStateOf(false) }
    var showClearAllConfirm by remember { mutableStateOf(false) }
    var bookingRawEvent by remember { mutableStateOf<RawEventEntity?>(null) }
    var clearedLogs by remember { mutableStateOf(false) }

    val diag = state.diagnostics
    val notifListenerGranted = isNotificationListenerEnabled(ctx)

    LazyColumn(
        modifier = Modifier.fillMaxSize().padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        item {
            Card(modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(
                        text = "通知监听：${if (diag.notificationListenerConnected) "已实时接通 ✓" else "未接通 ⚠"} · 已见 ${diag.totalNotificationsSeen} 条通知",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold,
                        color = if (diag.notificationListenerConnected) HowMuchColors.IncomeLight else HowMuchColors.WarningAmber
                    )
                    Text("未匹配的通知不保存正文。已入账凭据仅用于账务核对。")
                }
            }
        }

        item {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("通知收件箱与原始审计日志 (${state.rawEvents.size})", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
                if (state.rawEvents.isNotEmpty()) {
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(onClick = {
                            clearedLogs = true
                            viewModel.clearUnlinkedRawEvents()
                            Toast.makeText(ctx, "已清理未入账普通通知日志（已记账流水快照保留）", Toast.LENGTH_SHORT).show()
                        }) { Text("清理未入账噪音") }
                        OutlinedButton(onClick = { showClearAllConfirm = true }) { Text("清空全部日志") }
                    }
                }
            }
        }
        if (state.rawEvents.isEmpty()) {
            item {
                val emptyText = when {
                    clearedLogs -> "已清理所选日志"
                    !notifListenerGranted -> "尚未授权通知使用权，可到权限体检查看"
                    !diag.notificationListenerConnected -> "监听尚未连接，可到权限体检尝试重新绑定"
                    else -> "监听已连接，暂无可查看的记录"
                }
                Card(modifier = Modifier.fillMaxWidth()) {
                    Text(
                        emptyText,
                        modifier = Modifier.padding(14.dp),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        } else {
            items(state.rawEvents.take(50), key = { it.id }) { ev ->
                Card(modifier = Modifier.fillMaxWidth()) {
                    Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                "${ev.source.displayName} [${ev.packageName}] · ${AmountFormatter.formatDateTimeShort(ev.occurredAt)}",
                                style = MaterialTheme.typography.labelSmall,
                                fontWeight = FontWeight.Bold,
                                modifier = Modifier.weight(1f)
                            )
                            Text(
                                ev.ignoreReason ?: (ev.parsedDirection?.label ?: "已记录"),
                                style = MaterialTheme.typography.labelSmall,
                                color = if (ev.transactionId != null) HowMuchColors.IncomeLight else HowMuchColors.WarningAmber
                            )
                            IconButton(onClick = { viewModel.deleteRawEvent(ev.id) }) {
                                Icon(Icons.Default.Delete, contentDescription = "删除此日志", modifier = Modifier.size(18.dp))
                            }
                        }
                        Text("${ev.rawTitle}  ${ev.rawContent}".trim(), style = MaterialTheme.typography.bodySmall, maxLines = 4)
                        if (ev.transactionId == null || !ev.isMerged) {
                            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                                OutlinedButton(onClick = { bookingRawEvent = ev }) {
                                    Text("手动转记账")
                                }
                            }
                        }
                    }
                }
            }
        }

        item {
            Card(modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("离线解析预览 · 不入账、不学习、不推送", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        listOf(
                            "cmb.pb" to "招行",
                            "com.icbc" to "工行",
                            "com.tencent.mm" to "微信",
                            "com.eg.android.AlipayGphone" to "支付宝",
                            "com.unionpay" to "云闪付",
                            "sms" to "短信"
                        ).forEach { (p, label) ->
                            FilterChip(selected = pkg == p, onClick = { pkg = p }, label = { Text(label) })
                        }
                    }
                    OutlinedTextField(value = title, onValueChange = { title = it }, label = { Text("通知标题 / 短信发件人") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                    OutlinedTextField(value = content, onValueChange = { content = it }, label = { Text("通知正文 / 短信全文") }, maxLines = 4, modifier = Modifier.fillMaxWidth())
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(onClick = {
                            testResult = viewModel.testParseInSandbox(pkg, title, content)
                        }) { Text("测试解析") }
                        OutlinedButton(onClick = { showAddRule = true }) {
                            Icon(Icons.Default.Add, null)
                            Spacer(Modifier.width(4.dp))
                            Text("新增自定义规则")
                        }
                    }
                    testResult?.let { res ->
                        val parsed = res.parsed
                        Card(modifier = Modifier.fillMaxWidth()) {
                            Column(modifier = Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                Text("命中规则：${res.matchedRuleName}", fontWeight = FontWeight.Bold)
                                if (parsed == null) {
                                    Text("未提取到交易：${res.ignoreReason ?: "格式不匹配"}", color = HowMuchColors.ExpenseLight)
                                } else {
                                    Text("方向：${parsed.direction.label} | 金额：${AmountFormatter.formatSigned(parsed.baseAmountCents, parsed.direction, parsed.originalAmountCents, parsed.originalCurrency)}")
                                    Text("商户：${parsed.merchant ?: "无"} | 尾号：${parsed.cardLast4 ?: "无"} | 余额：${parsed.reportedBalanceCents?.let { AmountFormatter.formatCentsPlain(it) } ?: "无"}")
                                    Text("置信度：${parsed.confidence}%")
                                }
                            }
                        }
                    }
                }
            }
        }

        item {
            Text("已启用规则模板 (${state.parseRules.size})", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
        }
        items(state.parseRules, key = { it.id }) { rule ->
            Card(modifier = Modifier.fillMaxWidth()) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(12.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("${rule.name} (${rule.direction.label})", fontWeight = FontWeight.SemiBold)
                        Text("${rule.packageName} · ${rule.contentRegex}", style = MaterialTheme.typography.labelSmall, maxLines = 2)
                    }
                    Switch(checked = rule.enabled, onCheckedChange = {
                        viewModel.upsertParseRule(rule.copy(enabled = it))
                    })
                }
            }
        }
    }

    if (showAddRule) {
        AddCustomRuleDialog(
            onDismiss = { showAddRule = false },
            onSave = {
                viewModel.upsertParseRule(it)
                showAddRule = false
            }
        )
    }

    bookingRawEvent?.let { ev ->
        QuickBookRawEventDialog(
            event = ev,
            accounts = state.accounts,
            onDismiss = { bookingRawEvent = null },
            onConfirm = { type, txTitle, cents, accId ->
                viewModel.bookRawEventManually(ev, type, txTitle, cents, accId) {
                    Toast.makeText(ctx, "已成功转入账本", Toast.LENGTH_SHORT).show()
                }
                bookingRawEvent = null
            }
        )
    }

    if (showClearAllConfirm) {
        AlertDialog(
            onDismissRequest = { showClearAllConfirm = false },
            title = { Text("确认清空全部通知日志？") },
            text = {
                Text("将清空收件箱中的全部原始通知与审计日志（共 ${state.rawEvents.size} 条）。已入账流水、账户余额与统计数据不会被删除，但之后流水详情中的历史原始快照将不再显示。")
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        clearedLogs = true
                        viewModel.clearAllRawEvents()
                        showClearAllConfirm = false
                        Toast.makeText(ctx, "已清空全部原始审计日志", Toast.LENGTH_SHORT).show()
                    }
                ) { Text("确认清空") }
            },
            dismissButton = {
                TextButton(onClick = { showClearAllConfirm = false }) { Text("取消") }
            }
        )
    }
}

private fun extractGuessedAmountYuan(text: String): String {
    val sanitized = text
        .replace(Regex("(?:当前)?(?:余额|可用余额|可用额度)(?:为)?(?:人民币|RMB|CNY|¥|￥)?\\s*[0-9,]+(?:\\.\\d{1,2})?\\s*元?"), " ")
        .replace(Regex("(?:尾号为?|账户为?|卡号为?)[^0-9\\n]{0,4}\\d{4}"), " ")
        .replace(Regex("\\d{4}[-/.年]\\d{1,2}[-/.月]\\d{1,2}日?"), " ")
        .replace(Regex("\\d{1,2}月\\d{1,2}日"), " ")
        .replace(Regex("\\d{1,2}:\\d{2}(?::\\d{2})?"), " ")
    val raw = Regex("(?:¥|￥|人民币|RMB|CNY)\\s*([0-9,]+(?:\\.\\d{1,2})?)").find(sanitized)?.groupValues?.getOrNull(1)
        ?: Regex("([0-9,]+(?:\\.\\d{1,2})?)\\s*元").find(sanitized)?.groupValues?.getOrNull(1)
        ?: Regex("([0-9,]+\\.\\d{2})").find(sanitized)?.groupValues?.getOrNull(1)
        ?: return ""
    return raw.replace(",", "")
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun QuickBookRawEventDialog(
    event: RawEventEntity,
    accounts: List<AccountEntity>,
    onDismiss: () -> Unit,
    onConfirm: (TransactionType, String, Long, String) -> Unit
) {
    val guessedAmt = remember(event.id) {
        extractGuessedAmountYuan("${event.rawTitle} ${event.rawContent}")
    }
    var txType by remember { mutableStateOf(TransactionType.EXPENSE) }
    var txTitle by remember { mutableStateOf(event.rawTitle.ifBlank { "通知转记" }) }
    var amountText by remember { mutableStateOf(guessedAmt) }
    var selectedAccId by remember { mutableStateOf(accounts.firstOrNull()?.id.orEmpty()) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("通知转记为账单") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("${event.rawTitle} ${event.rawContent}".trim(), style = MaterialTheme.typography.bodySmall, maxLines = 3)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    listOf(TransactionType.EXPENSE, TransactionType.INCOME, TransactionType.REFUND).forEach { t ->
                        FilterChip(selected = txType == t, onClick = { txType = t }, label = { Text(t.label) })
                    }
                }
                OutlinedTextField(
                    value = txTitle,
                    onValueChange = { txTitle = it },
                    label = { Text("商户 / 标题") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = amountText,
                    onValueChange = { amountText = it },
                    label = { Text("金额 (元)") },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    accounts.take(6).forEach { acc ->
                        FilterChip(
                            selected = selectedAccId == acc.id,
                            onClick = { selectedAccId = acc.id },
                            label = { Text(acc.name) }
                        )
                    }
                }
            }
        },
        confirmButton = {
            val cents = ((amountText.toDoubleOrNull() ?: 0.0) * 100.0).roundToLong()
            TextButton(
                enabled = cents > 0L && selectedAccId.isNotBlank(),
                onClick = { onConfirm(txType, txTitle, cents, selectedAccId) }
            ) { Text("记一笔") }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("取消") }
        }
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun AddCustomRuleDialog(onDismiss: () -> Unit, onSave: (ParseRuleEntity) -> Unit) {
    var name by remember { mutableStateOf("") }
    var pkg by remember { mutableStateOf("*") }
    var direction by remember { mutableStateOf(TransactionType.EXPENSE) }
    var regex by remember { mutableStateOf("尾号(\\d{4}).*?消费([0-9.]+)元") }
    var amountGrp by remember { mutableStateOf("2") }
    var last4Grp by remember { mutableStateOf("1") }
    var merchantGrp by remember { mutableStateOf("0") }
    var balanceGrp by remember { mutableStateOf("0") }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("添加自定义解析正则") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                OutlinedTextField(value = name, onValueChange = { name = it }, label = { Text("规则名称") }, singleLine = true)
                OutlinedTextField(value = pkg, onValueChange = { pkg = it }, label = { Text("目标包名 (* 匹配所有)") }, singleLine = true)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    TransactionType.entries.forEach { t ->
                        FilterChip(selected = direction == t, onClick = { direction = t }, label = { Text(t.label) })
                    }
                }
                OutlinedTextField(value = regex, onValueChange = { regex = it }, label = { Text("正文正则表达式") }, maxLines = 2)
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    OutlinedTextField(value = amountGrp, onValueChange = { amountGrp = it.filter(Char::isDigit) }, label = { Text("金额组") }, modifier = Modifier.weight(1f), singleLine = true)
                    OutlinedTextField(value = last4Grp, onValueChange = { last4Grp = it.filter(Char::isDigit) }, label = { Text("尾号组") }, modifier = Modifier.weight(1f), singleLine = true)
                }
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    OutlinedTextField(value = merchantGrp, onValueChange = { merchantGrp = it.filter(Char::isDigit) }, label = { Text("商户组") }, modifier = Modifier.weight(1f), singleLine = true)
                    OutlinedTextField(value = balanceGrp, onValueChange = { balanceGrp = it.filter(Char::isDigit) }, label = { Text("余额组") }, modifier = Modifier.weight(1f), singleLine = true)
                }
            }
        },
        confirmButton = {
            TextButton(
                enabled = name.isNotBlank() && regex.isNotBlank(),
                onClick = {
                    onSave(
                        ParseRuleEntity(
                            name = name.trim(),
                            packageName = pkg.trim().ifBlank { "*" },
                            source = DataSource.GENERIC_BANK_NOTIFY,
                            direction = direction,
                            contentRegex = regex,
                            amountGroup = amountGrp.toIntOrNull() ?: 1,
                            merchantGroup = merchantGrp.toIntOrNull() ?: 0,
                            cardLast4Group = last4Grp.toIntOrNull() ?: 0,
                            balanceGroup = balanceGrp.toIntOrNull() ?: 0,
                            priority = 5,
                            isBuiltIn = false
                        )
                    )
                }
            ) { Text("保存") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("取消") } }
    )
}

@Composable
private fun BillImportPage(viewModel: MainViewModel, appLockManager: AppLockManager) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var preview by remember { mutableStateOf<ReconciliationPreview?>(null) }
    var repair by remember { mutableStateOf<com.howmuch.app.domain.engine.RepairPlan?>(null) }
    var undoPrompt by remember { mutableStateOf(false) }
    var backedUp by remember { mutableStateOf(false) }
    var feeIncluded by remember { mutableStateOf<Boolean?>(null) }
    var covered by remember { mutableStateOf<Map<String, Boolean>>(emptyMap()) }
    var lastReport by remember { mutableStateOf<BillParseReport?>(null) }
    var errorDiagnostics by remember { mutableStateOf<List<String>>(emptyList()) }
    var isParsing by remember { mutableStateOf(false) }
    var cachedBytes by remember { mutableStateOf<ByteArray?>(null) }
    var cachedFileName by remember { mutableStateOf("") }
    var passwordPrompt by remember { mutableStateOf<BillImportPreviewUiResult.PasswordRequired?>(null) }
    var passwordInput by remember { mutableStateOf("") }
    var statusMsg by remember {
        mutableStateOf("支持直接导入：\n· 微信账单（.xlsx / .csv / 加密 .zip）\n· 支付宝账单（App版 / 网页版 .csv / 加密 .zip）\n· 工商银行 / 招商银行流水（.csv / .xlsx / 加密或明文 .pdf）")
    }

    fun handleDecodeResult(fileName: String, result: BillImportPreviewUiResult) {
        when (result) {
            is BillImportPreviewUiResult.PasswordRequired -> {
                passwordPrompt = result
                statusMsg = "检测到加密文件（${fileName}），请输入密码后继续解析"
            }
            is BillImportPreviewUiResult.Error -> {
                preview = null
                lastReport = null
                errorDiagnostics = result.diagnostics
                statusMsg = result.message
            }
            is BillImportPreviewUiResult.Success -> {
                feeIncluded = null
                covered = emptyMap()
                lastReport = result.report
                errorDiagnostics = emptyList()
                preview = if (result.report.rows.isNotEmpty()) result.preview else null
                statusMsg = if (result.report.rows.isEmpty()) {
                    "已读取文件（${result.report.detectedFormat}），但未能提取到有效交易行，请查看下方解析诊断预览。"
                } else {
                    "解析完成 [${result.report.detectedFormat}]：已核对匹配 ${result.preview.matched.size} 笔，待新增 ${result.preview.missing.size} 笔"
                }
            }
        }
    }

    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        appLockManager.setExternalFlowExempt(false)
        if (uri == null) return@rememberLauncherForActivityResult
        preview = null
        covered = emptyMap()
        cachedBytes = null
        scope.launch {
            isParsing = true
            runCatching {
                val (bytes, displayName) = withContext(Dispatchers.IO) {
                    val b = ctx.contentResolver.openInputStream(uri)?.use { it.readBounded() }
                        ?: error("无法读取文件流")
                    val name = resolveDisplayName(ctx, uri)
                    b to name
                }
                cachedBytes = bytes
                cachedFileName = displayName
                passwordInput = ""
                val res = viewModel.previewBillImport(bytes, displayName, null)
                handleDecodeResult(displayName, res)
            }.onFailure {
                preview = null
                lastReport = null
                errorDiagnostics = listOf("异常: ${it.message}")
                statusMsg = "导入失败：${it.message}"
            }
            isParsing = false
        }
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize().padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        item {
            Card(modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(statusMsg, style = MaterialTheme.typography.bodyMedium)
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        Button(
                            enabled = !isParsing,
                            onClick = {
                                appLockManager.setExternalFlowExempt(true)
                                picker.launch(arrayOf("*/*"))
                            }
                        ) {
                            Icon(Icons.Default.FileUpload, null)
                            Spacer(Modifier.width(6.dp))
                            Text(if (isParsing) "解析中..." else "选择账单文件 (.xlsx / .csv / .zip / .pdf)")
                        }
                        if (isParsing) {
                            CircularProgressIndicator(modifier = Modifier.size(24.dp))
                        }
                    }
                }
            }
        }

        item {
            Text("历史账目复核", style = MaterialTheme.typography.titleMedium)
            Text("可重选原文件补充旧凭据。扫描只预览，不新增流水。提交前请保留可恢复的加密备份。")
            TextButton(enabled = !isParsing, onClick = {
                isParsing = true
                scope.launch {
                    backedUp = false
                    runCatching { viewModel.scanHistory(preview) }
                        .onSuccess { repair = it }
                        .onFailure { statusMsg = "扫描失败，未更改账本" }
                    isParsing = false
                }
            }) { Text(if (preview == null) "扫描现有账本" else "结合所选文件扫描历史") }
            TextButton(enabled = !isParsing, onClick = { undoPrompt = true }) { Text("撤回最近一次历史修复") }
        }
        lastReport?.let { rep ->
            item {
                Card(modifier = Modifier.fillMaxWidth()) {
                    Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text("解析诊断报告", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
                        Text("文件：$cachedFileName", style = MaterialTheme.typography.bodySmall)
                        Text(
                            "识别类型：${rep.detectedFormat} · 编码/工作表：${rep.detectedEncodingOrSheet} · 总行数：${rep.totalRawRows} · 表头行：${if (rep.headerRowIndex >= 0) "第 ${rep.headerRowIndex + 1} 行" else "未找到"}",
                            style = MaterialTheme.typography.bodySmall
                        )
                        Text("成功提取有效交易：${rep.rows.size} 笔", style = MaterialTheme.typography.bodySmall, fontWeight = FontWeight.SemiBold)
                        if (rep.skippedReasons.isNotEmpty()) {
                            Text(
                                "跳过明细：${rep.skippedReasons.entries.joinToString("，") { "${it.key}(${it.value})" }}",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        if (rep.rows.isEmpty() && rep.sampleLines.isNotEmpty()) {
                            Spacer(Modifier.height(4.dp))
                            Text("文件前几行读取预览（排查表头用）：", style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.Bold)
                            rep.sampleLines.forEach { sample ->
                                Text(sample, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                        }
                    }
                }
            }
        }

        if (errorDiagnostics.isNotEmpty()) {
            item {
                Card(modifier = Modifier.fillMaxWidth()) {
                    Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text("错误诊断明细", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold, color = HowMuchColors.ExpenseLight)
                        errorDiagnostics.forEach { d ->
                            Text("· $d", style = MaterialTheme.typography.bodySmall)
                        }
                    }
                }
            }
        }

        preview?.let { p ->
            items(p.offers) { offer ->
                Card(Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(12.dp)) {
                        Text("${offer.institution}银行 · 尾号 ${offer.last4} · ${offer.rows} 条", fontWeight = FontWeight.Bold)
                        Text("仅绑定本人账户，后续收支共用。确认后立即保存，已有流水需另行复核。")
                        if (offer.choices.isEmpty()) Text("请在账户页添加或核对同银行、同卡种的账户")
                        offer.choices.forEach { account ->
                            TextButton(enabled = !isParsing, onClick = {
                                isParsing = true
                                scope.launch {
                                    runCatching { viewModel.bindInstrument(offer,account.id,p) }
                                        .onSuccess { preview = it; statusMsg = "已绑定，已刷新预览" }
                                        .onFailure { statusMsg = "绑定失败，请重新预览" }
                                    isParsing = false
                                }
                            }) { Text("确认绑定至 ${account.name}") }
                        }
                    }
                }
            }
            val fees = p.lines.filter { it.problemKind == com.howmuch.app.domain.model.ImportProblemKind.WITHDRAWAL_FEE }
            if (fees.isNotEmpty()) item {
                Text("${fees.size} 笔提现含手续费，请核对同批账单口径。不同口径请暂缓。暂缓后可重选原文件补确认。")
                listOf(null to "暂缓，保留待确认",true to "金额是总扣款，到账需减费用",false to "金额是净到账，另扣费用").forEach { (option,title) ->
                    TextButton(enabled = !isParsing, onClick = { feeIncluded = option }) {
                        Text(if (feeIncluded == option) "✓ $title" else title)
                    }
                }
            }
            val moved = p.lines.flatMap { it.superseded.keys }.distinct().size
            if (moved > 0) item {
                Text("以银行资金流水为准，将撤回 $moved 笔重叠平台自动入账的分录，保留凭据待核对。请逐组核实。", color = MaterialTheme.colorScheme.error)
            }
            item {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("预览 · 新增 ${p.missing.size} 笔", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
                    Button(
                        enabled = !isParsing && (p.matched.isNotEmpty() || p.missing.isNotEmpty()),
                        onClick = {
                            scope.launch {
                                isParsing = true
                                statusMsg = runCatching {
                                    val (rec, imp) = viewModel.applyBillImport(p, covered, feeIncluded) { done ->
                                        statusMsg = "正在核对 $done / ${p.lines.size}，提交完成前请勿退出"
                                    }
                                    "核对更新 $rec 笔，新增 $imp 笔（含待核对）"
                                }.getOrElse { "未提交，" + (it.message ?: "请重新选择文件") }
                                preview = null
                                isParsing = false
                            }
                        }
                    ) { Text("确认核对并补录") }
                }
            }
            for ((cutoff, rows) in p.lines.filter { it.cutoff != null && !it.replay }.groupBy { it.cutoff!! }) {
                item {
                    val choice = covered[cutoff.id]
                    val net = rows.filter {
                        it.problemKind == null || it.problemKind == com.howmuch.app.domain.model.ImportProblemKind.SAME_DAY_ORDER_UNKNOWN
                    }
                        .sumOf { if (it.row.type == TransactionType.EXPENSE) -it.row.amountCents else it.row.amountCents }
                    val gap = cutoff.unexplainedCents ?: cutoff.deltaCents
                    Text("${rows.first().account?.name} · 基准 ${AmountFormatter.formatDateTimeShort(cutoff.occurredAt)}")
                    Text("本组净变动 ${AmountFormatter.formatCentsPlain(net)}，若已覆盖则余额不变，差额由 ${AmountFormatter.formatCentsPlain(gap)} 变为 ${AmountFormatter.formatCentsPlain(gap-net)}")
                    Row {
                        TextButton(onClick = { covered = covered - cutoff.id }) { Text(if (choice == null) "✓ 自动" else "自动") }
                        TextButton(onClick = { covered = covered + (cutoff.id to true) }) { Text(if (choice == true) "✓ 已覆盖" else "已覆盖") }
                        TextButton(onClick = { covered = covered + (cutoff.id to false) }) { Text(if (choice == false) "✓ 未覆盖" else "未覆盖") }
                    }
                }
            }
            items(p.lines) { decision ->
                val row = decision.row
                Card(modifier = Modifier.fillMaxWidth()) {
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(12.dp),
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            val label = when {
                                decision.superseded.isNotEmpty() -> "银行入账 · 平台转待核"
                                decision.replay && decision.problemKind == com.howmuch.app.domain.model.ImportProblemKind.WITHDRAWAL_FEE -> "已有提现 · 待核对手续费"
                                decision.replay -> "已导入，跳过"
                                decision.matchedId != null -> "核对已有流水"
                                decision.problemKind == com.howmuch.app.domain.model.ImportProblemKind.SAME_DAY_ORDER_UNKNOWN && decision.cutoff?.id in covered.keys -> "按选择补录"
                                decision.problem != null -> "待核对 · " + com.howmuch.app.domain.model.ReviewReasonCodec.displayText(decision.problem).orEmpty()
                                decision.cutoff != null && covered[decision.cutoff.id] != false -> "只补历史"
                                else -> "新增入账"
                            }
                            Text(label + " · " + (decision.account?.name ?: "账户待定"), style = MaterialTheme.typography.labelSmall)
                            Text("[${row.type.label}] ${row.merchant}", fontWeight = FontWeight.SemiBold)
                            Text("${AmountFormatter.formatDateTimeShort(row.occurredAt)} · ${row.paymentMethod.ifBlank { row.sourceLabel }}", style = MaterialTheme.typography.bodySmall)
                        }
                        Text(AmountFormatter.formatSigned(row.amountCents, row.type), fontWeight = FontWeight.Bold)
                    }
                }
            }
        }
    }

    if (undoPrompt) AlertDialog(onDismissRequest = { undoPrompt = false },
        title = { Text("撤回历史修复？") },
        text = { Text("还原上个修复批次的原始账目。若涉及后续改动，将停止撤回。") },
        confirmButton = { TextButton(onClick = {
            undoPrompt = false
            isParsing = true
            scope.launch {
                statusMsg = runCatching { viewModel.undoRepair(); "已撤回历史修复" }
                    .getOrElse { it.message ?: "撤回失败" }
                preview = null
                isParsing = false
            }
        }) { Text("确认撤回") } },
        dismissButton = { TextButton(onClick = { undoPrompt = false }) { Text("取消") } })
    repair?.let { plan ->
        AlertDialog(onDismissRequest = { repair = null },
            title = { Text("修复预览 · ${plan.changes.size} 条") },
            text = {
                LazyColumn {
                    items(plan.impacts) { Text(it, fontWeight = FontWeight.Bold) }
                    items(plan.protected) { Text(it,color=MaterialTheme.colorScheme.error) }
                    items(plan.skipped.toList()) { Text("跳过 ${it.second} 条 · ${it.first}") }
                    item {
                        Text("只保留最近一次修复的撤回记录。手工更改和资料不足的流水需单独核实。")
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Checkbox(checked = backedUp, onCheckedChange = { backedUp = it })
                            Text("我已备份账本并核对变动")
                        }
                    }
                    items(plan.changes) { c ->
                        Text("${AmountFormatter.formatDateTimeShort(c.before.occurredAt)} · ${c.before.title} · ${c.why}")
                        Text(AmountFormatter.formatSigned(c.before.baseAmountCents,c.before.type) + " → " +
                            AmountFormatter.formatSigned(c.after.baseAmountCents,c.after.type))
                    }
                }
            },
            confirmButton = {
                TextButton(enabled = backedUp && plan.changes.isNotEmpty() && !isParsing, onClick = {
                    repair = null
                    isParsing = true
                    scope.launch {
                        statusMsg = runCatching { viewModel.applyRepair(plan); "已修复 ${plan.changes.size} 条，未新增流水" }
                            .getOrElse { "未提交 · " + (it.message ?: "请重新扫描") }
                        preview = null
                        isParsing = false
                    }
                }) { Text("确认修复") }
            }, dismissButton = { TextButton(onClick = { repair = null }) { Text("取消") } })
    }
    passwordPrompt?.let { prompt ->
        AlertDialog(
            onDismissRequest = { passwordPrompt = null },
            title = { Text(if (prompt.isPdf) "请输入 PDF 解密密码" else "请输入压缩包解压密码") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        if (prompt.isPdf) "银行导出的 PDF 流水通常带打开密码，密码仅在本地内存中用于即时解密。"
                        else "微信/支付宝官方邮件下载的 .zip 账单通常配有 6 位数字解压密码。",
                        style = MaterialTheme.typography.bodySmall
                    )
                    if (prompt.isWrongPassword) {
                        Text("密码不正确，请重新核对后输入", style = MaterialTheme.typography.bodySmall, color = HowMuchColors.ExpenseLight)
                    }
                    OutlinedTextField(
                        value = passwordInput,
                        onValueChange = { passwordInput = it },
                        label = { Text("解压/打开密码") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            },
            confirmButton = {
                TextButton(
                    enabled = passwordInput.isNotBlank() && cachedBytes != null,
                    onClick = {
                        val bytes = cachedBytes ?: return@TextButton
                        val fname = cachedFileName
                        val pwd = passwordInput
                        passwordPrompt = null
                        scope.launch {
                            isParsing = true
                            val res = viewModel.previewBillImport(bytes, fname, pwd)
                            handleDecodeResult(fname, res)
                            isParsing = false
                        }
                    }
                ) { Text("确定解压并解析") }
            },
            dismissButton = {
                TextButton(onClick = { passwordPrompt = null }) { Text("取消") }
            }
        )
    }
}

private fun resolveDisplayName(context: Context, uri: Uri): String {
    runCatching {
        context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
            if (c.moveToFirst()) {
                val idx = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                if (idx >= 0) {
                    val name = c.getString(idx)
                    if (!name.isNullOrBlank()) return name
                }
            }
        }
    }
    return uri.lastPathSegment?.substringAfterLast('/') ?: "bill_file"
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun CategoryTagPage(state: MainUiState, viewModel: MainViewModel) {
    var newCatName by remember { mutableStateOf("") }
    var newCatType by remember { mutableStateOf(TransactionType.EXPENSE) }
    var newTagName by remember { mutableStateOf("") }

    LazyColumn(
        modifier = Modifier.fillMaxSize().padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        item {
            Card(modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("自动标签模式（如旅行期间自动打 #旅行 标签）", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FilterChip(
                            selected = state.settings.activeAutoTagId == null,
                            onClick = { viewModel.setActiveAutoTag(null) },
                            label = { Text("关闭自动标签") }
                        )
                        state.tags.forEach { tag ->
                            FilterChip(
                                selected = state.settings.activeAutoTagId == tag.id,
                                onClick = { viewModel.setActiveAutoTag(tag.id) },
                                label = { Text("#${tag.name}") }
                            )
                        }
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                        OutlinedTextField(
                            value = newTagName,
                            onValueChange = { newTagName = it },
                            label = { Text("新建标签") },
                            modifier = Modifier.weight(1f),
                            singleLine = true
                        )
                        Button(enabled = newTagName.isNotBlank(), onClick = {
                            viewModel.addTag(newTagName)
                            newTagName = ""
                        }) { Text("添加") }
                    }
                }
            }
        }

        item {
            Card(modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("新增收支分类", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FilterChip(selected = newCatType == TransactionType.EXPENSE, onClick = { newCatType = TransactionType.EXPENSE }, label = { Text("支出分类") })
                        FilterChip(selected = newCatType == TransactionType.INCOME, onClick = { newCatType = TransactionType.INCOME }, label = { Text("收入分类") })
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                        OutlinedTextField(
                            value = newCatName,
                            onValueChange = { newCatName = it },
                            label = { Text("分类名称") },
                            modifier = Modifier.weight(1f),
                            singleLine = true
                        )
                        Button(enabled = newCatName.isNotBlank(), onClick = {
                            viewModel.upsertCategory(newCatName, newCatType, if (newCatType == TransactionType.INCOME) "#2E7D32" else "#1565C0")
                            newCatName = ""
                        }) { Text("添加") }
                    }
                }
            }
        }

        item { Text("支出分类", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold) }
        items(state.categories.filter { it.type == TransactionType.EXPENSE }, key = { it.id }) { cat ->
            Card(modifier = Modifier.fillMaxWidth()) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 8.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(cat.name + if (cat.isSystem) " (系统)" else "")
                    if (!cat.isSystem) {
                        IconButton(onClick = { viewModel.deleteCategory(cat) }) {
                            Icon(Icons.Default.Delete, contentDescription = "删除")
                        }
                    }
                }
            }
        }

        item { Text("收入分类", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold) }
        items(state.categories.filter { it.type == TransactionType.INCOME }, key = { it.id }) { cat ->
            Card(modifier = Modifier.fillMaxWidth()) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 8.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(cat.name + if (cat.isSystem) " (系统)" else "")
                    if (!cat.isSystem) {
                        IconButton(onClick = { viewModel.deleteCategory(cat) }) {
                            Icon(Icons.Default.Delete, contentDescription = "删除")
                        }
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SecuritySettingsPage(
    state: MainUiState,
    viewModel: MainViewModel,
    activity: FragmentActivity
) {
    val ctx = LocalContext.current
    val s = state.settings
    var customGraceText by remember(s.lockGracePeriodSeconds) {
        mutableStateOf(s.lockGracePeriodSeconds.toString())
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize().padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        item {
            Card(modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("生物识别锁（指纹 / 面容 / 系统密码）", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
                    Text(
                        "提示：底层复用 OriginOS 系统 BiometricPrompt，实际可用性取决于设备安全设置。如果您已在 OriginOS 系统“隐私与应用加密”里给 HowMuch 上锁，可关闭此开关以免重复弹窗。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    ToggleRow("启用 App 内生物识别锁", s.biometricLockEnabled) { enabled ->
                        if (enabled && !BiometricHelper.canAuthenticate(activity)) {
                            Toast.makeText(ctx, "当前设备未配置系统指纹/面容或锁屏密码", Toast.LENGTH_LONG).show()
                        } else {
                            viewModel.updateSecuritySettings(biometricEnabled = enabled)
                        }
                    }
                    ToggleRow("通知栏半屏快捷浮窗也需验证", s.quickSheetRequireAuth) {
                        viewModel.updateSecuritySettings(quickSheetRequireAuth = it)
                    }
                }
            }
        }

        item {
            Card(modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("切回前台宽限期（LockGracePeriodPolicy 接口）", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        listOf(0L to "立即", 30L to "30秒", 60L to "1分钟", 300L to "5分钟", 900L to "15分钟").forEach { (sec, label) ->
                            FilterChip(
                                selected = s.lockGracePeriodSeconds == sec,
                                onClick = { viewModel.updateSecuritySettings(graceSeconds = sec) },
                                label = { Text(label) }
                            )
                        }
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                        OutlinedTextField(
                            value = customGraceText,
                            onValueChange = { customGraceText = it.filter(Char::isDigit) },
                            label = { Text("自定义宽限期 (秒)") },
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                            modifier = Modifier.weight(1f),
                            singleLine = true
                        )
                        Button(onClick = {
                            val sec = customGraceText.toLongOrNull() ?: 60L
                            viewModel.updateSecuritySettings(graceSeconds = sec)
                            Toast.makeText(ctx, "宽限期已设为 ${sec}秒", Toast.LENGTH_SHORT).show()
                        }) { Text("保存") }
                    }
                }
            }
        }

        item {
            Card(modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("后台隐私防窥方案", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
                    Text(
                        "默认采用方案 A（切到多任务/后台时自动覆盖隐私遮罩，同时允许您在前台正常截屏）。如需禁止一切截屏与录屏，可开启下方开关。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    ToggleRow("系统级禁止截屏 (FLAG_SECURE)", s.flagSecureEnabled) {
                        viewModel.updateSecuritySettings(flagSecureEnabled = it)
                    }
                }
            }
        }
    }
}

@Composable
private fun BackupExtensionsPage(
    state: MainUiState,
    viewModel: MainViewModel,
    appLockManager: AppLockManager
) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var password by remember { mutableStateOf("") }
    var statusText by remember { mutableStateOf("") }

    var llmEnabled by remember(state.settings.llmEnabled) { mutableStateOf(state.settings.llmEnabled) }
    var llmUrl by remember(state.settings.llmBaseUrl) { mutableStateOf(state.settings.llmBaseUrl) }
    var llmKey by remember(state.settings.llmApiKey) { mutableStateOf(state.settings.llmApiKey) }
    var llmModel by remember(state.settings.llmModel) { mutableStateOf(state.settings.llmModel) }
    var llmOnlyUnknown by remember(state.settings.llmOnlyForUnknown) { mutableStateOf(state.settings.llmOnlyForUnknown) }
    var syncEndpoint by remember(state.settings.cloudSyncEndpoint) { mutableStateOf(state.settings.cloudSyncEndpoint) }

    var busy by remember { mutableStateOf(false) }
    var restoreUri by remember { mutableStateOf<android.net.Uri?>(null) }
    var managedCopy by remember { mutableStateOf<String?>(null) }
    var restoreLocal by remember { mutableStateOf(false) }
    var csvConfirm by remember { mutableStateOf(false) }
    val upgradeFile=remember { java.io.File(ctx.noBackupFilesDir,"upgrade-5.hmenc") }
    val fallback = remember { java.io.File(ctx.noBackupFilesDir, "pre-restore.hmenc") }
    fun transfer(action: suspend () -> String) {
        if (busy) return
        busy = true
        statusText = "处理中…"
        scope.launch {
            try {
                statusText = withContext(Dispatchers.IO) { action() }
            } catch (_: com.howmuch.app.domain.engine.BackupTooLarge) {
                statusText = "备份超过 32 MiB，未生成有效文件。请保留已有备份。"
            } catch (e: Exception) {
                statusText = "操作未完成，请核对权限、密码与可用空间。请保留原备份。"
            } finally {
                busy = false
            }
        }
    }
    val exportJsonLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("application/octet-stream")
    ) { uri ->
        appLockManager.setExternalFlowExempt(false)
        val key = password
        if (uri != null) transfer {
            viewModel.managedBackups.manual(key,uri)
        }
    }
    var approval by remember { mutableStateOf<Pair<String,kotlinx.coroutines.CompletableDeferred<Boolean>>?>(null) }
    approval?.let { (details,response) ->
        fun finish(ok:Boolean) { response.complete(ok); approval=null }
        AlertDialog(onDismissRequest={finish(false)},title={Text("已验明备份内容")},text={Text(details)},
            confirmButton={TextButton(onClick={finish(true)}){Text("确认整账替换")}},
            dismissButton={TextButton(onClick={finish(false)}){Text("取消")}})
    }
    val importJsonLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        appLockManager.setExternalFlowExempt(false)
        restoreUri = uri
    }
    if (restoreUri != null || restoreLocal || managedCopy != null) {
        AlertDialog(
            onDismissRequest = { restoreUri = null; restoreLocal = false; managedCopy = null },
            title = { Text("替换整个账本？") },
            text = { Text("将替换当前账目。使用输入的密码保存恢复前的本机副本，请牢记密码。设备权限与解锁设置保持不变。若已开启自动备份，恢复后的账本将按原密码和目录继续备份。") },
            confirmButton = { TextButton(enabled = !busy && password.isNotBlank(), onClick = {
                val uri = restoreUri
                val key = password
                val copy = managedCopy
                managedCopy = null
                val local = restoreLocal
                restoreLocal = false
                restoreUri = null
                transfer {
                    val data = if(copy=="upgrade-5.hmenc") upgradeFile.inputStream() else if (copy != null) viewModel.managedBackups.read(copy)
                        else if (local) fallback.inputStream()
                        else ctx.contentResolver.openInputStream(requireNotNull(uri))
                            ?: error("无法读取备份")
                    viewModel.restoreWithRollback(data,key,fallback,copy=="upgrade-5.hmenc") { summary ->
                        val response = kotlinx.coroutines.CompletableDeferred<Boolean>()
                        withContext(Dispatchers.Main) { approval=summary to response }
                        response.await()
                    }.message
                }
            }) { Text("先校验备份") } },
            dismissButton = { TextButton(onClick = { restoreUri = null; restoreLocal = false; managedCopy = null }) { Text("取消") } }
        )
    }
    val exportCsvLauncher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/csv")) { uri ->
        appLockManager.setExternalFlowExempt(false)
        if (uri != null) transfer {
            ctx.writeVerified(uri, viewModel.exportCsvText().toByteArray())
            "CSV 明细已回读校验"
        }
    }
    if (csvConfirm) AlertDialog(onDismissRequest = { csvConfirm = false },
        title = { Text("导出未加密的明细？") },
        text = { Text("CSV 包含交易和备注，无法用于恢复账本。请选择可信位置。") },
        confirmButton = { TextButton(onClick = {
            csvConfirm = false
            appLockManager.setExternalFlowExempt(true)
            exportCsvLauncher.launch("HowMuch_ledger.csv")
        }) { Text("明文导出") } },
        dismissButton = { TextButton(onClick = { csvConfirm = false }) { Text("取消") } }
    )

    LazyColumn(
        modifier = Modifier.fillMaxSize().padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        item {
            Card(modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("本地离线加密备份 & CSV 导出", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
                    OutlinedTextField(
                        value = password,
                        onValueChange = { password = it },
                        label = { Text("加密或恢复密码（必填，请另行保管）") },
                        visualTransformation = PasswordVisualTransformation(),
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(enabled = !busy && password.isNotBlank(), onClick = {
                            appLockManager.setExternalFlowExempt(true)
                            exportJsonLauncher.launch("HowMuch_backup.hmenc")
                        }) { Text("导出加密备份") }
                        OutlinedButton(enabled = !busy && password.isNotBlank(), onClick = {
                            appLockManager.setExternalFlowExempt(true)
                            importJsonLauncher.launch(arrayOf("*/*"))
                        }) { Text("恢复备份") }
                        OutlinedButton(enabled = !busy, onClick = { csvConfirm = true }) { Text("导出CSV") }
                    }
                    if(!busy && upgradeFile.exists()) {
                        TextButton(enabled=password.isNotBlank(),onClick={managedCopy=upgradeFile.name}) { Text("恢复升级前账本 · 仅限本机") }
                        Text("此副本由设备密钥保护，输入的密码用于另存当前账本。",style=MaterialTheme.typography.bodySmall)
                    }
                    if (!busy && fallback.exists()) {
                        TextButton(enabled = password.isNotBlank(), onClick = { restoreLocal = true }) {
                            Text("回到上次恢复前的副本")
                        }
                    }
                    if (statusText.isNotBlank()) {
                        Text(statusText, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
                    }
                }
            }
        }

        item {
            ManagedBackupPanel(viewModel.managedBackups, password, busy, appLockManager,
                transfer = { operation -> transfer(operation) }, restore = { managedCopy = it })
        }
        item {
            Card(modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("预留接口 1：大模型智能分类 (CategoryClassifier)", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
                    ToggleRow("启用大模型 API 辅助分类", llmEnabled) { llmEnabled = it }
                    ToggleRow("仅在本地规则无法识别（待分类）时调用", llmOnlyUnknown) { llmOnlyUnknown = it }
                    OutlinedTextField(value = llmUrl, onValueChange = { llmUrl = it }, label = { Text("OpenAI 兼容 BaseURL") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                    OutlinedTextField(value = llmModel, onValueChange = { llmModel = it }, label = { Text("模型名称") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                    OutlinedTextField(value = llmKey, onValueChange = { llmKey = it }, label = { Text("API Key（由设备密钥保护）") }, visualTransformation = PasswordVisualTransformation(), singleLine = true, modifier = Modifier.fillMaxWidth())
                    Button(onClick = {
                        viewModel.updateLlmSettings(llmEnabled, llmUrl, llmKey, llmModel, llmOnlyUnknown)
                        Toast.makeText(ctx, "LLM 分类接口配置已保存", Toast.LENGTH_SHORT).show()
                    }) { Text("保存 AI 配置（仅 HTTPS）") }
                }
            }
        }

        item {
            Card(modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("预留接口 2：云端同步接口 (SyncProvider)", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
                    Text(
                        "当前支持加密备份。保存地址不会同步账本。本地写入与目录回读校验均不代表多设备同步。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    OutlinedTextField(value = syncEndpoint, onValueChange = { syncEndpoint = it }, label = { Text("WebDAV / 自建同步地址（预留）") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                    Button(onClick = {
                        viewModel.setCloudSyncEndpoint(syncEndpoint)
                        Toast.makeText(ctx, "同步地址已保存（当前仅作记录，不会自动同步账本）", Toast.LENGTH_SHORT).show()
                    }) { Text("保存同步配置") }
                }
            }
        }
    }
}

@Composable
private fun ToggleRow(label: String, checked: Boolean, onCheckedChange: (Boolean) -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(label, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
        Switch(checked = checked, onCheckedChange = onCheckedChange)
    }
}

private fun isNotificationListenerEnabled(context: Context): Boolean {
    val flat = Settings.Secure.getString(context.contentResolver, "enabled_notification_listeners").orEmpty()
    val cn = ComponentName(context, HowMuchNotificationListenerService::class.java)
    return flat.contains(cn.flattenToString()) || flat.contains(cn.flattenToShortString())
}

private fun isAccessibilityServiceEnabled(context: Context): Boolean {
    val enabled = Settings.Secure.getString(context.contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES).orEmpty()
    val cn = ComponentName(context, PaymentAccessibilityService::class.java)
    return enabled.contains(cn.flattenToString()) || enabled.contains(cn.flattenToShortString())
}

private fun isAccessibilityActuallyRunning(context: Context): Boolean {
    return runCatching {
        val am = context.getSystemService(Context.ACCESSIBILITY_SERVICE) as AccessibilityManager
        val running = am.getEnabledAccessibilityServiceList(AccessibilityServiceInfo.FEEDBACK_ALL_MASK)
        running.any { info ->
            val si = info.resolveInfo?.serviceInfo ?: return@any false
            si.packageName == context.packageName && si.name == PaymentAccessibilityService::class.java.name
        }
    }.getOrDefault(false)
}

