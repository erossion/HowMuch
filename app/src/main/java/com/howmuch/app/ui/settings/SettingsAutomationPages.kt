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


@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun NotificationSettingsPage(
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
internal fun PermissionHealthPage(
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
                            "· 当前通知模式为「${state.settings.notificationMode.label}」：智能混合模式下默认单笔支出 ≥ ${com.howmuch.app.ui.theme.maskMoney("¥${state.settings.hybridExpenseThresholdCents / 100}", state.hideAmounts)} 才即时提醒，小额会静默进入「流水」页。",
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
internal fun RuleSandboxPage(state: MainUiState, viewModel: MainViewModel) {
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
                        Text(
                            if (state.hideAmounts) "金额已隐藏 · 关闭隐藏开关后查看原始通知" else "${ev.rawTitle}  ${ev.rawContent}".trim(),
                            style = MaterialTheme.typography.bodySmall,
                            maxLines = 4
                        )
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
                                    val hide = state.hideAmounts
                                    Text("方向：${parsed.direction.label} | 金额：${com.howmuch.app.ui.theme.maskMoney(AmountFormatter.formatSigned(parsed.baseAmountCents, parsed.direction, parsed.originalAmountCents, parsed.originalCurrency), hide)}")
                                    Text("商户：${parsed.merchant ?: "无"} | 尾号：${parsed.cardLast4 ?: "无"} | 余额：${parsed.reportedBalanceCents?.let { com.howmuch.app.ui.theme.maskMoney(AmountFormatter.formatCentsPlain(it), hide) } ?: "无"}")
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
