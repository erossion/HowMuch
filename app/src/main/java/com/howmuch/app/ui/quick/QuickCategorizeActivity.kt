package com.howmuch.app.ui.quick

import android.os.Bundle
import android.view.WindowManager
import androidx.activity.compose.setContent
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
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.fragment.app.FragmentActivity
import kotlin.math.roundToLong
import com.howmuch.app.data.local.entity.CategoryEntity
import com.howmuch.app.data.local.entity.TagEntity
import com.howmuch.app.data.local.entity.TransactionEntity
import com.howmuch.app.data.preferences.AppPreferencesRepository
import com.howmuch.app.domain.engine.AccountingEngine
import com.howmuch.app.domain.engine.LocalRuleCategoryClassifier
import com.howmuch.app.domain.engine.TransactionSaveResult
import com.howmuch.app.domain.engine.executeSafeTransactionSave
import com.howmuch.app.domain.interfaces.AccountingStore
import com.howmuch.app.domain.model.AmountFormatter
import com.howmuch.app.domain.model.TransactionStatus
import com.howmuch.app.domain.model.TransactionType
import com.howmuch.app.domain.model.TransferSubType
import com.howmuch.app.domain.model.hasReviewReason
import com.howmuch.app.service.NotificationHubManager
import com.howmuch.app.ui.security.AppLockManager
import com.howmuch.app.ui.security.BiometricHelper
import com.howmuch.app.ui.security.SessionPrivacyState
import com.howmuch.app.ui.theme.HowMuchTheme
import com.howmuch.app.ui.theme.colorForTransactionType
import com.howmuch.app.ui.theme.maskMoney
import com.howmuch.app.ui.theme.maskedMoneySemantics
import com.howmuch.app.ui.theme.tabularNumberStyle
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.launch
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.mutableIntStateOf
import javax.inject.Inject

@AndroidEntryPoint
class QuickCategorizeActivity : FragmentActivity() {

    @Inject lateinit var store: AccountingStore
    @Inject lateinit var accountingEngine: AccountingEngine
    @Inject lateinit var classifier: LocalRuleCategoryClassifier
    @Inject lateinit var preferencesRepository: AppPreferencesRepository
    @Inject lateinit var notificationHubManager: NotificationHubManager
    @Inject lateinit var appLockManager: AppLockManager
    @Inject lateinit var sessionPrivacyState: SessionPrivacyState

    private var currentId by mutableStateOf("")
    private var expectedVersion by mutableStateOf<Long?>(null)
    private var launchSeq by mutableIntStateOf(0)

    override fun onNewIntent(intent: android.content.Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        currentId = intent.getStringExtra(NotificationHubManager.EXTRA_TX_ID) ?: return finish()
        expectedVersion = if (intent.hasExtra(NotificationHubManager.EXTRA_TX_VERSION)) {
            intent.getLongExtra(NotificationHubManager.EXTRA_TX_VERSION, -1L).takeIf { it > 0L }
        } else null
        launchSeq++
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val txId = intent.getStringExtra(NotificationHubManager.EXTRA_TX_ID)
        if (txId.isNullOrBlank()) {
            finish()
            return
        }

        currentId = txId
        expectedVersion = if (intent.hasExtra(NotificationHubManager.EXTRA_TX_VERSION)) {
            intent.getLongExtra(NotificationHubManager.EXTRA_TX_VERSION, -1L).takeIf { it > 0L }
        } else null
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        setContent {
            HowMuchTheme {
                val hideAmounts by sessionPrivacyState.hideAmounts.collectAsState()
                androidx.compose.runtime.key(currentId, launchSeq) {
                QuickCategorizeHost(
                    txId = currentId,
                    expectedVersion = expectedVersion,
                    hideAmounts = hideAmounts,
                    activity = this,
                    store = store,
                    accountingEngine = accountingEngine,
                    classifier = classifier,
                    preferencesRepository = preferencesRepository,
                    notificationHubManager = notificationHubManager,
                    appLockManager = appLockManager,
                    onDone = { finish() }
                )
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
private fun QuickCategorizeHost(
    txId: String,
    expectedVersion: Long?,
    hideAmounts: Boolean,
    activity: FragmentActivity,
    store: AccountingStore,
    accountingEngine: AccountingEngine,
    classifier: LocalRuleCategoryClassifier,
    preferencesRepository: AppPreferencesRepository,
    notificationHubManager: NotificationHubManager,
    appLockManager: AppLockManager,
    onDone: () -> Unit
) {
    val scope = rememberCoroutineScope()
    var authorized by remember { mutableStateOf(false) }
    var authChecked by remember { mutableStateOf(false) }
    var tx by remember { mutableStateOf<TransactionEntity?>(null) }
    var linkedPlanExists by remember { mutableStateOf(false) }
    var loadError by remember { mutableStateOf<String?>(null) }
    var saveError by remember { mutableStateOf<String?>(null) }
    var saving by remember { mutableStateOf(false) }
    var categories by remember { mutableStateOf<List<CategoryEntity>>(emptyList()) }
    var allTags by remember { mutableStateOf<List<TagEntity>>(emptyList()) }
    var selectedTagIds by remember { mutableStateOf<Set<String>>(emptySet()) }
    var selectedType by remember { mutableStateOf(TransactionType.EXPENSE) }
    var selectedCategoryId by remember { mutableStateOf<String?>(null) }
    var userNote by remember { mutableStateOf("") }
    var amountText by remember { mutableStateOf("") }
    var rememberMerchant by remember { mutableStateOf(true) }

    LaunchedEffect(txId, expectedVersion) {
        val settings = preferencesRepository.current()
        if (settings.flagSecureEnabled) {
            activity.window.setFlags(
                WindowManager.LayoutParams.FLAG_SECURE,
                WindowManager.LayoutParams.FLAG_SECURE
            )
        } else {
            activity.window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
        }
        val needsAuth = settings.biometricLockEnabled &&
            settings.quickSheetRequireAuth

        if (needsAuth) {
            authChecked = true
            if (BiometricHelper.canAuthenticate(activity)) BiometricHelper.prompt(
                activity = activity,
                title = "解锁后快捷修改分类",
                lockManager = null,
                onSuccess = { authorized = true },
                onError = { /* allow user to retry via button */ }
            )
        } else {
            authorized = true
            authChecked = true
        }

        val loaded = store.getTransactionById(txId)
        if (loaded == null) {
            loadError = "流水已不存在，请打开应用核对"
            return@LaunchedEffect
        }
        tx = loaded
        linkedPlanExists = store.attachedPlan(loaded.id) != null
        loadError = when {
            loaded.status == TransactionStatus.IGNORED -> "该流水已忽略，请打开应用核对后再操作"
            expectedVersion != null && loaded.syncVersion != expectedVersion -> "该流水已更新或已忽略，请打开应用核对"
            else -> null
        }
        selectedType = loaded.type
        selectedCategoryId = loaded.categoryId
        userNote = loaded.userNote
        if (loaded.baseAmountCents > 0L) {
            amountText = String.format(java.util.Locale.US, "%.2f", loaded.baseAmountCents / 100.0)
        }
        categories = store.getCategories()
        allTags = store.getTags()
        selectedTagIds = store.getTagIdsForTransaction(txId).toSet()
    }

    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)

    ModalBottomSheet(
        onDismissRequest = onDone,
        sheetState = sheetState
    ) {
        if (!authChecked) return@ModalBottomSheet

        if (!authorized) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(24.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Icon(Icons.Default.Lock, contentDescription = null)
                Text("需验证生物识别以查看交易明细", style = MaterialTheme.typography.titleMedium)
                Button(onClick = {
                    if (BiometricHelper.canAuthenticate(activity)) BiometricHelper.prompt(
                        activity = activity,
                        title = "解锁后快捷修改分类",
                        lockManager = null,
                        onSuccess = { authorized = true }
                    )
                }) {
                    Text("点击验证")
                }
                TextButton(onClick = onDone) { Text("取消") }
            }
            return@ModalBottomSheet
        }

        val currentTx = tx
        if (currentTx == null) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(24.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Text(loadError ?: "加载中...", color = if (loadError != null) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface)
                TextButton(onClick = onDone) { Text("关闭") }
            }
            return@ModalBottomSheet
        }
        val typeColor = colorForTransactionType(selectedType)
        val isZeroPlaceholder = currentTx.baseAmountCents == 0L
        val enteredCents = if (isZeroPlaceholder) {
            ((amountText.toDoubleOrNull() ?: 0.0) * 100.0).roundToLong().coerceAtLeast(0L)
        } else {
            currentTx.baseAmountCents
        }
        val filteredCats = remember(categories, selectedType) {
            val targetCatType = when (selectedType) {
                TransactionType.INCOME -> TransactionType.INCOME
                else -> TransactionType.EXPENSE
            }
            categories.filter { it.type == targetCatType && !it.isSystem } +
                categories.filter { it.type == targetCatType && it.isSystem }
        }

        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Surface(
                        color = typeColor.copy(alpha = 0.12f),
                        shape = MaterialTheme.shapes.small
                    ) {
                        Text(
                            text = selectedType.label,
                            color = typeColor,
                            style = MaterialTheme.typography.labelMedium,
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp)
                        )
                    }
                    Spacer(Modifier.height(4.dp))
                    Text(
                        text = currentTx.title,
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.Bold
                    )
                }
                Text(
                    text = if (isZeroPlaceholder && enteredCents <= 0L) {
                        "待补金额"
                    } else {
                        maskMoney(
                            AmountFormatter.formatSigned(
                                baseCents = enteredCents,
                                type = selectedType,
                                originalCents = if (isZeroPlaceholder) enteredCents else currentTx.originalAmountCents,
                                originalCurrency = currentTx.originalCurrency
                            ),
                            hideAmounts
                        )
                    },
                    style = tabularNumberStyle(MaterialTheme.typography.headlineSmall, bold = true),
                    color = typeColor,
                    modifier = Modifier.maskedMoneySemantics(hideAmounts)
                )
            }

            loadError?.let { msg ->
                Surface(
                    color = MaterialTheme.colorScheme.errorContainer,
                    shape = MaterialTheme.shapes.small,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(
                        text = msg,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onErrorContainer,
                        modifier = Modifier.padding(10.dp)
                    )
                }
            }

            if (linkedPlanExists) {
                Surface(
                    color = MaterialTheme.colorScheme.secondaryContainer,
                    shape = MaterialTheme.shapes.small,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(
                        text = "此流水已关联计划账单，快捷浮窗仅支持修改分类、标签与备注。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSecondaryContainer,
                        modifier = Modifier.padding(10.dp)
                    )
                }
            }

            if (isZeroPlaceholder) {
                OutlinedTextField(
                    value = amountText,
                    onValueChange = { amountText = it },
                    label = { Text("请输入真实金额 (元)") },
                    placeholder = { Text("例如 88.00 或 520") },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
            }

            if (currentTx.autoNote.isNotBlank()) {
                Text(
                    text = if (hideAmounts) "金额已隐藏 · 系统明细已收起" else currentTx.autoNote,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }

            // Type quick switcher (Expense / Income / Refund)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf(TransactionType.EXPENSE, TransactionType.INCOME, TransactionType.REFUND).forEach { t ->
                    FilterChip(
                        enabled = !linkedPlanExists && loadError == null,
                        selected = selectedType == t,
                        onClick = {
                            selectedType = t
                            if (t == TransactionType.TRANSFER) {
                                selectedCategoryId = null
                            } else {
                                val targetCatType = if (t == TransactionType.INCOME) TransactionType.INCOME else TransactionType.EXPENSE
                                val matchingCat = categories.firstOrNull { it.id == selectedCategoryId && it.type == targetCatType }
                                if (matchingCat == null) {
                                    selectedCategoryId = categories.firstOrNull { it.type == targetCatType && !it.isUncategorized }?.id
                                }
                            }
                        },
                        label = { Text(t.label) }
                    )
                }
            }

            if (selectedType != TransactionType.TRANSFER) {
                Text("选择${selectedType.label}分类", style = MaterialTheme.typography.labelLarge)
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    filteredCats.forEach { cat ->
                        val catColor = com.howmuch.app.ui.theme.parseCategoryColor(cat.colorHex, typeColor)
                        FilterChip(
                            selected = selectedCategoryId == cat.id,
                            onClick = { selectedCategoryId = cat.id },
                            leadingIcon = {
                                Icon(
                                    imageVector = com.howmuch.app.ui.theme.iconForCategoryKey(cat.iconKey, selectedType),
                                    contentDescription = null,
                                    tint = catColor
                                )
                            },
                            label = { Text(cat.name) }
                        )
                    }
                }
            }

            if (allTags.isNotEmpty()) {
                Text("标签", style = MaterialTheme.typography.labelLarge)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    allTags.forEach { tag ->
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
                value = userNote,
                onValueChange = { userNote = it },
                label = { Text("个人备注（不影响系统明细）") },
                modifier = Modifier.fillMaxWidth(),
                maxLines = 2
            )

            if (!currentTx.merchant.isNullOrBlank() && selectedType != TransactionType.TRANSFER) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "记住「${currentTx.merchant}」下次自动归入此分类",
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.weight(1f)
                    )
                    Switch(checked = rememberMerchant, onCheckedChange = { rememberMerchant = it })
                }
            }

            saveError?.let { msg ->
                Surface(
                    color = MaterialTheme.colorScheme.errorContainer,
                    shape = MaterialTheme.shapes.small,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(
                        text = msg,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onErrorContainer,
                        modifier = Modifier.padding(10.dp)
                    )
                }
            }

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(bottom = 16.dp),
                horizontalArrangement = Arrangement.End
            ) {
                OutlinedButton(enabled = !saving, onClick = onDone) { Text(if (loadError != null) "关闭" else "取消") }
                Spacer(Modifier.width(12.dp))
                Button(
                    enabled = !saving && loadError == null && enteredCents > 0L && selectedType != TransactionType.TRANSFER && !currentTx.hasReviewReason,
                    onClick = {
                        if (saving) return@Button
                        saving = true
                        saveError = null
                        scope.launch {
                            try {
                                val result = executeSafeTransactionSave(
                                    store = store,
                                    accountingEngine = accountingEngine,
                                    txId = currentTx.id,
                                    newType = selectedType,
                                    newTitle = if (isZeroPlaceholder) {
                                        com.howmuch.app.domain.model.ReviewReasonCodec.stripPendingAmountPrefix(currentTx.title, currentTx.title)
                                    } else {
                                        currentTx.title
                                    },
                                    newCategoryId = selectedCategoryId,
                                    newAccountId = currentTx.accountId,
                                    newTargetAccountId = currentTx.targetAccountId,
                                    newUserNote = userNote,
                                    newTagIds = selectedTagIds.toList(),
                                    learnMerchant = rememberMerchant,
                                    expectedVersion = currentTx.syncVersion,
                                    newAmountCents = if (isZeroPlaceholder) enteredCents else null,
                                    allowRebookIgnored = false,
                                    onLearnMerchant = { merchant, type, catId ->
                                        classifier.learnMerchantMapping(merchant, type, catId)
                                    }
                                )
                                when (result) {
                                    is TransactionSaveResult.Success -> {
                                        notificationHubManager.cancelTransactionNotification(currentTx.id)
                                        onDone()
                                    }
                                    is TransactionSaveResult.Conflict -> {
                                        saveError = result.message
                                    }
                                    is TransactionSaveResult.ValidationError -> {
                                        saveError = result.message
                                    }
                                    is TransactionSaveResult.Failure -> {
                                        saveError = result.message
                                    }
                                }
                            } finally {
                                saving = false
                            }
                        }
                    }
                ) {
                    Text(if (saving) "保存中..." else "保存并关闭")
                }
            }
        }
    }
}
