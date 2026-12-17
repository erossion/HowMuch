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
        require(!password.isNullOrBlank()) { "加密备份必须输入密码" }
        val snapshot = store.atomic {
            val transactions = store.getAllTransactions()
            val txIds = transactions.mapTo(hashSetOf()) { it.id }
            HowMuchBackupSnapshot(
            schemaVersion = 2,
            exportedAt = System.currentTimeMillis(),
            accounts = store.getAccounts(),
            categories = store.getCategories(),
            tags = store.getTags(),
            tagRefs = store.getAllTagCrossRefs().filter { it.transactionId in txIds },
            transactions = transactions,
            rawEvents = emptyList(),
            budgets = store.getBudgets(),
            parseRules = store.getAllParseRules(),
            merchantRules = store.getMerchantRules(),
            calibrationLogs = store.getCalibrationLogs()
        )
        }
        validate(snapshot)
        val plainBytes = json.encodeToString(HowMuchBackupSnapshot.serializer(), snapshot)
            .toByteArray(Charsets.UTF_8)
        return encryptAesGcm(plainBytes, password).also {
            require(it.size <= 32 * 1024 * 1024) { "备份超过此版恢复上限，尚未写入文件" }
        }
    }

    override suspend fun importSnapshot(data: ByteArray, password: String?): SyncResult =
        restore(data, password, null)

    suspend fun restore(data: ByteArray, password: String?, savePrevious: ((ByteArray) -> Unit)?): SyncResult {
        return runCatching {
            val isEncrypted = data.size > MAGIC.size + SALT_LEN + IV_LEN &&
                data.sliceArray(0 until MAGIC.size).contentEquals(MAGIC)
            require(isEncrypted) { "仅支持加密备份。请使用原版先导出加密文件" }
            require(!password.isNullOrBlank()) { "请输入恢复密码" }
            val plainBytes = decryptAesGcm(data, password)
            val snapshot = json.decodeFromString(
                HowMuchBackupSnapshot.serializer(),
                plainBytes.toString(Charsets.UTF_8)
            )
            validate(snapshot)
            store.atomic {
                savePrevious?.invoke(exportSnapshot(password))
                store.restoreSnapshot(
                accounts = snapshot.accounts,
                categories = snapshot.categories,
                tags = snapshot.tags,
                tagRefs = snapshot.tagRefs,
                transactions = snapshot.transactions,
                rawEvents = emptyList(),
                budgets = snapshot.budgets,
                parseRules = snapshot.parseRules,
                merchantRules = snapshot.merchantRules,
                calibrationLogs = snapshot.calibrationLogs
            )
            }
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

    private fun validate(s: HowMuchBackupSnapshot) {
        require(s.schemaVersion in 1..2) { "不支持此备份版本" }
        fun ids(values: List<String>) = values.toSet().also {
            require(it.size == values.size && it.none(String::isBlank)) { "记录编号重复或缺失" }
        }
        val accounts = ids(s.accounts.map { it.id })
        require(accounts.isNotEmpty() && s.categories.isNotEmpty()) { "备份缺少账户或分类" }
        val transactions = ids(s.transactions.map { it.id })
        val tags = ids(s.tags.map { it.id })
        ids(s.categories.map { it.id })
        require(s.transactions.all { it.accountId in accounts &&
            (it.targetAccountId == null || it.targetAccountId in accounts) &&
            it.originalAmountCents >= 0 && it.baseAmountCents >= 0 && it.exchangeRate.isFinite()
        }) { "交易金额或账户引用异常" }
        require(s.calibrationLogs.all { it.accountId in accounts }) { "余额基准账户不存在" }
        require(s.transactions.all { tx ->
            tx.status != com.howmuch.app.domain.model.TransactionStatus.BOOKED ||
                (tx.baseAmountCents > 0 && (tx.type != com.howmuch.app.domain.model.TransactionType.TRANSFER ||
                    (tx.targetAccountId != null && tx.targetAccountId != tx.accountId)))
        }) { "已入账交易缺少金额或转账另一方，请修复后再备份" }
        require(s.tagRefs.all { it.transactionId in transactions && it.tagId in tags }) { "标签关联已损坏" }
    }

    override suspend fun syncNow(): SyncResult =
        SyncResult(success = false, message = "当前为纯本地离线模式，云端同步接口已就绪，后续接入后可一键同步")

    suspend fun exportCsv(): String = store.atomic {
        ledgerCsv(store.getAllTransactions(), store.getAccounts(), store.getCategories())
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
