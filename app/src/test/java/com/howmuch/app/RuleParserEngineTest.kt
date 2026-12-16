package com.howmuch.app

import com.howmuch.app.data.local.entity.ParseRuleEntity
import com.howmuch.app.domain.engine.RuleParserEngine
import com.howmuch.app.domain.model.DataSource
import com.howmuch.app.domain.model.RawEventInput
import com.howmuch.app.domain.model.TransactionType
import com.howmuch.app.domain.model.TransferSubType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class RuleParserEngineTest {
    private val engine = RuleParserEngine()

    @Test
    fun parsesIcbcExpenseAndBalance() {
        val parsed = engine.parse(
            RawEventInput(
                source = DataSource.ICBC_APP,
                packageName = "com.icbc",
                rawTitle = "动账通知",
                rawContent = "您尾号1234卡12月16日10:05支出(财付通-瑞幸咖啡)18.00元，余额12,345.67元。",
                occurredAt = 1_700_000_000_000L
            )
        )
        assertNotNull(parsed)
        assertEquals(TransactionType.EXPENSE, parsed!!.direction)
        assertEquals(1800L, parsed.baseAmountCents)
        assertEquals("1234", parsed.cardLast4)
        assertEquals(1234567L, parsed.reportedBalanceCents)
        assertEquals("财付通-瑞幸咖啡", parsed.merchant)
        assertEquals("财付通", parsed.channelLinkHint)
    }

    @Test
    fun parsesIcbcIncomeDistinctFromExpense() {
        val parsed = engine.parse(
            RawEventInput(
                source = DataSource.ICBC_APP,
                packageName = "com.icbc",
                rawTitle = "工行入账提醒",
                rawContent = "您尾号1234储蓄卡12月16日收入(工资)12,000.00元，当前余额24,345.67元。",
                occurredAt = 1_700_000_000_000L
            )
        )
        assertNotNull(parsed)
        assertEquals(TransactionType.INCOME, parsed!!.direction)
        assertEquals(1_200_000L, parsed.baseAmountCents)
        assertEquals(2_434_567L, parsed.reportedBalanceCents)
    }

    @Test
    fun parsesCmbDebitAndCreditAndForeignCurrency() {
        val debit = engine.parse(
            RawEventInput(
                source = DataSource.CMB_APP,
                packageName = "com.cmbchina.pb",
                rawTitle = "招商银行动账提醒",
                rawContent = "您账户8888于12月16日消费人民币18.00元，商户：财付通-瑞幸咖啡，当前余额12345.67元。",
                occurredAt = 1_700_000_000_000L
            )
        )
        assertNotNull(debit)
        assertEquals(TransactionType.EXPENSE, debit!!.direction)
        assertEquals(1800L, debit.baseAmountCents)
        assertEquals("8888", debit.cardLast4)
        assertEquals(1234567L, debit.reportedBalanceCents)

        val fxCredit = engine.parse(
            RawEventInput(
                source = DataSource.CMB_APP,
                packageName = "com.cmbchina.pb",
                rawTitle = "招行信用卡消费",
                rawContent = "您尾号5678招行信用卡消费USD 19.99（OPENAI *CHATGPT），折合人民币144.80元，当前可用额度18,355.20元。",
                occurredAt = 1_700_000_000_000L
            )
        )
        assertNotNull(fxCredit)
        assertEquals(TransactionType.EXPENSE, fxCredit!!.direction)
        assertEquals("USD", fxCredit.originalCurrency)
        assertEquals(1999L, fxCredit.originalAmountCents)
        assertEquals(14480L, fxCredit.baseAmountCents)
        assertEquals("5678", fxCredit.cardLast4)
        assertNull(fxCredit.reportedBalanceCents)
    }

    @Test
    fun parsesWeChatWithdrawWithFeeAndAlipayAndUnionPay() {
        val withdraw = engine.parse(
            RawEventInput(
                source = DataSource.WECHAT_NOTIFY,
                packageName = "com.tencent.mm",
                rawTitle = "微信支付",
                rawContent = "零钱提现：提现金额1000.00元，手续费1.00元，提现至招商银行(8888)",
                occurredAt = 1_700_000_000_000L
            )
        )
        assertNotNull(withdraw)
        assertEquals(TransactionType.TRANSFER, withdraw!!.direction)
        assertEquals(TransferSubType.WECHAT_WITHDRAW, withdraw.transferSubType)
        assertEquals(100_000L, withdraw.baseAmountCents)
        assertEquals(100L, withdraw.feeCents)
        assertEquals("8888", withdraw.cardLast4)

        val alipay = engine.parse(
            RawEventInput(
                source = DataSource.ALIPAY_A11Y,
                packageName = "com.eg.android.AlipayGphone",
                rawTitle = "支付宝",
                rawContent = "支付成功 花呗 滴滴出行 28.00元",
                occurredAt = 1_700_000_000_000L
            )
        )
        assertNotNull(alipay)
        assertEquals(TransactionType.EXPENSE, alipay!!.direction)
        assertEquals(2800L, alipay.baseAmountCents)
        assertEquals("支付宝花呗", alipay.accountHint)

        val unionPay = engine.parse(
            RawEventInput(
                source = DataSource.UNIONPAY_NOTIFY,
                packageName = "com.unionpay",
                rawTitle = "云闪付",
                rawContent = "您尾号1234银联卡于12月16日在盒马鲜生消费68.40元",
                occurredAt = 1_700_000_000_000L
            )
        )
        assertNotNull(unionPay)
        assertEquals(6840L, unionPay!!.baseAmountCents)
        assertEquals("盒马鲜生", unionPay.merchant)
        assertEquals("1234", unionPay.cardLast4)
    }

    @Test
    fun ignoresLockscreenPlaceholdersAndOtpSms() {
        assertNull(
            engine.parse(
                RawEventInput(
                    source = DataSource.CMB_APP,
                    packageName = "com.cmbchina.pb",
                    rawTitle = "招商银行",
                    rawContent = "您有一条新消息"
                )
            )
        )
        assertNull(
            engine.parse(
                RawEventInput(
                    source = DataSource.GENERIC_BANK_SMS,
                    packageName = "sms",
                    rawTitle = "95588",
                    rawContent = "【工商银行】您的动态密码验证码为492811，金额18.00元请勿泄露给他人。"
                )
            )
        )
    }

    @Test
    fun respectsUserCustomRuleOverride() {
        val custom = ParseRuleEntity(
            name = "兴业银行测试规则",
            packageName = "com.cib.cibmb",
            source = DataSource.GENERIC_BANK_NOTIFY,
            direction = TransactionType.EXPENSE,
            institution = "兴业银行",
            contentRegex = "尾号(\\d{4}).*?消费([0-9.]+)元.*?商户(.+)",
            amountGroup = 2,
            merchantGroup = 3,
            cardLast4Group = 1,
            balanceGroup = 0,
            priority = 1,
            isBuiltIn = false
        )
        val parsed = engine.parse(
            RawEventInput(
                source = DataSource.GENERIC_BANK_NOTIFY,
                packageName = "com.cib.cibmb",
                rawTitle = "兴业银行",
                rawContent = "尾号4321消费99.50元商户星巴克"
            ),
            customRules = listOf(custom)
        )
        assertNotNull(parsed)
        assertEquals(9950L, parsed!!.baseAmountCents)
        assertEquals("4321", parsed.cardLast4)
        assertEquals("星巴克", parsed.merchant)
    }

    @Test
    fun parsesCmbRealPackageNameCmbPb() {
        val parsed = engine.parse(
            RawEventInput(
                source = DataSource.CMB_APP,
                packageName = "cmb.pb",
                rawTitle = "动账提醒",
                rawContent = "您账户8888于12月16日消费CNY 25.00，余额12320.67元"
            )
        )
        assertNotNull(parsed)
        assertEquals(DataSource.CMB_APP, parsed!!.source)
        assertEquals(TransactionType.EXPENSE, parsed.direction)
        assertEquals(2500L, parsed.baseAmountCents)
        assertEquals("8888", parsed.cardLast4)
        assertEquals(1232067L, parsed.reportedBalanceCents)
    }

    @Test
    fun parsesWeChatPaidShortNoticeAndReceiptNotice() {
        val expense = engine.parse(
            RawEventInput(
                source = DataSource.WECHAT_NOTIFY,
                packageName = "com.tencent.mm",
                rawTitle = "微信支付",
                rawContent = "已支付¥18.00"
            )
        )
        assertNotNull(expense)
        assertEquals(TransactionType.EXPENSE, expense!!.direction)
        assertEquals(1800L, expense.baseAmountCents)

        val income = engine.parse(
            RawEventInput(
                source = DataSource.WECHAT_NOTIFY,
                packageName = "com.tencent.mm",
                rawTitle = "微信支付",
                rawContent = "收款到账通知：收到付款50.00元"
            )
        )
        assertNotNull(income)
        assertEquals(TransactionType.INCOME, income!!.direction)
        assertEquals(5000L, income.baseAmountCents)
    }

    @Test
    fun parsesAlipayTransactionReminderAndIntegerYuan() {
        val decimalExp = engine.parse(
            RawEventInput(
                source = DataSource.ALIPAY_NOTIFY,
                packageName = "com.eg.android.AlipayGphone",
                rawTitle = "交易提醒",
                rawContent = "您有一笔18.00元的支出"
            )
        )
        assertNotNull(decimalExp)
        assertEquals(TransactionType.EXPENSE, decimalExp!!.direction)
        assertEquals(1800L, decimalExp.baseAmountCents)

        val intExp = engine.parse(
            RawEventInput(
                source = DataSource.ALIPAY_NOTIFY,
                packageName = "com.eg.android.AlipayGphone",
                rawTitle = "动账通知",
                rawContent = "扣款18元"
            )
        )
        assertNotNull(intExp)
        assertEquals(TransactionType.EXPENSE, intExp!!.direction)
        assertEquals(1800L, intExp.baseAmountCents)
    }

    @Test
    fun parsesIcbcIntegerYuanWithLongParenthesizedMerchant() {
        val parsed = engine.parse(
            RawEventInput(
                source = DataSource.ICBC_APP,
                packageName = "com.icbc",
                rawTitle = "工行通知",
                rawContent = "您尾号1234卡支出(财付通-深圳市瑞幸咖啡有限公司)18元，余额12345.67元"
            )
        )
        assertNotNull(parsed)
        assertEquals(TransactionType.EXPENSE, parsed!!.direction)
        assertEquals(1800L, parsed.baseAmountCents)
        assertEquals("1234", parsed.cardLast4)
        assertEquals("财付通-深圳市瑞幸咖啡有限公司", parsed.merchant)
        assertEquals(1234567L, parsed.reportedBalanceCents)
    }

    @Test
    fun parsesUnknownPushProxyPackageWithBankAnchor() {
        val parsed = engine.parse(
            RawEventInput(
                source = DataSource.GENERIC_BANK_NOTIFY,
                packageName = "com.vivo.pushservice",
                rawTitle = "招商银行",
                rawContent = "您尾号8888借记卡入账人民币500元，余额12845.67元"
            )
        )
        assertNotNull(parsed)
        assertEquals(TransactionType.INCOME, parsed!!.direction)
        assertEquals(50000L, parsed.baseAmountCents)
        assertEquals("8888", parsed.cardLast4)
        assertEquals(1284567L, parsed.reportedBalanceCents)
    }

    @Test
    fun parsesAutoResourceUnionPayIcbcFullwidthCmbAndAlipay480() {
        // Real user-reported Alipay short notice ("4.8元" / "4.80元")
        val alipay = engine.parse(
            RawEventInput(
                source = DataSource.ALIPAY_NOTIFY,
                packageName = "com.eg.android.AlipayGphone",
                rawTitle = "交易提醒",
                rawContent = "您有一笔4.80元的支出"
            )
        )
        assertNotNull(alipay)
        assertEquals(TransactionType.EXPENSE, alipay!!.direction)
        assertEquals(480L, alipay.baseAmountCents)

        // Community AutoResource UnionPay format
        val unionPay = engine.parse(
            RawEventInput(
                source = DataSource.UNIONPAY_NOTIFY,
                packageName = "com.unionpay",
                rawTitle = "动账提醒",
                rawContent = "您尾号为5581的银行卡于05月01日12:30消费人民币35.00元"
            )
        )
        assertNotNull(unionPay)
        assertEquals(TransactionType.EXPENSE, unionPay!!.direction)
        assertEquals(3500L, unionPay.baseAmountCents)
        assertEquals("5581", unionPay.cardLast4)

        // Community AutoResource wealth/fund income format
        val fundIncome = engine.parse(
            RawEventInput(
                source = DataSource.UNIONPAY_NOTIFY,
                packageName = "com.unionpay",
                rawTitle = "收益到账",
                rawContent = "活期+昨日收益已到账0.42元"
            )
        )
        assertNotNull(fundIncome)
        assertEquals(TransactionType.INCOME, fundIncome!!.direction)
        assertEquals(42L, fundIncome.baseAmountCents)

        // ICBC fullwidth parentheses on com.icbc.im
        val icbcIncome = engine.parse(
            RawEventInput(
                source = DataSource.ICBC_APP,
                packageName = "com.icbc.im",
                rawTitle = "工银e生活",
                rawContent = "您尾号1234卡5月1日10:00收入（工资）8,500.00元，余额25,000.00元"
            )
        )
        assertNotNull(icbcIncome)
        assertEquals(TransactionType.INCOME, icbcIncome!!.direction)
        assertEquals(850000L, icbcIncome.baseAmountCents)
        assertEquals("1234", icbcIncome.cardLast4)
        assertEquals("工资", icbcIncome.merchant)
        assertEquals(2500000L, icbcIncome.reportedBalanceCents)

        // CMB bracket merchant + 掌上生活 card marker
        val cmbExpense = engine.parse(
            RawEventInput(
                source = DataSource.CMB_APP,
                packageName = "cmb.pb",
                rawTitle = "交易通知",
                rawContent = "【拼多多支付-拼多多平台商户】您尾号8888卡消费人民币47.99元"
            )
        )
        assertNotNull(cmbExpense)
        assertEquals(TransactionType.EXPENSE, cmbExpense!!.direction)
        assertEquals(4799L, cmbExpense.baseAmountCents)
        assertEquals("8888", cmbExpense.cardLast4)
        assertEquals("拼多多支付-拼多多平台商户", cmbExpense.merchant)

        val cmbLifeRefund = engine.parse(
            RawEventInput(
                source = DataSource.CMB_APP,
                packageName = "com.cmbchina.ccd.pluto.cmbActivity",
                rawTitle = "掌上生活",
                rawContent = "掌上生活：您尾号8888信用卡退款人民币47.99元"
            )
        )
        assertNotNull(cmbLifeRefund)
        assertEquals(TransactionType.REFUND, cmbLifeRefund!!.direction)
        assertEquals(4799L, cmbLifeRefund.baseAmountCents)
    }

    @Test
    fun parsesUniversalFinancialFallbackAndRejectsCasualWeChatChat() {
        val customAppEvent = engine.parse(
            RawEventInput(
                source = DataSource.GENERIC_BANK_NOTIFY,
                packageName = "com.jd.jrapp",
                rawTitle = "京东金融",
                rawContent = "京东白条消费提醒：本次消费29.90元"
            )
        )
        assertNotNull(customAppEvent)
        assertEquals(TransactionType.EXPENSE, customAppEvent!!.direction)
        assertEquals(2990L, customAppEvent.baseAmountCents)

        val casualChat = engine.parse(
            RawEventInput(
                source = DataSource.WECHAT_NOTIFY,
                packageName = "com.tencent.mm",
                rawTitle = "张三",
                rawContent = "明天带100块钱来吃火锅"
            )
        )
        assertNull(casualChat)
    }

    @Test
    fun parsesBankIncomeMentioningAlipayOrWeChatPayAndCmbSeedRule() {
        val icbcFromAlipay = engine.parse(
            RawEventInput(
                source = DataSource.ICBC_APP,
                packageName = "com.icbc.im",
                rawTitle = "动账通知",
                rawContent = "您尾号1234卡收入(支付宝转账)100.00元，余额5,100.00元"
            )
        )
        assertNotNull(icbcFromAlipay)
        assertEquals(TransactionType.INCOME, icbcFromAlipay!!.direction)
        assertEquals(10000L, icbcFromAlipay.baseAmountCents)
        assertEquals("1234", icbcFromAlipay.cardLast4)
        assertEquals(510000L, icbcFromAlipay.reportedBalanceCents)

        val cmbFromWeChat = engine.parse(
            RawEventInput(
                source = DataSource.CMB_APP,
                packageName = "cmb.pb",
                rawTitle = "招商银行",
                rawContent = "您账户: 8888入账人民币200.00元（微信支付零钱提现）"
            )
        )
        assertNotNull(cmbFromWeChat)
        assertEquals(TransactionType.INCOME, cmbFromWeChat!!.direction)
        assertEquals(20000L, cmbFromWeChat.baseAmountCents)
        assertEquals("8888", cmbFromWeChat.cardLast4)

        val cmbExpenseRule = com.howmuch.app.data.local.SeedData.defaultParseRules()
            .first { it.id == "rule_cmb_expense_builtin" }
        val sampleCmbMsg = "您账户8888消费人民币66.50元，余额1000.00元"
        val regexMatch = Regex(cmbExpenseRule.contentRegex).find(sampleCmbMsg)
        assertNotNull(regexMatch)
        assertEquals("8888", regexMatch!!.groupValues[cmbExpenseRule.cardLast4Group])
        assertEquals("66.50", regexMatch.groupValues[cmbExpenseRule.amountGroup])
        assertEquals("1000.00", regexMatch.groupValues[cmbExpenseRule.balanceGroup])

        val ruleMatched = engine.parse(
            RawEventInput(
                source = DataSource.CMB_APP,
                packageName = "cmb.pb",
                rawTitle = "招商银行",
                rawContent = sampleCmbMsg
            ),
            customRules = listOf(cmbExpenseRule.copy(isBuiltIn = false))
        )
        assertNotNull(ruleMatched)
        assertEquals(6650L, ruleMatched!!.baseAmountCents)
        assertEquals("8888", ruleMatched.cardLast4)
        assertEquals(100000L, ruleMatched.reportedBalanceCents)
    }
}
