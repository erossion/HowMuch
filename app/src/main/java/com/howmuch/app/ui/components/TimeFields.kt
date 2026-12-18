package com.howmuch.app.ui.components

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.howmuch.app.data.local.entity.TransactionEntity
import com.howmuch.app.domain.engine.*
import com.howmuch.app.ui.MainViewModel
import java.time.LocalDate

@Composable
fun TimeField(time:BookTime,change:(BookTime)->Unit) {
    val context=LocalContext.current
    val local=time.local
    Row(Modifier.horizontalScroll(rememberScrollState()),horizontalArrangement=Arrangement.spacedBy(6.dp)) {
        OutlinedButton(onClick={
            android.app.DatePickerDialog(context,{ _,y,m,d -> change(time.date(LocalDate.of(y,m+1,d))) },
                local.year,local.monthValue-1,local.dayOfMonth).show()
        }) { Text(local.toLocalDate().toString()) }
        OutlinedButton(onClick={
            android.app.TimePickerDialog(context,{ _,h,m ->
                change(BookTime(local.withHour(h).withMinute(m).withSecond(0).withNano(0).toInstant().toEpochMilli()))
            },local.hour,local.minute,true).show()
        }) { Text(if(time.dayOnly) "设置时分" else time.display().takeLast(5)) }
        FilterChip(time.dayOnly,{change(time.copy(dayOnly=!time.dayOnly))},{Text("只记日期")})
    }
    Row {
        listOf("今天","昨天","前天").forEachIndexed { i,label ->
            TextButton(onClick={ change(time.date(LocalDate.now(ledgerZone).minusDays(i.toLong()))) }) { Text(label) }
        }
        TextButton(onClick={change(BookTime(System.currentTimeMillis()))}) { Text("现在") }
    }
}

@Composable
fun BatchTimeDialog(vm:MainViewModel,rows:List<TransactionEntity>,close:()->Unit) {
    var days by remember { mutableStateOf("0") }
    var minutes by remember { mutableStateOf("0") }
    var same by remember { mutableStateOf(false) }
    var day by remember { mutableStateOf(LocalDate.now(ledgerZone)) }
    val context=LocalContext.current
    val proposed=remember(days,minutes,same,day,rows) {
        rows.associateWith { tx -> runCatching {
            val t=tx.bookTime()
            val next=if(same) t.date(day) else t.shift(days.toLong(),minutes.toLong())
            tx.retime(next)
            next
        } }
    }
    val changes=proposed.mapNotNull { (tx,r) -> r.getOrNull()?.takeIf { it!=tx.bookTime() }?.let { tx to it } }.toMap()
    val errors=proposed.values.count { it.isFailure }
    AlertDialog(onDismissRequest=close,title={Text("批量改时 · ${rows.size} 笔")},text={
        Column(Modifier.verticalScroll(rememberScrollState())) {
            Row {
                FilterChip(!same,{same=false},{Text("整体平移")})
                FilterChip(same,{same=true},{Text("统一日期")})
            }
            if(same) OutlinedButton(onClick={
                android.app.DatePickerDialog(context,{ _,y,m,d -> day=LocalDate.of(y,m+1,d) },day.year,day.monthValue-1,day.dayOfMonth).show()
            }) { Text("$day · 保留原时分") }
            else Row {
                OutlinedTextField(days,{days=it},Modifier.weight(1f),label={Text("天数 ±")},singleLine=true)
                OutlinedTextField(minutes,{minutes=it},Modifier.weight(1f),label={Text("分钟 ±")},singleLine=true)
            }
            Text("实际修改 ${changes.size} 笔，冲突 $errors 笔。仅日期不能平移分钟，不能移到未来。")
            proposed.forEach { (tx,result) ->
                HorizontalDivider()
                Text(tx.title,style=MaterialTheme.typography.labelLarge)
                Text(tx.bookTime().display()+" → "+(result.getOrNull()?.display()?:"冲突"))
                val time=result.getOrNull()
                if(time!=null) Text(vm.impact(tx,time),style=MaterialTheme.typography.bodySmall)
            }
        }
    },confirmButton={TextButton(enabled=changes.isNotEmpty() && errors==0,onClick={vm.moveTimes(changes);close()}){Text("确认修改")}},
        dismissButton={TextButton(onClick=close){Text("取消")}})
}
