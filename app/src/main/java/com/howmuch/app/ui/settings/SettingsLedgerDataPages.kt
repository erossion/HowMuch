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
import androidx.compose.runtime.collectAsState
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

@Composable
internal fun BillImportPage(viewModel: MainViewModel, appLockManager: AppLockManager) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val state by viewModel.uiState.collectAsState()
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
                    val hide = state.hideAmounts
                    Text("${rows.first().account?.name} · 基准 ${AmountFormatter.formatDateTimeShort(cutoff.occurredAt)}")
                    Text("本组净变动 ${com.howmuch.app.ui.theme.maskMoney(AmountFormatter.formatCentsPlain(net), hide)}，若已覆盖则余额不变，差额由 ${com.howmuch.app.ui.theme.maskMoney(AmountFormatter.formatCentsPlain(gap), hide)} 变为 ${com.howmuch.app.ui.theme.maskMoney(AmountFormatter.formatCentsPlain(gap-net), hide)}")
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
                        Text(com.howmuch.app.ui.theme.maskMoney(AmountFormatter.formatSigned(row.amountCents, row.type), state.hideAmounts), fontWeight = FontWeight.Bold)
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
        val hide = state.hideAmounts
        AlertDialog(onDismissRequest = { repair = null },
            title = { Text("修复预览 · ${plan.changes.size} 条") },
            text = {
                LazyColumn {
                    items(plan.impacts) { Text(com.howmuch.app.ui.theme.maskEmbeddedMoney(it, hide), fontWeight = FontWeight.Bold) }
                    items(plan.protected) { Text(com.howmuch.app.ui.theme.maskEmbeddedMoney(it, hide), color=MaterialTheme.colorScheme.error) }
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
                        Text(com.howmuch.app.ui.theme.maskMoney(AmountFormatter.formatSigned(c.before.baseAmountCents,c.before.type), hide) + " → " +
                            com.howmuch.app.ui.theme.maskMoney(AmountFormatter.formatSigned(c.after.baseAmountCents,c.after.type), hide))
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
internal fun CategoryTagPage(state: MainUiState, viewModel: MainViewModel) {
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
internal fun SecuritySettingsPage(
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
internal fun BackupExtensionsPage(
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
    val upgrades=remember { listOf(6,5).map { java.io.File(ctx.noBackupFilesDir,"upgrade-$it.hmenc") }.associateBy { it.name } }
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
            text = { Text("将替换所有年份的全部账目。使用输入的密码保存恢复前的本机副本，请牢记密码。设备权限与解锁设置保持不变。若已开启自动备份，恢复后的账本将按原密码和目录继续备份。") },
            confirmButton = { TextButton(enabled = !busy && password.isNotBlank(), onClick = {
                val uri = restoreUri
                val key = password
                val copy = managedCopy
                managedCopy = null
                val local = restoreLocal
                restoreLocal = false
                restoreUri = null
                transfer {
                    val protection=copy?.let(upgrades::get)
                    val data = if(protection!=null) protection.inputStream() else if (copy != null) viewModel.managedBackups.read(copy)
                        else if (local) fallback.inputStream()
                        else ctx.contentResolver.openInputStream(requireNotNull(uri))
                            ?: error("无法读取备份")
                    viewModel.restoreWithRollback(data,key,fallback,protection?.nameWithoutExtension?.removePrefix("upgrade-")?.toInt()) { summary ->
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
                    for((_,upgradeFile) in upgrades) if(!busy && upgradeFile.isFile) {
                        TextButton(enabled=password.isNotBlank(),onClick={managedCopy=upgradeFile.name}) { Text("恢复升级前账本 v${upgradeFile.nameWithoutExtension.substringAfter("-")} · 仅限本机") }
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
