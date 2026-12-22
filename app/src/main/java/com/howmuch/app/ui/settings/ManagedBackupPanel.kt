package com.howmuch.app.ui.settings

import android.text.format.Formatter
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import com.howmuch.app.service.BackupInfo
import com.howmuch.app.service.ManagedBackups
import com.howmuch.app.ui.security.AppLockManager
import java.text.SimpleDateFormat
import java.util.*

@Composable
internal fun ManagedBackupPanel(
    backups: ManagedBackups, password: String, busy: Boolean, lock: AppLockManager,
    transfer: (suspend () -> String) -> Unit, restore: (String) -> Unit
) {
    val ctx = LocalContext.current
    fun size(bytes: Long) = Formatter.formatShortFileSize(ctx, bytes)
    fun date(time: Long) = if (time == 0L) "尚无成功记录" else
        SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.getDefault()).format(Date(time))
    var refresh by remember { mutableIntStateOf(0) }
    var info by remember { mutableStateOf<BackupInfo?>(null) }
    var setup by remember { mutableStateOf(false) }
    var external by remember { mutableStateOf(false) }
    var confirm by remember { mutableStateOf("") }
    var showHistory by remember { mutableStateOf(false) }
    var remove by remember { mutableStateOf<java.io.File?>(null) }
    remove?.let { file ->
        AlertDialog(onDismissRequest={remove=null},title={Text("删除这份旧的恢复保护副本？")},
            text={Text("${date(file.lastModified())} · ${size(file.length())}，删除后无法找回。保留当前账本和最近一次保护副本。")},
            confirmButton={TextButton(onClick={remove=null;transfer { backups.discardProtection(file.name) }}){Text("删除该副本")}},
            dismissButton={TextButton(onClick={remove=null}){Text("取消")}})
    }
    var clean by remember { mutableStateOf(false) }
    var readError by remember { mutableStateOf(false) }
    LaunchedEffect(refresh, busy) {
        if (!busy) {
            try {
                info = backups.info()
                readError = false
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                readError = true
            }
        }
    }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { directory ->
        lock.setExternalFlowExempt(false)
        val key = password
        if (directory != null && key.isNotBlank()) transfer { backups.enable(key, directory) }
    }
    if (setup) AlertDialog(
        onDismissRequest = { setup = false; confirm = "" },
        title = { Text(if (external) "备份到本机和所选目录" else "每天在本机备份") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("立即创建首份，以后由系统每天调度。每处保留最近 7 份，校验成功后才清理旧副本。")
                Text("密码由本机密钥加密保存。请另行保管密码。卸载会清除本机副本。")
                if (external) Text("请选专用目录。文件服务可读回副本，网盘实际上传进度请在服务内确认。")
                OutlinedTextField(confirm, { confirm = it }, label = { Text("再次输入上方备份密码") },
                    singleLine = true, visualTransformation = PasswordVisualTransformation())
            }
        },
        confirmButton = {
            TextButton(enabled = !busy && password.isNotBlank() && password == confirm, onClick = {
                val key = password
                setup = false
                confirm = ""
                if (external) {
                    lock.setExternalFlowExempt(true)
                    try { picker.launch(null) } catch (_: android.content.ActivityNotFoundException) {
                        lock.setExternalFlowExempt(false)
                        transfer { "没有可用的目录选择器" }
                    }
                } else transfer { backups.enable(key, null) }
            }) { Text(if (external) "选择目录" else "启用并备份") }
        },
        dismissButton = { TextButton(onClick = { setup = false; confirm = "" }) { Text("取消") } }
    )
    if (clean) AlertDialog(onDismissRequest = { clean = false },
        title = { Text("清理过期导入缓存？") },
        text = { Text("只清理超过 24 小时的账单导入临时文件及空目录。保留正式流水、账单原件和所有备份。") },
        confirmButton = { TextButton(onClick = { clean = false; transfer { backups.cleanImports() } }) { Text("清理") } },
        dismissButton = { TextButton(onClick = { clean = false }) { Text("取消") } })
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text("自动加密备份", Modifier.weight(1f), fontWeight = FontWeight.Bold)
                TextButton(enabled = !busy, onClick = { refresh++ }) { Text("刷新") }
            }
            if (readError) Text("无法读取备份状态，请刷新", color = MaterialTheme.colorScheme.error)
            info?.let { state ->
                val mode = when {
                    !state.enabled -> "未启用"
                    state.external -> "每日 · 本机和所选目录"
                    else -> "每日 · 仅本机"
                }
                Text(mode, color = MaterialTheme.colorScheme.primary)
                Text("最近本机校验（本机已保存）  ${date(state.lastLocal)}", style = MaterialTheme.typography.bodySmall)
                if (state.external) Text("外部目录已回读校验  ${date(state.lastExternal)}（网盘实际上传进度请在文件服务中确认）", style = MaterialTheme.typography.bodySmall)
                Text("当前未启用多设备同步", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                if (state.changed && state.enabled) Text("有尚未备份的账本变更")
                if (!state.health.healthy) {
                    var confirmReset by remember(state.health.brokenPlanLinks) { mutableStateOf(false) }
                    if (confirmReset) {
                        val ids = state.health.brokenPlanLinks.map { it.planId }.toSet()
                        AlertDialog(
                            onDismissRequest = { confirmReset = false },
                            title = { Text("确认重置损坏的计划关联？") },
                            text = {
                                Text("将重置以上 ${ids.size} 条损坏的计划关联，不会修改任何流水或账户余额；单次计划将恢复待核对，已推进的循环历史期将标为已跳过。")
                            },
                            confirmButton = {
                                TextButton(
                                    enabled = !busy,
                                    onClick = {
                                        confirmReset = false
                                        transfer { backups.resetBrokenPlanLinks(ids) }
                                    }
                                ) { Text("确认重置") }
                            },
                            dismissButton = {
                                TextButton(onClick = { confirmReset = false }) { Text("取消") }
                            }
                        )
                    }
                    Surface(
                        color = MaterialTheme.colorScheme.errorContainer,
                        shape = androidx.compose.foundation.shape.RoundedCornerShape(12.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Text(
                                "账本完整性异常 · 已暂停常规备份（保留健康旧档）",
                                style = MaterialTheme.typography.titleSmall,
                                color = MaterialTheme.colorScheme.onErrorContainer,
                                fontWeight = FontWeight.Bold
                            )
                            state.health.brokenPlanLinks.forEach { broken ->
                                val periodLabel = broken.periodIndex?.let { " · 第 ${it + 1} 期" }.orEmpty()
                                Text(
                                    "${broken.planTitle}$periodLabel：${broken.reason}",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onErrorContainer
                                )
                            }
                            state.health.otherErrors.forEach { err ->
                                Text(
                                    "异常项：$err",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onErrorContainer
                                )
                            }
                            if (state.health.brokenPlanLinks.isNotEmpty() && state.health.otherErrors.isEmpty()) {
                                OutlinedButton(
                                    enabled = !busy,
                                    onClick = { confirmReset = true }
                                ) {
                                    Text("安全重置损坏的计划关联")
                                }
                            }
                        }
                    }
                }
                TextButton(onClick={ transfer { backups.monthly(!state.monthly); "月度保留设置已更新" } }) {
                    Text("每月保留一份，最近 12 个月 · "+if(state.monthly) "已开启" else "已关闭")
                }
                Text("年度归档为完整账本快照与修订版，长期保留会累积占用空间；从任一副本恢复会替换全部年份。", style=MaterialTheme.typography.bodySmall)
                if (state.message.isNotBlank()) Text(state.message)
                if (state.enabled) Row {
                    TextButton(enabled = !busy, onClick = { transfer { backups.runScheduled() } }) { Text("立即备份") }
                    TextButton(enabled = !busy, onClick = { transfer { backups.disable() } }) { Text("关闭并清除保存的密码") }
                }
                if (password.isBlank()) Text("在上方输入密码后可启用、重新设置或恢复。", style = MaterialTheme.typography.bodySmall)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(
                        modifier = Modifier.testTag("backup_mode_local"),
                        enabled = !busy && password.isNotBlank(),
                        onClick = { external = false; setup = true }
                    ) { Text("仅本机") }
                    OutlinedButton(
                        modifier = Modifier.testTag("backup_mode_external"),
                        enabled = !busy && password.isNotBlank(),
                        onClick = { external = true; setup = true }
                    ) { Text("本机与目录") }
                }
                TextButton(enabled=!busy && password.isNotBlank(),onClick={
                    val key=password
                    transfer { backups.archiveNow(key) }
                }) { Text("立即归档往年变更到本机") }
                if (state.copies.isNotEmpty()) TextButton(onClick = { showHistory = !showHistory }) {
                    Text(if (showHistory) "收起历史副本" else "查看 ${state.copies.size} 份本机副本")
                }
                if (showHistory) state.copies.forEach { file ->
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        val label=when {
                            file.name.startsWith("year-") -> file.name.split("-").let { p -> p[1]+" 年 · "+if(p[2]=="R0") "原档" else p[2] }
                            file.name.startsWith("month-") -> "月度 "+file.name.substring(6,13)
                            file.name.startsWith("before-") -> "恢复前"
                            else -> "日常"
                        }
                        Text("$label · ${date(file.lastModified())} · ${size(file.length())}", Modifier.weight(1f),
                            style = MaterialTheme.typography.bodySmall)
                        if(file.name.startsWith("before-")) TextButton(enabled=!busy,onClick={remove=file}){ Text("删除") }
                        TextButton(enabled = !busy && password.isNotBlank(), onClick = { restore(file.name) }) { Text("恢复") }
                    }
                }
                HorizontalDivider()
                Text("本机存储", modifier = Modifier.testTag("backup_storage_section"), fontWeight = FontWeight.Bold)
                val values = listOf(
                    "数据库文件" to state.databaseBytes, "库内可复用空间" to state.reusableBytes,
                    "数据库辅助文件" to state.journalBytes, "缓存" to state.cacheBytes,
                    "自动备份" to state.copies.sumOf { it.length() }, "恢复前副本" to state.rollbackBytes,
                    "设备可用空间" to state.availableBytes
                )
                values.forEach { (label, value) ->
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        Text(label)
                        Text(size(value))
                    }
                }
                Text("库内可复用空间已包含在数据库页中，后续记账可复用。", style = MaterialTheme.typography.bodySmall)
                TextButton(enabled = !busy && state.cleanableBytes > 0, onClick = { clean = true }) {
                    Text("清理过期导入缓存 · ${size(state.cleanableBytes)}")
                }
            }
        }
    }
}
