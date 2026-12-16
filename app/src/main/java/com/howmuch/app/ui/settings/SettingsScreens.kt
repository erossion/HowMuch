package com.howmuch.app.ui.settings

import android.Manifest
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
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
import androidx.compose.foundation.layout.padding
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
import com.howmuch.app.data.local.entity.ParseRuleEntity
import com.howmuch.app.domain.engine.ReconciliationPreview
import com.howmuch.app.domain.engine.RuleTestResult
import com.howmuch.app.domain.model.AmountFormatter
import com.howmuch.app.domain.model.DataSource
import com.howmuch.app.domain.model.NotificationMode
import com.howmuch.app.domain.model.TransactionType
import com.howmuch.app.service.HowMuchNotificationListenerService
import com.howmuch.app.service.PaymentAccessibilityService
import com.howmuch.app.ui.MainUiState
import com.howmuch.app.ui.MainViewModel
import com.howmuch.app.ui.security.AppLockManager
import com.howmuch.app.ui.security.BiometricHelper
import com.howmuch.app.ui.theme.HowMuchColors
import kotlinx.coroutines.launch
import kotlin.math.roundToLong

enum class SettingsSubPage(val title: String) {
    HUB("设置与运维中心"),
    NOTIFICATIONS("通知聚合与降噪设置"),
    PERMISSIONS("OriginOS 7 权限与保活体检"),
    RULE_SANDBOX("规则测试沙盒与原始日志"),
    BILL_IMPORT("微信/支付宝账单导入对账"),
    CATEGORIES_TAGS("收支分类与自定义标签"),
    SECURITY("生物识别锁与隐私防窥"),
    BACKUP_EXTENSIONS("本地加密备份与 AI/同步扩展接口")
}

@Composable
fun SettingsFlowHost(
    state: MainUiState,
    viewModel: MainViewModel,
    appLockManager: AppLockManager,
    activity: FragmentActivity,
    onCloseSettings: () -> Unit
) {
    var currentPage by remember { mutableStateOf(SettingsSubPage.HUB) }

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
            SettingsSubPage.HUB -> SettingsHubList(state) { currentPage = it }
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
private fun SettingsHubList(state: MainUiState, onNavigate: (SettingsSubPage) -> Unit) {
    val entries = listOf(
        Triple(SettingsSubPage.NOTIFICATIONS, Icons.Default.Notifications, "当前模式：${state.settings.notificationMode.label}"),
        Triple(SettingsSubPage.PERMISSIONS, Icons.Default.HealthAndSafety, "通知监听 / 短信 / 白名单无障碍 / 电池白名单"),
        Triple(SettingsSubPage.RULE_SANDBOX, Icons.Default.Rule, "测试工行/招行文案、添加新银行正则、查看原始日志"),
        Triple(SettingsSubPage.BILL_IMPORT, Icons.Default.FileUpload, "导入微信(.xlsx/.csv)与支付宝(.csv)账单对账补漏"),
        Triple(SettingsSubPage.CATEGORIES_TAGS, Icons.Default.Category, "分别管理支出/收入分类、标签与自动旅行标签"),
        Triple(SettingsSubPage.SECURITY, Icons.Default.Lock, "生物解锁(${if (state.settings.biometricLockEnabled) "开" else "关"}) · 宽限期 ${state.settings.lockGracePeriodSeconds}s · 防截屏"),
        Triple(SettingsSubPage.BACKUP_EXTENSIONS, Icons.Default.Backup, "AES加密备份恢复 · CSV导出 · LLM/云同步扩展接口")
    )

    LazyColumn(
        modifier = Modifier.fillMaxSize().padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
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

    LazyColumn(
        modifier = Modifier.fillMaxSize().padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        item {
            Card(modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("实时服务连接诊断", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
                    Text(
                        text = "通知监听实时连接：${if (diag.notificationListenerConnected) "已连接 ✓" else "未连接（若系统已授权请点下方重新绑定）"}",
                        style = MaterialTheme.typography.bodySmall,
                        color = if (diag.notificationListenerConnected) HowMuchColors.IncomeLight else HowMuchColors.WarningAmber
                    )
                    Text(
                        text = "无障碍服务实时连接：${if (diag.accessibilityConnected) "已连接 ✓" else "未连接（可选）"}",
                        style = MaterialTheme.typography.bodySmall,
                        color = if (diag.accessibilityConnected) HowMuchColors.IncomeLight else MaterialTheme.colorScheme.onSurfaceVariant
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
                            Toast.makeText(ctx, "已请求系统重新绑定通知监听服务", Toast.LENGTH_SHORT).show()
                        }) { Text("重新绑定通知监听") }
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
                desc = "读取工商银行、招商银行、云闪付、支付宝、微信和短信通知，并支持清理原通知。",
                granted = notifListenerGranted,
                buttonText = "前往授权"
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
                    add(Manifest.permission.READ_SMS)
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                        add(Manifest.permission.POST_NOTIFICATIONS)
                    }
                }.toTypedArray()
                runtimePermLauncher.launch(perms)
            }
        }
        item {
            PermissionStatusCard(
                title = "3. 无障碍补盲（严格锁定微信/支付宝/云闪付）",
                desc = "系统级白名单永不触碰工行/招行界面；仅在支付成功页节点采样一次，极低功耗。",
                granted = a11yGranted,
                buttonText = "打开无障碍设置"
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
                desc = "允许 HowMuch 在后台稳定接收银行通知并准点发送周期汇总。",
                granted = batteryIgnored,
                buttonText = "加入白名单"
            ) {
                appLockManager.setExternalFlowExempt(true)
                val intent = Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS).apply {
                    data = Uri.parse("package:${ctx.packageName}")
                }
                runCatching { ctx.startActivity(intent) }.onFailure {
                    ctx.startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
                }
            }
        }
        item {
            Card(modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("iQOO 15 / OriginOS 7 排查与保活提示", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
                    Text(
                        "· 若侧载安装后授权开关变灰或已授权仍“未连接”：点上方「应用信息 → 右上角⋮ → 允许受限设置」，再重新开关一次通知使用权\n" +
                            "· 当前通知模式为「${state.settings.notificationMode.label}」：智能混合模式下默认单笔支出 ≥ ¥${state.settings.hybridExpenseThresholdCents / 100} 才即时提醒，小额会先静默记账（建议先切为「单笔合并」测试即时弹窗）\n" +
                            "· 在「i管家 → 应用管理 → 权限管理 → 自启动」中允许 HowMuch 自启动\n" +
                            "· 在「设置 → 电池 → 后台耗电管理」中设为「允许后台高耗电」\n" +
                            "· 请确认工商银行、招商银行 App 内已开启“动账推送”，微信通知设置需开启“通知显示消息详情”",
                        style = MaterialTheme.typography.bodySmall
                    )
                    ToggleRow("启用轻量常驻保活前台通知（可选）", state.settings.keepAliveServiceEnabled) {
                        viewModel.toggleKeepAlive(ctx, it)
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
    var content by remember { mutableStateOf("您账户8888于12月16日消费人民币18.00元，商户：财付通-瑞幸咖啡，当前余额12345.67元。") }
    var testResult by remember { mutableStateOf<RuleTestResult?>(null) }
    var simStatus by remember { mutableStateOf<String?>(null) }
    var showAddRule by remember { mutableStateOf(false) }

    LazyColumn(
        modifier = Modifier.fillMaxSize().padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        item {
            Card(modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("规则测试沙盒（粘贴任意短信或通知实时验证）", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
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
                        OutlinedButton(onClick = {
                            viewModel.simulateIncomingEvent(pkg, title, content) { msg ->
                                simStatus = msg
                                Toast.makeText(ctx, msg, Toast.LENGTH_SHORT).show()
                            }
                        }) { Text("模拟入账测试") }
                        OutlinedButton(onClick = { showAddRule = true }) {
                            Icon(Icons.Default.Add, null)
                            Spacer(Modifier.width(4.dp))
                            Text("新增自定义规则")
                        }
                    }
                    simStatus?.let { msg ->
                        Text(msg, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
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

        item {
            Card(modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    ToggleRow("全量抓包诊断模式（临时记录所有 App 通知用于排查）", state.settings.debugCaptureAllNotifications) {
                        viewModel.setDebugCaptureAllNotifications(it)
                    }
                    Text(
                        "开启后可短暂接收一条银行/微信通知，下方日志会直接显示它的真实包名和完整原文，排查完可关闭。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }

        item {
            Text("最近原始事件审计日志 (${state.rawEvents.size})", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
        }
        items(state.rawEvents.take(30), key = { it.id }) { ev ->
            Card(modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(10.dp)) {
                    Text(
                        "${ev.source.displayName} [${ev.packageName}] · ${AmountFormatter.formatDateTimeShort(ev.occurredAt)} · ${ev.ignoreReason ?: (ev.parsedDirection?.label ?: "已记录")}",
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.Bold
                    )
                    Text("${ev.rawTitle} ${ev.rawContent}".trim(), style = MaterialTheme.typography.bodySmall, maxLines = 3)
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
    var statusMsg by remember { mutableStateOf("支持微信导出的 .xlsx / .csv 账单，以及支付宝导出的 .csv 账单（自动识别 UTF-8 与 GBK 编码）") }

    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        appLockManager.setExternalFlowExempt(false)
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            runCatching {
                val bytes = ctx.contentResolver.openInputStream(uri)?.use { it.readBytes() }
                    ?: error("无法读取文件")
                val name = uri.lastPathSegment.orEmpty().lowercase()
                val isXlsx = name.endsWith(".xlsx") || (bytes.size >= 2 && bytes[0] == 0x50.toByte() && bytes[1] == 0x4B.toByte())
                val res = viewModel.previewBillImport(bytes, isXlsx)
                preview = res
                statusMsg = "解析完成：已核对匹配 ${res.matched.size} 笔，发现漏记 ${res.missing.size} 笔"
            }.onFailure {
                statusMsg = "导入失败：${it.message}"
            }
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
                    Button(onClick = {
                        appLockManager.setExternalFlowExempt(true)
                        picker.launch(arrayOf("*/*"))
                    }) {
                        Icon(Icons.Default.FileUpload, null)
                        Spacer(Modifier.width(6.dp))
                        Text("选择账单文件 (.csv / .xlsx)")
                    }
                }
            }
        }

        preview?.let { p ->
            item {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("差异对账预览（漏记 ${p.missing.size} 笔）", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
                    Button(
                        enabled = p.matched.isNotEmpty() || p.missing.isNotEmpty(),
                        onClick = {
                            scope.launch {
                                val (rec, imp) = viewModel.applyBillImport(p)
                                statusMsg = "对账完成：核对更新 $rec 笔，一键补录 $imp 笔漏记流水！"
                                preview = null
                            }
                        }
                    ) { Text("确认核对并补录") }
                }
            }
            items(p.missing.take(50)) { row ->
                Card(modifier = Modifier.fillMaxWidth()) {
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(12.dp),
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text("[${row.type.label}] ${row.merchant}", fontWeight = FontWeight.SemiBold)
                            Text("${AmountFormatter.formatDateTimeShort(row.occurredAt)} · ${row.paymentMethod}", style = MaterialTheme.typography.bodySmall)
                        }
                        Text(AmountFormatter.formatSigned(row.amountCents, row.type), fontWeight = FontWeight.Bold)
                    }
                }
            }
        }
    }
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
                        "提示：底层复用 OriginOS 系统级 BiometricPrompt，与系统完全兼容。如果您已在 OriginOS 系统“隐私与应用加密”里给 HowMuch 上锁，可关闭此开关以免重复弹窗。",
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

    val exportJsonLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("application/octet-stream")
    ) { uri ->
        appLockManager.setExternalFlowExempt(false)
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            val bytes = viewModel.exportEncryptedBackup(password.takeIf { it.isNotBlank() })
            ctx.contentResolver.openOutputStream(uri)?.use { it.write(bytes) }
            statusText = "已导出备份文件 (${bytes.size} bytes)"
        }
    }

    val importJsonLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        appLockManager.setExternalFlowExempt(false)
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            val bytes = ctx.contentResolver.openInputStream(uri)?.use { it.readBytes() } ?: return@launch
            val res = viewModel.importEncryptedBackup(bytes, password.takeIf { it.isNotBlank() })
            statusText = res.message
        }
    }

    val exportCsvLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("text/csv")
    ) { uri ->
        appLockManager.setExternalFlowExempt(false)
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            val csv = viewModel.exportCsvText()
            ctx.contentResolver.openOutputStream(uri)?.use { it.write(csv.toByteArray(Charsets.UTF_8)) }
            statusText = "CSV 明细导出成功"
        }
    }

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
                        label = { Text("AES-256 加密/解密密码（留空则导出明文 JSON）") },
                        visualTransformation = PasswordVisualTransformation(),
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(onClick = {
                            appLockManager.setExternalFlowExempt(true)
                            exportJsonLauncher.launch("HowMuch_backup.hmenc")
                        }) { Text("导出加密备份") }
                        OutlinedButton(onClick = {
                            appLockManager.setExternalFlowExempt(true)
                            importJsonLauncher.launch(arrayOf("*/*"))
                        }) { Text("恢复备份") }
                        OutlinedButton(onClick = {
                            appLockManager.setExternalFlowExempt(true)
                            exportCsvLauncher.launch("HowMuch_ledger.csv")
                        }) { Text("导出CSV") }
                    }
                    if (statusText.isNotBlank()) {
                        Text(statusText, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
                    }
                }
            }
        }

        item {
            Card(modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("预留接口 1：大模型智能分类 (CategoryClassifier)", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
                    ToggleRow("启用大模型 API 辅助分类", llmEnabled) { llmEnabled = it }
                    ToggleRow("仅在本地规则无法识别（待分类）时调用", llmOnlyUnknown) { llmOnlyUnknown = it }
                    OutlinedTextField(value = llmUrl, onValueChange = { llmUrl = it }, label = { Text("OpenAI 兼容 BaseURL") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                    OutlinedTextField(value = llmModel, onValueChange = { llmModel = it }, label = { Text("模型名称") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                    OutlinedTextField(value = llmKey, onValueChange = { llmKey = it }, label = { Text("API Key（本地安全保存）") }, visualTransformation = PasswordVisualTransformation(), singleLine = true, modifier = Modifier.fillMaxWidth())
                    Button(onClick = {
                        viewModel.updateLlmSettings(llmEnabled, llmUrl, llmKey, llmModel, llmOnlyUnknown)
                        Toast.makeText(ctx, "LLM 分类接口配置已保存", Toast.LENGTH_SHORT).show()
                    }) { Text("保存 AI 接口配置") }
                }
            }
        }

        item {
            Card(modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("预留接口 2：云端同步接口 (SyncProvider)", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
                    Text(
                        "全表已内置 syncId(UUID) / updatedAt / deletedAt(软删除) / syncVersion 字段，随时可接入 WebDAV 或私有同步服务。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    OutlinedTextField(value = syncEndpoint, onValueChange = { syncEndpoint = it }, label = { Text("WebDAV / 自建同步地址（预留）") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                    Button(onClick = {
                        viewModel.setCloudSyncEndpoint(syncEndpoint)
                        Toast.makeText(ctx, "同步配置已记录（当前仍为纯本地离线运行）", Toast.LENGTH_SHORT).show()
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
