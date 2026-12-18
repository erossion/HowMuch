package com.howmuch.app.ui.components

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material3.Badge
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.howmuch.app.data.local.SeedData
import com.howmuch.app.data.local.entity.AccountEntity
import com.howmuch.app.data.local.entity.CategoryEntity
import com.howmuch.app.data.local.entity.TagEntity
import com.howmuch.app.data.local.entity.TransactionEntity
import com.howmuch.app.domain.model.AmountFormatter
import com.howmuch.app.domain.model.TransactionStatus
import com.howmuch.app.domain.model.TransactionType
import com.howmuch.app.ui.theme.colorForTransactionType
import com.howmuch.app.ui.theme.tabularNumberStyle
import kotlin.math.roundToLong

@Composable
fun TransactionRowCard(
    tx: TransactionEntity,
    accountName: String,
    targetAccountName: String?,
    categoryName: String?,
    tagNames: List<String>,
    selected: Boolean = false,
    onClick: () -> Unit
) {
    val typeColor = colorForTransactionType(tx.type)
    val isUncat = tx.categoryId == SeedData.CAT_EXPENSE_UNCATEGORIZED ||
        tx.categoryId == SeedData.CAT_INCOME_UNCATEGORIZED
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick),
        colors = CardDefaults.cardColors(
            containerColor = if (selected) MaterialTheme.colorScheme.primaryContainer
            else MaterialTheme.colorScheme.surfaceContainerLow
        )
    ) {
        Column(modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    modifier = Modifier.weight(1f),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Surface(
                        color = typeColor.copy(alpha = 0.14f),
                        shape = MaterialTheme.shapes.extraSmall
                    ) {
                        Text(
                            text = tx.type.label,
                            color = typeColor,
                            style = MaterialTheme.typography.labelSmall,
                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                        )
                    }
                    Text(
                        text = tx.title,
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    if (tx.sourceCount > 1) {
                        Badge(containerColor = MaterialTheme.colorScheme.secondaryContainer) {
                            Text("合${tx.sourceCount}")
                        }
                    }
                    if (tx.status == TransactionStatus.PENDING_REVIEW) {
                        Badge(containerColor = MaterialTheme.colorScheme.errorContainer) {
                            Text("待确认")
                        }
                    } else if (isUncat) {
                        Badge(containerColor = MaterialTheme.colorScheme.tertiaryContainer) {
                            Text("待分类")
                        }
                    }
                }
                Spacer(Modifier.width(8.dp))
                Text(
                    text = AmountFormatter.formatSigned(
                        baseCents = tx.baseAmountCents,
                        type = tx.type,
                        originalCents = tx.originalAmountCents,
                        originalCurrency = tx.originalCurrency
                    ),
                    style = tabularNumberStyle(MaterialTheme.typography.titleMedium, bold = true),
                    color = typeColor
                )
            }

            Spacer(Modifier.height(4.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                val flow = if (tx.type == TransactionType.TRANSFER && !targetAccountName.isNullOrBlank()) {
                    "$accountName → $targetAccountName"
                } else {
                    accountName
                }
                val catPart = if (tx.type == TransactionType.TRANSFER) {
                    tx.transferSubType?.label ?: "内部转账"
                } else {
                    categoryName ?: "未分类"
                }
                Text(
                    text = "$catPart · $flow",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
                Text(
                    text = if (tx.dateOnly) "仅日期" else AmountFormatter.formatDateTimeShort(tx.occurredAt),
                    style = tabularNumberStyle(MaterialTheme.typography.bodySmall),
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }

            if (tx.userNote.isNotBlank()) {
                Spacer(Modifier.height(3.dp))
                Text(
                    text = "备注: ${tx.userNote}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.primary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            if (tx.autoNote.isNotBlank()) {
                Text(
                    text = tx.autoNote,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
            }
            if (tagNames.isNotEmpty()) {
                Spacer(Modifier.height(4.dp))
                Text(
                    text = tagNames.joinToString(" ") { "#$it" },
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.secondary
                )
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun AddTransactionSheet(
    initialDay:java.time.LocalDate?=null,
    accounts: List<AccountEntity>,
    categories: List<CategoryEntity>,
    tags: List<TagEntity>,
    activeAutoTagId: String?,
    onDismiss: () -> Unit,
    onSave: (
        type: TransactionType,
        title: String,
        originalAmountCents: Long,
        currency: String,
        exchangeRate: Double,
        accountId: String,
        targetAccountId: String?,
        categoryId: String?,
        tagIds: List<String>,
        userNote: String, time:com.howmuch.app.domain.engine.BookTime
    ) -> Unit
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var selectedType by remember { mutableStateOf(TransactionType.EXPENSE) }
    var bookTime by remember { mutableStateOf(com.howmuch.app.domain.engine.BookTime(System.currentTimeMillis()).let { t -> initialDay?.let { t.date(it) }?:t }) }
    var amountText by remember { mutableStateOf("") }
    var titleText by remember { mutableStateOf("") }
    var noteText by remember { mutableStateOf("") }
    var foreignMode by remember { mutableStateOf(false) }
    var currency by remember { mutableStateOf("USD") }
    var rateText by remember { mutableStateOf("7.25") }

    var selectedAccountId by remember {
        mutableStateOf(accounts.firstOrNull { it.id == SeedData.ACC_WECHAT }?.id ?: accounts.firstOrNull()?.id.orEmpty())
    }
    var selectedTargetAccountId by remember {
        mutableStateOf(accounts.firstOrNull { it.id == SeedData.ACC_CMB_CREDIT }?.id ?: accounts.lastOrNull()?.id)
    }

    val filteredCategories = remember(categories, selectedType) {
        val targetCatType = if (selectedType == TransactionType.INCOME) TransactionType.INCOME else TransactionType.EXPENSE
        categories.filter { it.type == targetCatType && !it.isSystem } +
            categories.filter { it.type == targetCatType && it.isSystem }
    }
    var selectedCategoryId by remember(selectedType) {
        mutableStateOf(filteredCategories.firstOrNull { !it.isUncategorized }?.id ?: filteredCategories.firstOrNull()?.id)
    }
    var selectedTagIds by remember {
        mutableStateOf(setOfNotNull(activeAutoTagId))
    }

    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = sheetState) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            TimeField(bookTime) { bookTime=it }
            if(bookTime.future()) Text("未来日期将保存为计划，确认实际发生后才入账。")
            Text("手动记一笔", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)

            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                TransactionType.entries.forEach { t ->
                    FilterChip(
                        selected = selectedType == t,
                        onClick = { selectedType = t },
                        label = { Text(t.label) }
                    )
                }
            }

            OutlinedTextField(
                value = amountText,
                onValueChange = { amountText = it },
                label = { Text(if (foreignMode) "原币种金额 ($currency)" else "金额 (元)") },
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text("外币 / 海淘记录", style = MaterialTheme.typography.bodyMedium)
                Switch(checked = foreignMode, onCheckedChange = { foreignMode = it })
            }

            if (foreignMode) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf("USD", "EUR", "JPY", "HKD", "GBP").forEach { cur ->
                        FilterChip(
                            selected = currency == cur,
                            onClick = {
                                currency = cur
                                rateText = when (cur) {
                                    "USD" -> "7.25"
                                    "EUR" -> "7.80"
                                    "JPY" -> "0.048"
                                    "HKD" -> "0.93"
                                    "GBP" -> "9.15"
                                    else -> "1.0"
                                }
                            },
                            label = { Text(cur) }
                        )
                    }
                }
                OutlinedTextField(
                    value = rateText,
                    onValueChange = { rateText = it },
                    label = { Text("折算人民币汇率") },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
            }

            OutlinedTextField(
                value = titleText,
                onValueChange = { titleText = it },
                label = { Text("商户 / 标题摘要（选填）") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )

            Text(
                text = if (selectedType == TransactionType.TRANSFER) "转出账户" else "账户",
                style = MaterialTheme.typography.labelLarge
            )
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                accounts.forEach { acc ->
                    FilterChip(
                        selected = selectedAccountId == acc.id,
                        onClick = { selectedAccountId = acc.id },
                        label = { Text(acc.name) }
                    )
                }
            }

            if (selectedType == TransactionType.TRANSFER) {
                Text("转入账户", style = MaterialTheme.typography.labelLarge)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    accounts.filter { it.id != selectedAccountId }.forEach { acc ->
                        FilterChip(
                            selected = selectedTargetAccountId == acc.id,
                            onClick = { selectedTargetAccountId = acc.id },
                            label = { Text(acc.name) }
                        )
                    }
                }
            } else {
                Text("${selectedType.label}分类", style = MaterialTheme.typography.labelLarge)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    filteredCategories.forEach { cat ->
                        FilterChip(
                            selected = selectedCategoryId == cat.id,
                            onClick = { selectedCategoryId = cat.id },
                            leadingIcon = if (selectedCategoryId == cat.id) {
                                { Icon(Icons.Default.Check, null) }
                            } else null,
                            label = { Text(cat.name) }
                        )
                    }
                }
            }

            if (tags.isNotEmpty()) {
                Text("标签", style = MaterialTheme.typography.labelLarge)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    tags.forEach { tag ->
                        val active = tag.id in selectedTagIds
                        FilterChip(
                            selected = active,
                            onClick = {
                                selectedTagIds = if (active) selectedTagIds - tag.id else selectedTagIds + tag.id
                            },
                            label = { Text("#${tag.name}") }
                        )
                    }
                }
            }

            OutlinedTextField(
                value = noteText,
                onValueChange = { noteText = it },
                label = { Text("个人备注") },
                maxLines = 2,
                modifier = Modifier.fillMaxWidth()
            )

            HorizontalDivider()
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(bottom = 16.dp),
                horizontalArrangement = Arrangement.End
            ) {
                OutlinedButton(onClick = onDismiss) { Text("取消") }
                Spacer(Modifier.width(12.dp))
                val yuan = amountText.toDoubleOrNull()
                Button(
                    enabled = yuan != null && yuan > 0.0 && selectedAccountId.isNotBlank(),
                    onClick = {
                        val cents = ((yuan ?: 0.0) * 100.0).roundToLong()
                        val effCurrency = if (foreignMode) currency else "CNY"
                        val effRate = if (foreignMode) (rateText.toDoubleOrNull() ?: 1.0) else 1.0
                        onSave(
                            selectedType,
                            titleText,
                            cents,
                            effCurrency,
                            effRate,
                            selectedAccountId,
                            selectedTargetAccountId,
                            selectedCategoryId,
                            selectedTagIds.toList(),
                            noteText,bookTime
                        )
                    }
                ) {
                    Text(if(bookTime.future()) "保存为计划" else "入账保存")
                }
            }
        }
    }
}
