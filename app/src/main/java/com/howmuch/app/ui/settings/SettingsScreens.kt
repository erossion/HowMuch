package com.howmuch.app.ui.settings

import android.accessibilityservice.AccessibilityServiceInfo
import android.content.ComponentName
import android.content.Context
import android.provider.Settings
import android.view.accessibility.AccessibilityManager
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Backup
import androidx.compose.material.icons.rounded.CalendarMonth
import androidx.compose.material.icons.rounded.Category
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.FileUpload
import androidx.compose.material.icons.rounded.HealthAndSafety
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.Notifications
import androidx.compose.material.icons.rounded.Rule
import androidx.compose.material.icons.rounded.Undo
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.fragment.app.FragmentActivity
import com.howmuch.app.domain.engine.LedgerPeriod
import com.howmuch.app.service.HowMuchNotificationListenerService
import com.howmuch.app.service.PaymentAccessibilityService
import com.howmuch.app.ui.MainUiState
import com.howmuch.app.ui.MainViewModel
import com.howmuch.app.ui.security.AppLockManager

enum class SettingsSubPage(val title: String) {
    HUB("设置"),
    NOTIFICATIONS("通知聚合与降噪设置"),
    PERMISSIONS("OriginOS 7 权限与保活体检"),
    MERCHANT_RULES("商户分类规则"),
    RULE_SANDBOX("通知收件箱与规则测试"),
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
    onOpenUndoCenter: () -> Unit = {},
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
                Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "返回")
            }
            Text(
                text = currentPage.title,
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.Bold
            )
        }
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f))

        when (currentPage) {
            SettingsSubPage.HUB -> SettingsHubList(
                state = state,
                viewModel = viewModel,
                onOpenUndoCenter = onOpenUndoCenter,
                onNavigate = { currentPage = it }
            )
            SettingsSubPage.NOTIFICATIONS -> NotificationSettingsPage(state, viewModel, appLockManager)
            SettingsSubPage.PERMISSIONS -> PermissionHealthPage(state, viewModel, appLockManager)
            SettingsSubPage.MERCHANT_RULES -> com.howmuch.app.ui.MerchantTools(state,viewModel,true)
            SettingsSubPage.RULE_SANDBOX -> RuleSandboxPage(state, viewModel)
            SettingsSubPage.BILL_IMPORT -> BillImportPage(viewModel, appLockManager)
            SettingsSubPage.CATEGORIES_TAGS -> CategoryTagPage(state, viewModel)
            SettingsSubPage.SECURITY -> SecuritySettingsPage(state, viewModel, activity)
            SettingsSubPage.BACKUP_EXTENSIONS -> BackupExtensionsPage(state, viewModel, appLockManager)
        }
    }
}

private data class SettingsHubRow(
    val title: String,
    val subtitle: String,
    val icon: ImageVector,
    val onClick: () -> Unit
)

@Composable
private fun SettingsHubList(
    state: MainUiState,
    viewModel: MainViewModel,
    onOpenUndoCenter: () -> Unit,
    onNavigate: (SettingsSubPage) -> Unit
) {
    var showDefaultPeriodDialog by remember { mutableStateOf(false) }
    val periods = LedgerPeriod.entries.filter { it.name != "CUSTOM" }
    val selectedPeriod = periods.find { it.name == state.settings.ledgerDefault } ?: periods.first()

    val automationRows = listOf(
        SettingsHubRow(
            title = SettingsSubPage.NOTIFICATIONS.title,
            subtitle = "当前模式：${state.settings.notificationMode.label} · 静默/周期汇总/智能混合在此切换",
            icon = Icons.Rounded.Notifications,
            onClick = { onNavigate(SettingsSubPage.NOTIFICATIONS) }
        ),
        SettingsHubRow(
            title = SettingsSubPage.PERMISSIONS.title,
            subtitle = if (state.diagnostics.notificationListenerConnected) {
                "通知监听已连接 · 短信 / 无障碍 / 电池白名单检查"
            } else {
                "通知监听未连接 · 点击排查并尝试重新绑定"
            },
            icon = Icons.Rounded.HealthAndSafety,
            onClick = { onNavigate(SettingsSubPage.PERMISSIONS) }
        ),
        SettingsHubRow(
            title = SettingsSubPage.MERCHANT_RULES.title,
            subtitle = "编辑分类、停用规则与回溯待分类流水",
            icon = Icons.Rounded.Rule,
            onClick = { onNavigate(SettingsSubPage.MERCHANT_RULES) }
        ),
        SettingsHubRow(
            title = SettingsSubPage.RULE_SANDBOX.title,
            subtitle = "收件箱 (${state.rawEvents.size}) · 一键转记账 · 正则测试",
            icon = Icons.Rounded.Rule,
            onClick = { onNavigate(SettingsSubPage.RULE_SANDBOX) }
        )
    )

    val ledgerRows = listOf(
        SettingsHubRow(
            title = SettingsSubPage.BILL_IMPORT.title,
            subtitle = "微信/支付宝 (.xlsx/.csv/.zip) · 工行/招行 (.xlsx/.csv/.pdf)",
            icon = Icons.Rounded.FileUpload,
            onClick = { onNavigate(SettingsSubPage.BILL_IMPORT) }
        ),
        SettingsHubRow(
            title = SettingsSubPage.CATEGORIES_TAGS.title,
            subtitle = "管理支出/收入分类、标签与自动旅行标签",
            icon = Icons.Rounded.Category,
            onClick = { onNavigate(SettingsSubPage.CATEGORIES_TAGS) }
        ),
        SettingsHubRow(
            title = "流水默认时间范围",
            subtitle = "当前默认：${selectedPeriod.label}",
            icon = Icons.Rounded.CalendarMonth,
            onClick = { showDefaultPeriodDialog = true }
        )
    )

    val securityDataRows = listOf(
        SettingsHubRow(
            title = SettingsSubPage.SECURITY.title,
            subtitle = "生物解锁 (${if (state.settings.biometricLockEnabled) "开" else "关"}) · 宽限期 ${state.settings.lockGracePeriodSeconds}s · 防截屏",
            icon = Icons.Rounded.Lock,
            onClick = { onNavigate(SettingsSubPage.SECURITY) }
        ),
        SettingsHubRow(
            title = "最近操作与撤回",
            subtitle = "统一查看单次撤回、批量改时恢复与历史修复撤回",
            icon = Icons.Rounded.Undo,
            onClick = onOpenUndoCenter
        ),
        SettingsHubRow(
            title = SettingsSubPage.BACKUP_EXTENSIONS.title,
            subtitle = "自动加密备份 · 整账恢复 · 存储管理 · CSV 导出 · AI 接口",
            icon = Icons.Rounded.Backup,
            onClick = { onNavigate(SettingsSubPage.BACKUP_EXTENSIONS) }
        )
    )

    LazyColumn(
        modifier = Modifier.fillMaxSize().padding(horizontal = 16.dp, vertical = 12.dp)
    ) {
        settingsGroupItems("自动记账", automationRows)
        item { Spacer(Modifier.height(14.dp)) }
        settingsGroupItems("账本与对账", ledgerRows)
        item { Spacer(Modifier.height(14.dp)) }
        settingsGroupItems("安全与数据", securityDataRows)
        item { Spacer(Modifier.height(20.dp)) }
    }

    if (showDefaultPeriodDialog) {
        AlertDialog(
            onDismissRequest = { showDefaultPeriodDialog = false },
            title = { Text("流水默认时间范围") },
            text = {
                LazyColumn {
                    items(periods) { period ->
                        TextButton(onClick = {
                            viewModel.setLedgerDefault(period.name)
                            showDefaultPeriodDialog = false
                        }) {
                            Text((if (period == selectedPeriod) "✓ " else "") + period.label)
                        }
                    }
                }
            },
            confirmButton = { TextButton(onClick = { showDefaultPeriodDialog = false }) { Text("关闭") } }
        )
    }
}

private fun androidx.compose.foundation.lazy.LazyListScope.settingsGroupItems(
    groupTitle: String,
    rows: List<SettingsHubRow>
) {
    item {
        Text(
            text = groupTitle,
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.primary,
            modifier = Modifier.padding(horizontal = 4.dp, vertical = 6.dp)
        )
    }
    rows.forEachIndexed { idx, row ->
        item(key = "${groupTitle}_${row.title}") {
            val topRadius = if (idx == 0) 20.dp else 0.dp
            val bottomRadius = if (idx == rows.lastIndex) 20.dp else 0.dp
            Surface(
                shape = RoundedCornerShape(
                    topStart = topRadius,
                    topEnd = topRadius,
                    bottomStart = bottomRadius,
                    bottomEnd = bottomRadius
                ),
                color = MaterialTheme.colorScheme.surfaceContainerLow,
                modifier = Modifier.fillMaxWidth()
            ) {
                Column {
                    if (idx > 0) {
                        HorizontalDivider(
                            modifier = Modifier.padding(start = 52.dp, end = 14.dp),
                            color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f)
                        )
                    }
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable(onClick = row.onClick)
                            .padding(horizontal = 14.dp, vertical = 13.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(row.icon, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                        Spacer(Modifier.width(12.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(row.title, style = MaterialTheme.typography.titleSmall)
                            Text(
                                row.subtitle,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Icon(
                            Icons.Rounded.ChevronRight,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }
        }
    }
}

@Composable
internal fun ToggleRow(label: String, checked: Boolean, onCheckedChange: (Boolean) -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(label, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
        Switch(checked = checked, onCheckedChange = onCheckedChange)
    }
}

internal fun isNotificationListenerEnabled(context: Context): Boolean {
    val flat = Settings.Secure.getString(context.contentResolver, "enabled_notification_listeners").orEmpty()
    val cn = ComponentName(context, HowMuchNotificationListenerService::class.java)
    return flat.contains(cn.flattenToString()) || flat.contains(cn.flattenToShortString())
}

internal fun isAccessibilityServiceEnabled(context: Context): Boolean {
    val enabled = Settings.Secure.getString(context.contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES).orEmpty()
    val cn = ComponentName(context, PaymentAccessibilityService::class.java)
    return enabled.contains(cn.flattenToString()) || enabled.contains(cn.flattenToShortString())
}

internal fun isAccessibilityActuallyRunning(context: Context): Boolean {
    return runCatching {
        val am = context.getSystemService(Context.ACCESSIBILITY_SERVICE) as AccessibilityManager
        val running = am.getEnabledAccessibilityServiceList(AccessibilityServiceInfo.FEEDBACK_ALL_MASK)
        running.any { info ->
            val si = info.resolveInfo?.serviceInfo ?: return@any false
            si.packageName == context.packageName && si.name == PaymentAccessibilityService::class.java.name
        }
    }.getOrDefault(false)
}
