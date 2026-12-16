package com.howmuch.app.domain.engine

import com.howmuch.app.data.local.entity.AccountEntity
import com.howmuch.app.data.local.entity.BalanceCalibrationLogEntity
import com.howmuch.app.data.local.entity.BudgetEntity
import com.howmuch.app.data.local.entity.CategoryEntity
import com.howmuch.app.data.local.entity.MerchantCategoryRuleEntity
import com.howmuch.app.data.local.entity.ParseRuleEntity
import com.howmuch.app.data.local.entity.RawEventEntity
import com.howmuch.app.data.local.entity.TagEntity
import com.howmuch.app.data.local.entity.TransactionEntity
import com.howmuch.app.data.local.entity.TransactionTagCrossRef
import com.howmuch.app.domain.interfaces.AccountingStore
import com.howmuch.app.domain.interfaces.SyncProvider
import com.howmuch.app.domain.interfaces.SyncResult
import com.howmuch.app.domain.model.AmountFormatter
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.nio.ByteBuffer
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec
import javax.inject.Inject
import javax.inject.Singleton

@Serializable
data class HowMuchBackupSnapshot(
    val schemaVersion: Int = 1,
    val exportedAt: Long,
    val accounts: List<AccountEntity>,
    val categories: List<CategoryEntity>,
    val tags: List<TagEntity>,
    val tagRefs: List<TransactionTagCrossRef>,
    val transactions: List<TransactionEntity>,
    val rawEvents: List<RawEventEntity>,
    val budgets: List<BudgetEntity>,
    val parseRules: List<ParseRuleEntity>,
    val merchantRules: List<MerchantCategoryRuleEntity>,
    val calibrationLogs: List<BalanceCalibrationLogEntity>
)

@Singleton
class LocalEncryptedBackupProvider @Inject constructor(
    private val store: AccountingStore,
    private val json: Json
) : SyncProvider {

    override val providerName: String = "本地离线加密备份"
    override val isConfigured: Boolean = true

    companion object {
        private val MAGIC = "HME1".toByteArray(Charsets.US_ASCII)
        private const val SALT_LEN = 16
        private const val IV_LEN = 12
        private const val PBKDF2_ITERATIONS = 65536
    }

    override suspend fun exportSnapshot(password: String?): ByteArray {
        val snapshot = HowMuchBackupSnapshot(
            exportedAt = System.currentTimeMillis(),
            accounts = store.getAccounts(),
            categories = store.getCategories(),
            tags = store.getTags(),
            tagRefs = store.getAllTagCrossRefs(),
            transactions = store.getAllTransactions(),
            rawEvents = emptyList(),
            budgets = store.getBudgets(),
            parseRules = store.getAllParseRules(),
            merchantRules = store.getMerchantRules(),
            calibrationLogs = store.getCalibrationLogs()
        )
        val plainBytes = json.encodeToString(HowMuchBackupSnapshot.serializer(), snapshot)
            .toByteArray(Charsets.UTF_8)
        if (password.isNullOrBlank()) {
            return plainBytes
        }
        return encryptAesGcm(plainBytes, password)
    }

    override suspend fun importSnapshot(data: ByteArray, password: String?): SyncResult {
        return runCatching {
            val isEncrypted = data.size > MAGIC.size + SALT_LEN + IV_LEN &&
                data.sliceArray(0 until MAGIC.size).contentEquals(MAGIC)
            val plainBytes = if (isEncrypted) {
                require(!password.isNullOrBlank()) { "此备份文件已加密，请输入解密密码" }
                decryptAesGcm(data, password)
            } else {
                data
            }
            val snapshot = json.decodeFromString(
                HowMuchBackupSnapshot.serializer(),
                plainBytes.toString(Charsets.UTF_8)
            )
            store.restoreSnapshot(
                accounts = snapshot.accounts,
                categories = snapshot.categories,
                tags = snapshot.tags,
                tagRefs = snapshot.tagRefs,
                transactions = snapshot.transactions,
                rawEvents = snapshot.rawEvents,
                budgets = snapshot.budgets,
                parseRules = snapshot.parseRules,
                merchantRules = snapshot.merchantRules,
                calibrationLogs = snapshot.calibrationLogs
            )
            SyncResult(
                success = true,
                message = "成功恢复 ${snapshot.transactions.size} 笔流水、${snapshot.accounts.size} 个账户",
                importedCount = snapshot.transactions.size
            )
        }.getOrElse { err ->
            SyncResult(
                success = false,
                message = "恢复失败：${err.message ?: "密码错误或文件损坏"}"
            )
        }
    }

    override suspend fun syncNow(): SyncResult =
        SyncResult(success = false, message = "当前为纯本地离线模式，云端同步接口已就绪，后续接入后可一键同步")

    suspend fun exportCsv(): String {
        val txs = store.getAllTransactions()
        val accounts = store.getAccounts().associateBy { it.id }
        val categories = store.getCategories().associateBy { it.id }
        val sb = StringBuilder()
        sb.appendLine("\uFEFF日期时间,类型,标题,分类,账户,目标账户,金额(元),原币种,原币金额,状态,用户备注,系统细节备注")
        for (tx in txs) {
            val accName = accounts[tx.accountId]?.name.orEmpty()
            val targetName = tx.targetAccountId?.let { accounts[it]?.name }.orEmpty()
            val catName = tx.categoryId?.let { categories[it]?.name } ?: (tx.transferSubType?.label.orEmpty())
            val row = listOf(
                AmountFormatter.formatDateTimeShort(tx.occurredAt),
                tx.type.label,
                tx.title,
                catName,
                accName,
                targetName,
                String.format(java.util.Locale.US, "%.2f", tx.baseAmountCents / 100.0),
                tx.originalCurrency,
                String.format(java.util.Locale.US, "%.2f", tx.originalAmountCents / 100.0),
                tx.status.label,
                tx.userNote,
                tx.autoNote
            ).joinToString(",") { cell -> "\"${cell.replace("\"", "\"\"")}\"" }
            sb.appendLine(row)
        }
        return sb.toString()
    }

    private fun encryptAesGcm(plain: ByteArray, password: String): ByteArray {
        val random = SecureRandom()
        val salt = ByteArray(SALT_LEN).also { random.nextBytes(it) }
        val iv = ByteArray(IV_LEN).also { random.nextBytes(it) }
        val key = deriveKey(password, salt)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key, GCMParameterSpec(128, iv))
        val cipherText = cipher.doFinal(plain)
        return ByteBuffer.allocate(MAGIC.size + SALT_LEN + IV_LEN + cipherText.size)
            .put(MAGIC)
            .put(salt)
            .put(iv)
            .put(cipherText)
            .array()
    }

    private fun decryptAesGcm(payload: ByteArray, password: String): ByteArray {
        val buf = ByteBuffer.wrap(payload)
        val magic = ByteArray(MAGIC.size)
        buf.get(magic)
        require(magic.contentEquals(MAGIC)) { "无效的加密备份格式" }
        val salt = ByteArray(SALT_LEN).also { buf.get(it) }
        val iv = ByteArray(IV_LEN).also { buf.get(it) }
        val cipherText = ByteArray(buf.remaining()).also { buf.get(it) }
        val key = deriveKey(password, salt)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, iv))
        return cipher.doFinal(cipherText)
    }

    private fun deriveKey(password: String, salt: ByteArray): SecretKeySpec {
        val spec = PBEKeySpec(password.toCharArray(), salt, PBKDF2_ITERATIONS, 256)
        val factory = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256")
        val bytes = factory.generateSecret(spec).encoded
        return SecretKeySpec(bytes, "AES")
    }
}
