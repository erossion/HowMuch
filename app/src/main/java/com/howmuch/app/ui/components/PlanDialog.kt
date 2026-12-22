package com.howmuch.app.ui.components

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.howmuch.app.data.local.Schedule
import com.howmuch.app.data.local.entity.TransactionEntity
import com.howmuch.app.domain.engine.*
import com.howmuch.app.domain.model.*
import com.howmuch.app.ui.*

@Composable
fun PlanDialog(vm:MainViewModel,state:MainUiState,plans:List<Schedule>,dismiss:()->Unit) {
    AlertDialog(onDismissRequest=dismiss,title={Text("计划账单 · ${plans.size}")},text={
        LazyColumn(Modifier.fillMaxWidth(),verticalArrangement=Arrangement.spacedBy(10.dp)) {
            item { Text("在新增记账中选择未来日期即可创建。到期仅提醒，系统可能延迟。匹配前后两天的同账户、同方向、同金额流水。") }
            items(plans,key={it.id}) { plan ->
                val draft=plan.template()
                var entire by remember(plan.id) { mutableStateOf(false) }
                val matches by produceState<List<TransactionEntity>?>(null,plan,state.revision,entire) {
                    value=null
                    value=vm.suggestions(plan,entire)
                }
                HorizontalDivider()
                Text(
                    draft.title + " · " + com.howmuch.app.ui.theme.maskMoney(
                        AmountFormatter.formatCentsPlain(draft.originalAmountCents, draft.originalCurrency),
                        state.hideAmounts
                    ),
                    style = MaterialTheme.typography.titleMedium
                )
                Text((if(draft.bookTime().future()) "待发生 " else "已到期 ")+draft.bookTime().display())
                Text(draft.type.label+" · "+state.accounts.find { it.id==draft.accountId }?.name.orEmpty())
                TextButton(onClick={entire=!entire}) { Text(if(entire) "回到前后两天" else "从全部历史中选择已入账流水") }
                if(matches==null) LinearProgressIndicator()
                matches.orEmpty().forEach { row ->
                    Text(row.title+" · "+row.bookTime().display())
                    val pair=state.duplicateSuspects.singleOrNull { group ->
                        group.primary.id==row.id && group.alternatives.size<=1 &&
                            (group.duplicate.unknownAccount || draft.samePayment(group.duplicate)) &&
                            mergeBlock(row,group.duplicate)==null
                    }
                    if(pair!=null) {
                        Text("另一来源 · "+pair.duplicate.title+" · "+pair.duplicate.bookTime().display())
                        TextButton(onClick={vm.resolve(plan,row,companion=pair.duplicate)}) { Text("同一笔，合并并完成计划") }
                    }
                    Row {
                        TextButton(onClick={vm.resolve(plan,row)}) {
                            Text(if(row.status==TransactionStatus.BOOKED) "关联已入账流水" else "核对并入账")
                        }
                        TextButton(onClick={vm.resolve(plan,row,"reject")}) { Text("不匹配") }
                    }
                }
                Row {
                    if(!entire && !draft.bookTime().future() && matches?.isEmpty()==true)
                        TextButton(onClick={vm.resolve(plan,action="book")}) { Text("已发生，入账") }
                    if(plan.reminded) TextButton(onClick={vm.resolve(plan,action="enable")}) { Text("恢复提醒") }
                    TextButton(onClick={vm.resolve(plan,action="cancel")}) { Text("取消计划") }
                }
            }
        }
    },confirmButton={TextButton(onClick=dismiss){Text("关闭")}})
}
