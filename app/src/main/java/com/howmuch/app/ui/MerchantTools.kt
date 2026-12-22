package com.howmuch.app.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.howmuch.app.data.local.MerchantRow
import com.howmuch.app.data.local.entity.MerchantCategoryRuleEntity
import com.howmuch.app.domain.model.AmountFormatter
import com.howmuch.app.domain.model.TransactionType
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

data class MerchantChange(val row:MerchantRow,val category:String)
internal fun canLearn(name:String)=name.length>=2 && name !in setOf("消费","付款","支出","收入","微信支付","支付宝","财付通","未知商户","快捷支付")

internal fun backfill(rows:List<MerchantRow>,rules:List<MerchantCategoryRuleEntity>):List<MerchantChange> {
    val active=rules.filter { it.deletedAt==null && canLearn(it.merchantKeyword) }
    return rows.mapNotNull { row ->
        val merchant=row.merchant?.trim()?.takeIf(::canLearn) ?: return@mapNotNull null
        val match=active.filter { it.transactionType==row.type && merchant.contains(it.merchantKeyword,true) }
        match.map { it.categoryId }.distinct().singleOrNull()?.let { MerchantChange(row,it) }
    }
}

private data class GroupKey(val type:TransactionType,val name:String,val fallback:Boolean)
private data class MerchantView(val revision:Long,val groups:List<Pair<GroupKey,List<MerchantRow>>>,val changes:List<MerchantChange>)

@Composable
fun MerchantTools(state:MainUiState,vm:MainViewModel,manage:Boolean) {
    val rules by vm.merchantRules.collectAsState(initial=emptyList())
    val categories=remember(state.categories) { state.categories.filter { it.deletedAt==null && !it.isUncategorized } }
    val names=remember(categories) { categories.associate { it.id to it.name } }
    var search by remember { mutableStateOf("") }
    var preview by remember(state.revision,rules) { mutableStateOf<List<MerchantChange>>(emptyList()) }
    var editing by remember(state.revision,rules) { mutableStateOf<MerchantCategoryRuleEntity?>(null) }
    var chosen by remember(state.revision) { mutableStateOf<List<MerchantRow>>(emptyList()) }
    val data by key(state.revision,rules,manage) {
        produceState<MerchantView?>(null) {
            value=withContext(Dispatchers.Default) {
                val revision=vm.ledgerRevision()
                val rows=vm.merchantRows()
                if (manage) MerchantView(revision,emptyList(),backfill(rows,rules.filter { it.categoryId in names }))
                else MerchantView(revision,rows.groupBy {
                    val m=it.merchant?.trim().orEmpty()
                    GroupKey(it.type,m.ifBlank { it.title },m.isEmpty())
                }.toList().sortedByDescending { it.second.size },emptyList())
            }
        }
    }
    fun money(n:Long)=if(state.hideAmounts) "••••" else AmountFormatter.formatCentsPlain(n)
    Column(Modifier.fillMaxWidth().padding(horizontal=12.dp)) {
        OutlinedTextField(search,{search=it},label={ Text("搜索商户") },singleLine=true,modifier=Modifier.fillMaxWidth())
        val view=data
        if (view==null) LinearProgressIndicator()
        else if (manage) {
            TextButton(enabled=view.changes.isNotEmpty(),onClick={preview=view.changes}) {
                Text("试算全部规则 · 可归类 "+view.changes.size+" 笔")
            }
            Text("仅匹配真实商户，跳过冲突规则和已分类记录。",style=MaterialTheme.typography.bodySmall)
            LazyColumn {
                items(rules.filter { it.merchantKeyword.contains(search,true) },key={it.id}) { rule ->
                    TextButton(onClick={editing=rule}) {
                        Text(rule.merchantKeyword+" · "+rule.transactionType.label+" → "+(names[rule.categoryId]?:"分类已失效")+
                            " · 学习 "+rule.hitCount+" 次"+if(rule.deletedAt!=null) " · 已停用" else "")
                    }
                }
            }
        } else LazyColumn(Modifier.heightIn(max=390.dp)) {
            items(view.groups.filter { it.first.name.contains(search,true) }) { (key,list) ->
                TextButton(onClick={chosen=list}) {
                    Text(key.name+" · "+key.type.label+" · "+list.size+" 笔 · "+money(list.sumOf { it.baseAmountCents }))
                }
            }
        }
    }
    if (chosen.isNotEmpty() || editing!=null) {
        val rule=editing
        val type=rule?.transactionType?:chosen.first().type
        fun close() { editing=null; chosen=emptyList() }
        AlertDialog(onDismissRequest={close()},title={Text(rule?.merchantKeyword?:"选择"+type.label+"分类")},
            text={ LazyColumn(Modifier.heightIn(max=360.dp)) {
                items(categories.filter { it.type==type }) { category ->
                    TextButton(onClick={
                        if(rule!=null) vm.changeMerchantRule(rule,category.id,false)
                        else preview=chosen.map { MerchantChange(it,category.id) }
                        close()
                    }) { Text(category.name+if(rule?.deletedAt!=null) " · 启用" else "") }
                }
            } },confirmButton={ TextButton(onClick={close()}) { Text("取消") } },
            dismissButton={ if(rule!=null && rule.deletedAt==null) TextButton(onClick={
                vm.changeMerchantRule(rule,null,true);close()
            }) { Text("停用规则") } })
    }
    if(preview.isNotEmpty()) {
        var learn by remember(preview) { mutableStateOf(false) }
        val label=preview.first().row.merchant?.trim().orEmpty()
        AlertDialog(onDismissRequest={preview=emptyList()},title={Text("归类 "+preview.size+" 笔")},
            text={Column {
                for ((type,rows) in preview.groupBy { it.row.type }) Text(type.label+" "+money(rows.sumOf { it.row.baseAmountCents }))
                LazyColumn(Modifier.heightIn(max=240.dp)) {
                    items(preview) { Text(it.row.title+" · "+money(it.row.baseAmountCents)+" → "+names[it.category]) }
                }
                if(!manage && canLearn(label)) Row {
                    Checkbox(learn,{learn=it})
                    Text("记住商户规则，以后匹配包含「"+label+"」的同类交易")
                }
            }},confirmButton={Button(onClick={
                vm.applyMerchantRows(preview,learn,data?.revision?:-1L,expectedRules=if(manage) rules else null)
                preview=emptyList()
            }) {Text("确认归类")}},dismissButton={TextButton(onClick={preview=emptyList()}) {Text("取消")}})
    }
}
