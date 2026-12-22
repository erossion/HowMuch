package com.howmuch.app.ui.screens

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.howmuch.app.data.local.Schedule
import com.howmuch.app.domain.engine.*
import com.howmuch.app.ui.MainViewModel
import com.howmuch.app.ui.components.TimeField
import kotlinx.serialization.json.Json
import com.howmuch.app.data.local.entity.TransactionEntity

@Composable
internal fun RecurrenceControls(vm: MainViewModel, plan: Schedule, hideAmounts: Boolean = false) {
    val all by vm.series.collectAsState()
    val item=all.find { it.id==plan.seriesId }
    if(plan.seriesId!=null && item==null) return
    val draft=remember(plan) { plan.template() }
    var action by remember(plan,item) { mutableStateOf("") }
    var date by remember(plan) { mutableStateOf(draft.bookTime()) }
    var amount by remember(plan,item) { mutableStateOf("") }
    var both by remember(plan,item) { mutableStateOf(false) }
    val due=item?.dueDates(plan).orEmpty()
    if(item!=null) {
        val next=BookTime(item.dateAt(requireNotNull(plan.periodIndex)+1),draft.dateOnly)
        val rule=Json.decodeFromString<TransactionEntity>(item.draft)
        val frequency=if(item.frequency=="MONTH") "每月" else "每周"
        val nextAmount = com.howmuch.app.ui.theme.maskMoney(
            rule.originalAmountCents.toBigDecimal().movePointLeft(2).toPlainString() + " " + rule.originalCurrency,
            hideAmounts
        )
        Text(frequency+" · 第 "+(plan.periodIndex+1)+" 期"+(if(item.paused) " · 提醒暂停" else "")+
            "\n下期 "+next.display()+" · "+nextAmount,
            style=MaterialTheme.typography.bodySmall)
        if(due.size>1) Text("已有 "+due.size+" 期到期，核对从最早一期开始",color=MaterialTheme.colorScheme.primary)
    }
    Row(Modifier.horizontalScroll(rememberScrollState())) {
        TextButton({action="date"}) { Text("本期改期") }
        if(item==null) {
            TextButton({action="WEEK"}) { Text("设为每周") }
            TextButton({action="MONTH"}) { Text("设为每月") }
        } else {
            if(due.size>1) TextButton({action="catch"}) { Text(if(due.size>120) "分批跳过" else "跳过至本期") }
            TextButton({action="skip"}) { Text("跳过一期") }
            TextButton({vm.changePlan(plan,item,"pause")}) { Text(if(item.paused) "恢复周期提醒" else "暂停提醒") }
            if(draft.originalCurrency=="CNY" && draft.exchangeRate==1.0)
                TextButton({action="amount"}) { Text("调整金额") }
            TextButton({action="stop"}) { Text("停止循环") }
        }
    }
    if(action.isEmpty()) return
    val cents=runCatching {
        require(amount.matches(Regex("[0-9]{1,12}([.][0-9]{1,2})?")))
        amount.toBigDecimal().movePointRight(2).longValueExact().also { require(it>0) }
    }.getOrNull()
    AlertDialog(onDismissRequest={action=""},title={Text("确认计划变更")},text={
        Column(Modifier.verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(8.dp)) {
            when(action) {
                "date" -> {
                    Text("仅调整本期，后续仍按原计划。")
                    TimeField(date) { date=it }
                }
                "amount" -> {
                    OutlinedTextField(amount,{amount=it},label={Text("新金额（元）")},singleLine=true)
                    Row { Checkbox(both,{both=it}); Text("同时修改当前未完成期") }
                    Text(if(both) "本期及以后每期 "+amount+" 元" else "本期不变，下期起每期 "+amount+" 元")
                }
                "catch" -> {
                    Text("以下各期将跳过，不记账。")
                    due.dropLast(1).forEach { Text(BookTime(it,draft.dateOnly).display()) }
                    Text("保留待核对 · "+BookTime(due.last(),draft.dateOnly).display())
                }
                "skip" -> Text("跳过 "+draft.bookTime().display()+"，不记账，生成下期。")
                "stop" -> Text("关闭本期且不再生成新计划。保留历史记录，余额不变。")
                else -> Text("从 "+draft.bookTime().display()+" 起"+(if(action=="WEEK") "每周" else "每月")+"重复。到期只提醒，核实后再记账。")
            }
        }
    },confirmButton={TextButton({
        vm.changePlan(plan,item,if(action=="amount" && both) "both" else action,date,cents,due)
        action=""
    },enabled=action!="amount" || cents!=null) { Text("确认") }},
        dismissButton={TextButton({action=""}) { Text("取消") }})
}
