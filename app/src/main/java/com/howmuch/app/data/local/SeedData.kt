package com.howmuch.app.data.local

import com.howmuch.app.data.local.entity.AccountEntity
import com.howmuch.app.data.local.entity.CategoryEntity
import com.howmuch.app.data.local.entity.ParseRuleEntity
import com.howmuch.app.data.local.entity.TagEntity
import com.howmuch.app.domain.model.AccountType
import com.howmuch.app.domain.model.DataSource
import com.howmuch.app.domain.model.TransactionType
import com.howmuch.app.domain.model.TransferSubType
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import javax.inject.Inject
import javax.inject.Singleton

object SeedData {
    const val CAT_EXPENSE_UNCATEGORIZED = "cat_exp_uncategorized"
    const val CAT_EXPENSE_FEE = "cat_exp_fee"
    const val CAT_EXPENSE_INVEST_LOSS = "cat_exp_invest_loss"
    const val CAT_INCOME_UNCATEGORIZED = "cat_inc_uncategorized"
    const val CAT_INCOME_INVEST = "cat_inc_invest"

    const val ACC_ICBC_DEBIT = "acc_icbc_debit"
    const val ACC_CMB_DEBIT = "acc_cmb_debit"
    const val ACC_CMB_CREDIT = "acc_cmb_credit"
    const val ACC_WECHAT = "acc_wechat"
    const val ACC_ALIPAY = "acc_alipay"
    const val ACC_HUABEI = "acc_huabei"
    const val ACC_CASH = "acc_cash"

    fun defaultCategories(now: Long = System.currentTimeMillis()): List<CategoryEntity> = listOf(
        // Expense categories (支出)
        CategoryEntity(
            id = CAT_EXPENSE_UNCATEGORIZED,
            name = "待分类",
            type = TransactionType.EXPENSE,
            iconKey = "help_outline",
            colorHex = "#78909C",
            sortOrder = 0,
            isSystem = true,
            isUncategorized = true,
            createdAt = now,
            updatedAt = now
        ),
        CategoryEntity(
            id = "cat_exp_food",
            name = "餐饮",
            type = TransactionType.EXPENSE,
            iconKey = "restaurant",
            colorHex = "#EF6C00",
            sortOrder = 1,
            createdAt = now,
            updatedAt = now
        ),
        CategoryEntity(
            id = "cat_exp_transport",
            name = "交通",
            type = TransactionType.EXPENSE,
            iconKey = "directions_car",
            colorHex = "#0288D1",
            sortOrder = 2,
            createdAt = now,
            updatedAt = now
        ),
        CategoryEntity(
            id = "cat_exp_shopping",
            name = "购物",
            type = TransactionType.EXPENSE,
            iconKey = "shopping_bag",
            colorHex = "#D81B60",
            sortOrder = 3,
            createdAt = now,
            updatedAt = now
        ),
        CategoryEntity(
            id = "cat_exp_daily",
            name = "日用",
            type = TransactionType.EXPENSE,
            iconKey = "shopping_basket",
            colorHex = "#8E24AA",
            sortOrder = 4,
            createdAt = now,
            updatedAt = now
        ),
        CategoryEntity(
            id = "cat_exp_entertainment",
            name = "娱乐",
            type = TransactionType.EXPENSE,
            iconKey = "sports_esports",
            colorHex = "#5E35B1",
            sortOrder = 5,
            createdAt = now,
            updatedAt = now
        ),
        CategoryEntity(
            id = "cat_exp_housing",
            name = "居家",
            type = TransactionType.EXPENSE,
            iconKey = "home",
            colorHex = "#00897B",
            sortOrder = 6,
            createdAt = now,
            updatedAt = now
        ),
        CategoryEntity(
            id = "cat_exp_medical",
            name = "医疗",
            type = TransactionType.EXPENSE,
            iconKey = "local_hospital",
            colorHex = "#E53935",
            sortOrder = 7,
            createdAt = now,
            updatedAt = now
        ),
        CategoryEntity(
            id = "cat_exp_social",
            name = "人情",
            type = TransactionType.EXPENSE,
            iconKey = "card_giftcard",
            colorHex = "#F4511E",
            sortOrder = 8,
            createdAt = now,
            updatedAt = now
        ),
        CategoryEntity(
            id = CAT_EXPENSE_FEE,
            name = "手续费",
            type = TransactionType.EXPENSE,
            iconKey = "receipt_long",
            colorHex = "#6D4C41",
            sortOrder = 9,
            isSystem = true,
            createdAt = now,
            updatedAt = now
        ),
        CategoryEntity(
            id = CAT_EXPENSE_INVEST_LOSS,
            name = "投资亏损",
            type = TransactionType.EXPENSE,
            iconKey = "trending_down",
            colorHex = "#546E7A",
            sortOrder = 10,
            isSystem = true,
            createdAt = now,
            updatedAt = now
        ),
        CategoryEntity(
            id = "cat_exp_other",
            name = "其他支出",
            type = TransactionType.EXPENSE,
            iconKey = "more_horiz",
            colorHex = "#546E7A",
            sortOrder = 11,
            createdAt = now,
            updatedAt = now
        ),
        // Income categories (收入)
        CategoryEntity(
            id = CAT_INCOME_UNCATEGORIZED,
            name = "待分类(收入)",
            type = TransactionType.INCOME,
            iconKey = "help_outline",
            colorHex = "#78909C",
            sortOrder = 100,
            isSystem = true,
            isUncategorized = true,
            createdAt = now,
            updatedAt = now
        ),
        CategoryEntity(
            id = "cat_inc_salary",
            name = "工资",
            type = TransactionType.INCOME,
            iconKey = "payments",
            colorHex = "#2E7D32",
            sortOrder = 101,
            createdAt = now,
            updatedAt = now
        ),
        CategoryEntity(
            id = "cat_inc_bonus",
            name = "奖金",
            type = TransactionType.INCOME,
            iconKey = "emoji_events",
            colorHex = "#388E3C",
            sortOrder = 102,
            createdAt = now,
            updatedAt = now
        ),
        CategoryEntity(
            id = "cat_inc_transfer",
            name = "转账收款",
            type = TransactionType.INCOME,
            iconKey = "account_balance_wallet",
            colorHex = "#00796B",
            sortOrder = 103,
            createdAt = now,
            updatedAt = now
        ),
        CategoryEntity(
            id = "cat_inc_redpacket",
            name = "红包收款",
            type = TransactionType.INCOME,
            iconKey = "redeem",
            colorHex = "#C62828",
            sortOrder = 104,
            createdAt = now,
            updatedAt = now
        ),
        CategoryEntity(
            id = CAT_INCOME_INVEST,
            name = "理财收益",
            type = TransactionType.INCOME,
            iconKey = "trending_up",
            colorHex = "#1565C0",
            sortOrder = 105,
            createdAt = now,
            updatedAt = now
        ),
        CategoryEntity(
            id = "cat_inc_reimburse",
            name = "报销",
            type = TransactionType.INCOME,
            iconKey = "assignment_return",
            colorHex = "#00838F",
            sortOrder = 106,
            createdAt = now,
            updatedAt = now
        ),
        CategoryEntity(
            id = "cat_inc_other",
            name = "其他收入",
            type = TransactionType.INCOME,
            iconKey = "add_circle_outline",
            colorHex = "#455A64",
            sortOrder = 107,
            createdAt = now,
            updatedAt = now
        )
    )

    fun defaultAccounts(now: Long = System.currentTimeMillis()): List<AccountEntity> = listOf(
        AccountEntity(
            id = ACC_ICBC_DEBIT,
            name = "工商银行储蓄卡",
            type = AccountType.DEBIT_CARD,
            institution = "中国工商银行",
            createdAt = now,
            updatedAt = now
        ),
        AccountEntity(
            id = ACC_CMB_DEBIT,
            name = "招商银行储蓄卡",
            type = AccountType.DEBIT_CARD,
            institution = "招商银行",
            createdAt = now,
            updatedAt = now
        ),
        AccountEntity(
            id = ACC_CMB_CREDIT,
            name = "招商银行信用卡",
            type = AccountType.CREDIT_CARD,
            institution = "招商银行",
            creditLimitCents = 20000_00L,
            creditUsedCents = 0L,
            billingDay = 10,
            repaymentDay = 28,
            createdAt = now,
            updatedAt = now
        ),
        AccountEntity(
            id = ACC_WECHAT,
            name = "微信零钱",
            type = AccountType.WECHAT,
            institution = "微信",
            createdAt = now,
            updatedAt = now
        ),
        AccountEntity(
            id = ACC_ALIPAY,
            name = "支付宝余额",
            type = AccountType.ALIPAY,
            institution = "支付宝",
            createdAt = now,
            updatedAt = now
        ),
        AccountEntity(
            id = ACC_HUABEI,
            name = "支付宝花呗",
            type = AccountType.CREDIT_CARD,
            institution = "支付宝",
            creditLimitCents = 10000_00L,
            creditUsedCents = 0L,
            billingDay = 1,
            repaymentDay = 9,
            createdAt = now,
            updatedAt = now
        ),
        AccountEntity(
            id = ACC_CASH,
            name = "现金",
            type = AccountType.CASH,
            institution = "现金",
            createdAt = now,
            updatedAt = now
        )
    )

    fun defaultTags(now: Long = System.currentTimeMillis()): List<TagEntity> = listOf(
        TagEntity(id = "tag_travel", name = "旅行", colorHex = "#00897B", createdAt = now, updatedAt = now),
        TagEntity(id = "tag_reimburse", name = "待报销", colorHex = "#1E88E5", createdAt = now, updatedAt = now),
        TagEntity(id = "tag_split", name = "AA分摊", colorHex = "#8E24AA", createdAt = now, updatedAt = now)
    )

    fun defaultParseRules(now: Long = System.currentTimeMillis()): List<ParseRuleEntity> = listOf(
        ParseRuleEntity(
            id = "rule_icbc_expense_builtin",
            name = "工商银行支出模板",
            packageName = "com.icbc",
            source = DataSource.ICBC_APP,
            direction = TransactionType.EXPENSE,
            institution = "中国工商银行",
            contentRegex = "(?:尾号(\\d{4})).*?(?:支出|消费|扣款|转出).*?([0-9,]+\\.\\d{1,2}|[0-9,]+)元(?:.*?余额([0-9,]+\\.\\d{1,2})元)?",
            amountGroup = 2,
            merchantGroup = 0,
            cardLast4Group = 1,
            balanceGroup = 3,
            priority = 10,
            isBuiltIn = true,
            createdAt = now,
            updatedAt = now
        ),
        ParseRuleEntity(
            id = "rule_icbc_income_builtin",
            name = "工商银行收入模板",
            packageName = "com.icbc",
            source = DataSource.ICBC_APP,
            direction = TransactionType.INCOME,
            institution = "中国工商银行",
            contentRegex = "(?:尾号(\\d{4})).*?(?:收入|转入|到账|入账).*?([0-9,]+\\.\\d{1,2}|[0-9,]+)元(?:.*?余额([0-9,]+\\.\\d{1,2})元)?",
            amountGroup = 2,
            merchantGroup = 0,
            cardLast4Group = 1,
            balanceGroup = 3,
            priority = 11,
            isBuiltIn = true,
            createdAt = now,
            updatedAt = now
        ),
        ParseRuleEntity(
            id = "rule_cmb_expense_builtin",
            name = "招商银行支出模板",
            packageName = "cmb.pb",
            source = DataSource.CMB_APP,
            direction = TransactionType.EXPENSE,
            institution = "招商银行",
            contentRegex = "(?:尾号|账户)(\\d{4}).*?(?:消费|支出|扣款|转出|支付).*?(?:人民币|RMB|¥|￥)?\\s*([0-9,]+\\.\\d{1,2}|[0-9,]+)元?(?:.*?余额(?:人民币)?([0-9,]+\\.\\d{1,2}))?",
            amountGroup = 2,
            merchantGroup = 0,
            cardLast4Group = 1,
            balanceGroup = 3,
            priority = 12,
            isBuiltIn = true,
            createdAt = now,
            updatedAt = now
        ),
        ParseRuleEntity(
            id = "rule_cmb_income_builtin",
            name = "招商银行收入模板",
            packageName = "cmb.pb",
            source = DataSource.CMB_APP,
            direction = TransactionType.INCOME,
            institution = "招商银行",
            contentRegex = "(?:尾号|账户)(\\d{4}).*?(?:转入|入账|收款|到账|代发).*?(?:人民币|RMB|¥|￥)?\\s*([0-9,]+\\.\\d{1,2}|[0-9,]+)元?(?:.*?余额(?:人民币)?([0-9,]+\\.\\d{1,2}))?",
            amountGroup = 2,
            merchantGroup = 0,
            cardLast4Group = 1,
            balanceGroup = 3,
            priority = 13,
            isBuiltIn = true,
            createdAt = now,
            updatedAt = now
        ),
        ParseRuleEntity(
            id = "rule_wechat_pay_builtin",
            name = "微信支付支出模板",
            packageName = "com.tencent.mm",
            source = DataSource.WECHAT_NOTIFY,
            direction = TransactionType.EXPENSE,
            institution = "微信",
            contentRegex = "(?:向([^，。\\s]+?)付款|微信支付(?:凭证|通知).*?)[^0-9]*([0-9,]+\\.\\d{2})元?",
            amountGroup = 2,
            merchantGroup = 1,
            priority = 14,
            isBuiltIn = true,
            createdAt = now,
            updatedAt = now
        ),
        ParseRuleEntity(
            id = "rule_alipay_pay_builtin",
            name = "支付宝支出模板",
            packageName = "com.eg.android.AlipayGphone",
            source = DataSource.ALIPAY_NOTIFY,
            direction = TransactionType.EXPENSE,
            institution = "支付宝",
            contentRegex = "(?:你已成功向([^，。\\s]+?)付款|支出|付款|消费)[^0-9]*([0-9,]+\\.\\d{2})元?",
            amountGroup = 2,
            merchantGroup = 1,
            priority = 15,
            isBuiltIn = true,
            createdAt = now,
            updatedAt = now
        ),
        ParseRuleEntity(
            id = "rule_unionpay_pay_builtin",
            name = "云闪付交易模板",
            packageName = "com.unionpay",
            source = DataSource.UNIONPAY_NOTIFY,
            direction = TransactionType.EXPENSE,
            institution = "云闪付",
            contentRegex = "(?:尾号(\\d{4})).*?(?:消费|付款|支出)[^0-9]*([0-9,]+\\.\\d{1,2})元?",
            amountGroup = 2,
            merchantGroup = 0,
            cardLast4Group = 1,
            priority = 16,
            isBuiltIn = true,
            createdAt = now,
            updatedAt = now
        )
    )
}

@Singleton
class DatabaseSeeder @Inject constructor(
    private val db: HowMuchDatabase
) {
    private val mutex = Mutex()
    @Volatile
    private var seeded = false

    suspend fun ensureSeeded() {
        if (seeded) return
        mutex.withLock {
            if (seeded) return
            val now = System.currentTimeMillis()
            if (db.categoryDao().getAllRaw().isEmpty()) {
                db.categoryDao().upsertAll(SeedData.defaultCategories(now))
            }
            if (db.accountDao().getAllRaw().isEmpty()) {
                db.accountDao().upsertAll(SeedData.defaultAccounts(now))
            }
            if (db.tagDao().getAllRaw().isEmpty()) {
                db.tagDao().upsertAllTags(SeedData.defaultTags(now))
            }
            if (db.parseRuleDao().getAllRaw().isEmpty()) {
                db.parseRuleDao().upsertAll(SeedData.defaultParseRules(now))
            }
            if (db.categoryDao().getById(SeedData.CAT_EXPENSE_INVEST_LOSS) == null) {
                db.categoryDao().upsert(
                    CategoryEntity(
                        id = SeedData.CAT_EXPENSE_INVEST_LOSS,
                        name = "投资亏损",
                        type = TransactionType.EXPENSE,
                        iconKey = "trending_down",
                        colorHex = "#546E7A",
                        sortOrder = 10,
                        isSystem = true,
                        createdAt = now,
                        updatedAt = now
                    )
                )
            }
            seeded = true
        }
    }
}
