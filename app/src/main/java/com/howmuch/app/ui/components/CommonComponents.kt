package com.howmuch.app.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.WarningAmber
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.howmuch.app.data.local.SeedData
import com.howmuch.app.data.local.entity.AccountEntity
import com.howmuch.app.data.local.entity.CategoryEntity
import com.howmuch.app.data.local.entity.TagEntity
import com.howmuch.app.data.local.entity.TransactionEntity
import com.howmuch.app.domain.engine.BookTime
import com.howmuch.app.domain.engine.ledgerZone
import com.howmuch.app.domain.model.AmountFormatter
import com.howmuch.app.domain.model.TransactionStatus
import com.howmuch.app.domain.model.TransactionType
import com.howmuch.app.domain.model.reviewDisplayText
import com.howmuch.app.ui.theme.CategoryIconWell
import com.howmuch.app.ui.theme.colorForTransactionType
import com.howmuch.app.ui.theme.iconForCategoryKey
import com.howmuch.app.ui.theme.maskMoney
import com.howmuch.app.ui.theme.parseCategoryColor
import com.howmuch.app.ui.theme.tabularNumberStyle
import com.howmuch.app.ui.theme.warningColor
import com.howmuch.app.ui.theme.warningContainerColor
import java.time.LocalDate
import kotlin.math.roundToLong

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun TransactionRowCard(
    tx: TransactionEntity,
    accountName: String,
    targetAccountName: String?,
    categoryName: String?,
    tagNames: List<String>,
    selected: Boolean = false,
    category: CategoryEntity? = null,
    grouped: Boolean = false,
    hideAmounts: Boolean = false,
    multiSelect: Boolean = false,
    onClick: () -> Unit
) {
    val typeColor = colorForTransactionType(tx.type)
    val isUncat = tx.status == TransactionStatus.BOOKED && (
        tx.categoryId == SeedData.CAT_EXPENSE_UNCATEGORIZED ||
            tx.categoryId == SeedData.CAT_INCOME_UNCATEGORIZED
        )
    val isPending = tx.status == TransactionStatus.PENDING_REVIEW
    val rowBg = when {
        selected -> MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.72f)
        grouped -> MaterialTheme.colorScheme.surfaceContainerLow
        else -> MaterialTheme.colorScheme.surfaceContainerLow
    }

    val content: @Composable () -> Unit = {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(rowBg)
                .clickable(onClick = onClick)
                .heightIn(min = 56.dp)
                .padding(horizontal = 14.dp, vertical = 11.dp),
            verticalAlignment = Alignment.Top,
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            if (multiSelect) {
                Box(
                    modifier = Modifier
                        .padding(top = 6.dp)
                        .size(24.dp)
                        .clip(CircleShape)
                        .background(
                            if (selected) MaterialTheme.colorScheme.primary
                            else MaterialTheme.colorScheme.surfaceContainerLow
                        )
                        .border(
                            width = 2.dp,
                            color = if (selected) MaterialTheme.colorScheme.primary
                            else MaterialTheme.colorScheme.outlineVariant,
                            shape = CircleShape
                        ),
                    contentAlignment = Alignment.Center
                ) {
                    if (selected) {
                        Icon(
                            imageVector = Icons.Rounded.Check,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onPrimary,
                            modifier = Modifier.size(15.dp)
                        )
                    }
                }
            } else {
                CategoryIconWell(category = category, type = tx.type, size = 40.dp)
            }

            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.Top
                ) {
                    Text(
                        text = tx.title,
                        style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f)
                    )
                    Spacer(Modifier.width(10.dp))
                    val rawAmount = if (tx.baseAmountCents == 0L && isPending) {
                        "待补金额"
                    } else {
                        AmountFormatter.formatSigned(
                            baseCents = tx.baseAmountCents,
                            type = tx.type,
                            originalCents = tx.originalAmountCents,
                            originalCurrency = tx.originalCurrency
                        )
                    }
                    Text(
                        text = if (tx.baseAmountCents == 0L && isPending) rawAmount else maskMoney(rawAmount, hideAmounts),
                        style = tabularNumberStyle(MaterialTheme.typography.titleMedium, bold = true),
                        color = if (tx.baseAmountCents == 0L && isPending) warningColor() else typeColor
                    )
                }

                val flow = if (tx.type == TransactionType.TRANSFER && !targetAccountName.isNullOrBlank()) {
                    "$accountName → $targetAccountName"
                } else {
                    accountName
                }
                val showPendingUncatLabel = isUncat || (
                    tx.type != TransactionType.TRANSFER &&
                        (category?.isUncategorized == true ||
                            tx.categoryId in setOf(SeedData.CAT_EXPENSE_UNCATEGORIZED, SeedData.CAT_INCOME_UNCATEGORIZED) ||
                            (categoryName == null && category == null))
                    )
                val catPart = when {
                    tx.type == TransactionType.TRANSFER -> tx.transferSubType?.label ?: "内部转账"
                    showPendingUncatLabel -> ""
                    else -> categoryName ?: category?.name.orEmpty()
                }
                val subtitleText = if (catPart.isNotBlank()) "$catPart · $flow" else flow
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = subtitleText,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f)
                    )
                    Spacer(Modifier.width(8.dp))
                    Text(
                        text = if (tx.dateOnly) "仅日期" else AmountFormatter.formatDateTimeShort(tx.occurredAt),
                        style = tabularNumberStyle(MaterialTheme.typography.bodySmall),
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }

                val hasBadges = tx.sourceCount > 1 || isPending || isUncat || tx.dateOnly || tagNames.isNotEmpty()
                if (hasBadges) {
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        if (isPending) {
                            MiniStatusPill(
                                text = "待确认",
                                bg = warningContainerColor(),
                                fg = warningColor()
                            )
                        } else if (isUncat) {
                            MiniStatusPill(
                                text = "待分类",
                                bg = MaterialTheme.colorScheme.tertiaryContainer,
                                fg = MaterialTheme.colorScheme.onTertiaryContainer
                            )
                        }
                        if (tx.sourceCount > 1) {
                            MiniStatusPill(
                                text = "${tx.sourceCount} 份凭据",
                                bg = MaterialTheme.colorScheme.secondaryContainer,
                                fg = MaterialTheme.colorScheme.onSecondaryContainer
                            )
                        }
                        if (tx.dateOnly) {
                            MiniStatusPill(
                                text = "仅日期",
                                bg = MaterialTheme.colorScheme.surfaceContainerHigh,
                                fg = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        tagNames.take(3).forEach { name ->
                            MiniStatusPill(
                                text = "#$name",
                                bg = MaterialTheme.colorScheme.surfaceContainerHigh,
                                fg = MaterialTheme.colorScheme.primary
                            )
                        }
                    }
                }

                if (tx.userNote.isNotBlank()) {
                    Surface(
                        color = MaterialTheme.colorScheme.surfaceContainerHigh,
                        shape = RoundedCornerShape(8.dp)
                    ) {
                        Text(
                            text = "备注：${tx.userNote}",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.primary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp)
                        )
                    }
                }

                if (isPending) {
                    val reason = tx.reviewDisplayText
                    if (!reason.isNullOrBlank()) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.WarningAmber,
                                contentDescription = null,
                                tint = warningColor(),
                                modifier = Modifier.size(14.dp)
                            )
                            Text(
                                text = reason,
                                style = MaterialTheme.typography.bodySmall,
                                color = warningColor(),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                }
            }
        }
    }

    if (grouped) {
        content()
    } else {
        Card(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(18.dp),
            colors = CardDefaults.cardColors(containerColor = rowBg)
        ) {
            content()
        }
    }
}

@Composable
internal fun MiniStatusPill(
    text: String,
    bg: androidx.compose.ui.graphics.Color,
    fg: androidx.compose.ui.graphics.Color
) {
    Surface(color = bg, shape = RoundedCornerShape(6.dp)) {
        Text(
            text = text,
            color = fg,
            style = MaterialTheme.typography.labelSmall,
            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun AddTransactionSheet(
    initialDay: LocalDate? = null,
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
        userNote: String,
        time: BookTime
    ) -> Unit
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var selectedType by remember { mutableStateOf(TransactionType.EXPENSE) }
    var bookTime by remember {
        mutableStateOf(
            BookTime(System.currentTimeMillis()).let { now ->
                initialDay?.let { now.date(it) } ?: now
            }
        )
    }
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
        mutableStateOf(
            accounts.firstOrNull { it.id == SeedData.ACC_CMB_CREDIT && it.id != selectedAccountId }?.id
                ?: accounts.firstOrNull { it.id != selectedAccountId }?.id
        )
    }

    val filteredCategories = remember(categories, selectedType) {
        val targetCatType = if (selectedType == TransactionType.INCOME) TransactionType.INCOME else TransactionType.EXPENSE
        // Put "待分类" right at front for quick intentional triage rather than mislabeling as first category.
        categories.filter { it.type == targetCatType && it.isUncategorized } +
            categories.filter { it.type == targetCatType && !it.isUncategorized && !it.isSystem } +
            categories.filter { it.type == targetCatType && !it.isUncategorized && it.isSystem }
    }
    var selectedCategoryId by remember(selectedType) {
        mutableStateOf(
            filteredCategories.firstOrNull { it.isUncategorized }?.id
                ?: filteredCategories.firstOrNull()?.id
        )
    }
    var selectedTagIds by remember {
        mutableStateOf(setOfNotNull(activeAutoTagId))
    }

    val today = remember { LocalDate.now(ledgerZone) }
    val pickedDate = bookTime.local.toLocalDate()
    val ctaLabel = when {
        bookTime.future() -> "保存为计划"
        initialDay != null || pickedDate != today -> "记到 ${pickedDate.monthValue} 月 ${pickedDate.dayOfMonth} 日"
        else -> "入账保存"
    }
    val transferValid = selectedType != TransactionType.TRANSFER ||
        (!selectedTargetAccountId.isNullOrBlank() && selectedTargetAccountId != selectedAccountId)

    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = sheetState) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Text("手动记一笔", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)

            Surface(
                shape = RoundedCornerShape(16.dp),
                color = MaterialTheme.colorScheme.surfaceContainerLow,
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text("记账时间", style = MaterialTheme.typography.labelLarge)
                    TimeField(bookTime) { bookTime = it }
                    if (bookTime.future()) {
                        Text(
                            "未来日期保存为计划，可在待处理中心设为每周或每月。确认发生后才入账。",
                            style = MaterialTheme.typography.bodySmall,
                            color = warningColor()
                        )
                    }
                }
            }

            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                TransactionType.entries.forEach { t ->
                    FilterChip(
                        selected = selectedType == t,
                        onClick = {
                            selectedType = t
                            if (t == TransactionType.TRANSFER && selectedTargetAccountId == selectedAccountId) {
                                selectedTargetAccountId = accounts.firstOrNull { it.id != selectedAccountId }?.id
                            }
                        },
                        label = { Text(t.label) }
                    )
                }
            }

            OutlinedTextField(
                value = amountText,
                onValueChange = { amountText = it },
                label = { Text(if (foreignMode) "原币种金额 ($currency)" else "金额 (元)") },
                textStyle = tabularNumberStyle(MaterialTheme.typography.titleLarge, bold = true),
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
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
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
                        onClick = {
                            selectedAccountId = acc.id
                            if (selectedTargetAccountId == acc.id) {
                                selectedTargetAccountId = accounts.firstOrNull { it.id != acc.id }?.id
                            }
                        },
                        label = { Text(acc.name + (acc.cardLast4?.let { " ($it)" } ?: "")) }
                    )
                }
            }

            if (selectedType == TransactionType.TRANSFER) {
                Text("转入账户（不可与转出账户相同）", style = MaterialTheme.typography.labelLarge)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    accounts.filter { it.id != selectedAccountId }.forEach { acc ->
                        FilterChip(
                            selected = selectedTargetAccountId == acc.id,
                            onClick = { selectedTargetAccountId = acc.id },
                            label = { Text(acc.name + (acc.cardLast4?.let { " ($it)" } ?: "")) }
                        )
                    }
                }
            } else {
                Text("${selectedType.label}分类（默认待分类，防止误归）", style = MaterialTheme.typography.labelLarge)
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    filteredCategories.forEach { cat ->
                        val catColor = parseCategoryColor(cat.colorHex, colorForTransactionType(selectedType))
                        FilterChip(
                            selected = selectedCategoryId == cat.id,
                            onClick = { selectedCategoryId = cat.id },
                            leadingIcon = {
                                Icon(
                                    imageVector = iconForCategoryKey(cat.iconKey, selectedType),
                                    contentDescription = null,
                                    tint = catColor,
                                    modifier = Modifier.size(18.dp)
                                )
                            },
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
                    enabled = yuan != null && yuan > 0.0 && selectedAccountId.isNotBlank() && transferValid,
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
                            if (selectedType == TransactionType.TRANSFER) selectedTargetAccountId else null,
                            if (selectedType == TransactionType.TRANSFER) null else selectedCategoryId,
                            selectedTagIds.toList(),
                            noteText,
                            bookTime
                        )
                    }
                ) {
                    Text(ctaLabel)
                }
            }
        }
    }
}
