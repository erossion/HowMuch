package com.howmuch.app.domain.engine

import com.howmuch.app.data.local.entity.ParseRuleEntity
import com.howmuch.app.domain.model.DataSource
import com.howmuch.app.domain.model.ParsedEvent
import com.howmuch.app.domain.model.RawEventInput
import com.howmuch.app.domain.model.TransactionType
import com.howmuch.app.domain.model.TransferSubType
import java.security.MessageDigest
import java.util.Locale
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.roundToLong

data class RuleTestResult(
    val parsed: ParsedEvent?,
    val matchedRuleName: String,
    val ignoreReason: String? = null
)

data class WeChatNoAmountCue(
    val isRedPacket: Boolean,
    val counterparty: String,
    val rawSummary: String
)

@Singleton
class RuleParserEngine @Inject constructor() {

    private val lockscreenPlaceholders = listOf(
        "您有一条新消息",
        "收到一条新消息",
        "1条新消息",
        "您有新的消息",
        "点击查看详情"
    )

    private val otpKeywords = listOf(
        "验证码", "动态密码", "校验码", "确认码", "动态口令", "登录密码", "防骗提示"
    )

    private val txConfirmKeywords = listOf(
        "支出", "消费", "扣款", "付款", "支付", "转出", "收入", "入账", "到账", "转入", "收款", "收到", "退款", "退货", "提现", "还款", "代发", "收益"
    )

    fun parseWithDiagnostics(
        input: RawEventInput,
        customRules: List<ParseRuleEntity> = emptyList()
    ): RuleTestResult {
        val combined = listOf(input.rawTitle, input.rawContent)
            .filter { it.isNotBlank() }
            .joinToString(" ")
            .replace('\n', ' ')
            .replace(Regex("\\s+"), " ")
            .trim()

        if (combined.isBlank()) {
            return RuleTestResult(null, "无", "内容为空")
        }

        val hasAmountCue = extractCentsFromText(combined) != null
        if (!hasAmountCue && lockscreenPlaceholders.any { combined.contains(it) }) {
            return RuleTestResult(null, "锁屏脱敏过滤", "锁屏脱敏占位文本，不含有效金额")
        }

        if (otpKeywords.any { combined.contains(it) } && txConfirmKeywords.none { combined.contains(it) }) {
            return RuleTestResult(null, "验证码过滤", "疑似验证码/安全提示，非动账记录")
        }

        // 1. User custom rules first (non-built-in, enabled, sorted by priority)
        val userRules = customRules
            .filter { it.enabled && !it.isBuiltIn }
            .sortedBy { it.priority }
        for (rule in userRules) {
            tryMatchCustomRule(rule, input, combined)?.let { parsed ->
                return RuleTestResult(parsed, "自定义规则: ${rule.name}")
            }
        }

        // 2. Built-in specialized parsers: check explicit packageName / DataSource FIRST
        val isExplicitOrSms = input.packageName == "sms" ||
            input.source == DataSource.GENERIC_BANK_SMS ||
            input.source == DataSource.GENERIC_BANK_NOTIFY

        val specialized = when {
            input.source == DataSource.WECHAT_NOTIFY || input.source == DataSource.WECHAT_A11Y ||
                input.packageName == "com.tencent.mm" ->
                parseWeChat(input, combined)

            input.source == DataSource.ALIPAY_NOTIFY || input.source == DataSource.ALIPAY_A11Y ||
                input.packageName == "com.eg.android.AlipayGphone" ->
                parseAlipay(input, combined)

            input.source == DataSource.UNIONPAY_NOTIFY || input.source == DataSource.UNIONPAY_A11Y ||
                input.packageName == "com.unionpay" || input.packageName.startsWith("com.unionpay.") ->
                parseUnionPay(input, combined)

            input.source == DataSource.ICBC_APP || input.source == DataSource.ICBC_SMS ||
                input.packageName == "com.icbc" || input.packageName.startsWith("com.icbc.") ||
                (isExplicitOrSms && (combined.contains("工商银行") || combined.contains("工银") || combined.contains("95588"))) ->
                parseIcbc(input, combined)

            input.source == DataSource.CMB_APP || input.source == DataSource.CMB_SMS ||
                input.packageName == "cmb.pb" || input.packageName.startsWith("cmb.") ||
                input.packageName == "com.cmbchina.pb" || input.packageName.contains("cmbchina") ||
                (isExplicitOrSms && (combined.contains("招商银行") || combined.contains("招行") || combined.contains("掌上生活") || combined.contains("95555"))) ->
                parseCmb(input, combined)

            combined.contains("云闪付") ->
                parseUnionPay(input, combined)

            combined.contains("工商银行") || combined.contains("工银信使") || combined.contains("95588") ->
                parseIcbc(input, combined)

            combined.contains("招商银行") || combined.contains("招行") || combined.contains("掌上生活") || combined.contains("95555") ->
                parseCmb(input, combined)

            else -> null
        }

        if (specialized != null) {
            return RuleTestResult(enrichInvestmentTargets(specialized, combined), "内置专项规则 (${specialized.source.displayName})")
        }

        // 3. Enabled DB built-in rules (if user customized any)
        val dbBuiltIn = customRules
            .filter { it.enabled && it.isBuiltIn }
            .sortedBy { it.priority }
        for (rule in dbBuiltIn) {
            tryMatchCustomRule(rule, input, combined)?.let { parsed ->
                return RuleTestResult(enrichInvestmentTargets(parsed, combined), "规则模板: ${rule.name}")
            }
        }

        // 4. Generic bank fallback
        val fallback = parseGenericBankFallback(input, combined)
        if (fallback != null) {
            return RuleTestResult(enrichInvestmentTargets(fallback, combined), "通用银行兜底规则")
        }

        // 5. Universal financial semantic fallback (captures monitored/custom apps cleanly)
        val universal = parseUniversalFinancialFallback(input, combined)
        if (universal != null) {
            return RuleTestResult(enrichInvestmentTargets(universal, combined), "通用金融语义识别")
        }

        return RuleTestResult(null, "未匹配", "未检测到可识别的金融交易要素")
    }

    fun parse(input: RawEventInput, customRules: List<ParseRuleEntity> = emptyList()): ParsedEvent? =
        parseWithDiagnostics(input, customRules).parsed

    fun detectWeChatNoAmountEvent(input: RawEventInput): WeChatNoAmountCue? {
        if (input.packageName != "com.tencent.mm" && input.source != DataSource.WECHAT_NOTIFY) {
            return null
        }
        val combined = listOf(input.rawTitle, input.rawContent)
            .filter { it.isNotBlank() }
            .joinToString(" ")
            .replace('\n', ' ')
            .replace(Regex("\\s+"), " ")
            .trim()
        if (combined.isBlank()) return null
        if (extractCentsFromText(combined) != null) return null

        val isRedPacket = combined.contains("[微信红包]") ||
            combined.contains("发来一个红包") ||
            (combined.contains("微信红包") && combined.contains("恭喜发财"))
        val isTransfer = combined.contains("[转账]") ||
            combined.contains("向你转账") ||
            combined.contains("收到一笔转账") ||
            combined.contains("转账给你")
        if (!isRedPacket && !isTransfer) return null

        val cleanTitle = input.rawTitle.trim()
            .takeIf { it.isNotBlank() && it != "微信" && it != "WeChat" && it != "微信支付" }
        val senderFromBody = Regex("^([^:：\\[\\]]{1,24})\\s*[:：]").find(input.rawContent.trim())
            ?.groupValues?.getOrNull(1)?.trim()
            ?.takeIf { it.isNotBlank() && it != "微信" && !it.startsWith("[") }
        val counterparty = (cleanTitle ?: senderFromBody ?: "微信好友")
            .replace(Regex("^\\[\\d+条\\]"), "")
            .trim()
            .ifBlank { "微信好友" }

        return WeChatNoAmountCue(
            isRedPacket = isRedPacket,
            counterparty = counterparty,
            rawSummary = combined.take(120)
        )
    }

    private fun enrichInvestmentTargets(parsed: ParsedEvent, combined: String): ParsedEvent {
        if (parsed.transferSubType != TransferSubType.INVESTMENT_TRANSFER) return parsed
        val isRedeemOrOutflow = combined.contains("赎回") ||
            combined.contains("出金") ||
            combined.contains("银期转出") ||
            combined.contains("转银行") ||
            combined.contains("朝朝宝转出") ||
            combined.contains("已转出") ||
            (combined.contains("转入") && (combined.contains("储蓄卡") || combined.contains("尾号") || combined.contains("银行卡")) &&
                !combined.contains("转入期货") && !combined.contains("转入理财") && !combined.contains("转入基金") && !combined.contains("朝朝宝转入"))
        return if (isRedeemOrOutflow) {
            parsed.copy(
                accountHint = "投资理财",
                targetAccountHint = parsed.institution ?: "招商银行"
            )
        } else {
            parsed.copy(
                targetAccountHint = "投资理财"
            )
        }
    }

    private fun tryMatchCustomRule(
        rule: ParseRuleEntity,
        input: RawEventInput,
        combined: String
    ): ParsedEvent? {
        if (rule.packageName != "*" && rule.packageName.isNotBlank() &&
            !input.packageName.equals(rule.packageName, ignoreCase = true)
        ) {
            return null
        }
        if (rule.titleRegex.isNotBlank()) {
            val titleRe = runCatching { Regex(rule.titleRegex) }.getOrNull() ?: return null
            if (!titleRe.containsMatchIn(input.rawTitle)) return null
        }
        val contentRe = runCatching { Regex(rule.contentRegex) }.getOrNull() ?: return null
        val match = contentRe.find(combined) ?: return null

        val amountStr = match.groupValues.getOrNull(rule.amountGroup) ?: return null
        val cents = parseYuanStringToCents(amountStr) ?: return null
        if (cents <= 0L) return null

        val merchant = if (rule.merchantGroup > 0) {
            match.groupValues.getOrNull(rule.merchantGroup)?.trim()?.takeIf { it.isNotBlank() }
        } else null
        val last4 = if (rule.cardLast4Group > 0) {
            match.groupValues.getOrNull(rule.cardLast4Group)?.trim()?.takeIf { it.matches(Regex("\\d{4}")) }
        } else extractCardLast4(combined)
        val balance = if (rule.balanceGroup > 0) {
            match.groupValues.getOrNull(rule.balanceGroup)?.let { parseYuanStringToCents(it) }
        } else extractBalanceCents(combined)

        return ParsedEvent(
            source = input.source,
            packageName = input.packageName,
            direction = rule.direction,
            transferSubType = rule.transferSubType,
            originalAmountCents = cents,
            originalCurrency = "CNY",
            exchangeRate = 1.0,
            baseAmountCents = cents,
            merchant = merchant,
            cardLast4 = last4,
            institution = rule.institution.ifBlank { null },
            channelLinkHint = detectChannelLinkHint(combined),
            reportedBalanceCents = balance,
            occurredAt = input.occurredAt,
            confidence = 92,
            rawTitle = input.rawTitle,
            rawContent = input.rawContent,
            fingerprint = computeFingerprint(input.source, rule.direction, cents, combined, input.occurredAt)
        )
    }

    private fun parseIcbc(input: RawEventInput, text: String): ParsedEvent? {
        val last4 = extractCardLast4(text)
        val balance = extractBalanceCents(text)
        val direction = detectDirection(text) ?: return null
        val currencyAmount = extractCurrencyAndBase(text) ?: return null

        val parenMerchant = Regex("(?:支出|消费|收入|转入|转出|扣款|入账|退款)\\s*[（(]([^）)]+)[）)]")
            .find(text)?.groupValues?.getOrNull(1)?.trim()
        val merchant = parenMerchant ?: extractGenericMerchant(text)
        val transferSubType = detectTransferSubType(text, direction, "中国工商银行")

        val source = if (input.source == DataSource.ICBC_SMS || input.source == DataSource.GENERIC_BANK_SMS) {
            DataSource.ICBC_SMS
        } else {
            DataSource.ICBC_APP
        }

        val confidence = if (last4 != null && currencyAmount.baseCents > 0L) 94 else 82

        return ParsedEvent(
            source = source,
            packageName = input.packageName,
            direction = direction,
            transferSubType = transferSubType,
            originalAmountCents = currencyAmount.originalCents,
            originalCurrency = currencyAmount.originalCurrency,
            exchangeRate = currencyAmount.exchangeRate,
            baseAmountCents = currencyAmount.baseCents,
            merchant = merchant,
            cardLast4 = last4,
            institution = "中国工商银行",
            channelLinkHint = detectChannelLinkHint(text),
            reportedBalanceCents = balance,
            occurredAt = input.occurredAt,
            confidence = confidence,
            rawTitle = input.rawTitle,
            rawContent = input.rawContent,
            fingerprint = computeFingerprint(source, direction, currencyAmount.baseCents, text, input.occurredAt)
        )
    }

    private fun parseCmb(input: RawEventInput, text: String): ParsedEvent? {
        val last4 = extractCardLast4(text)
        val isCreditCard = text.contains("信用卡") ||
            text.contains("可用额度") ||
            text.contains("掌上生活") ||
            input.packageName == "com.cmbchina.ccd.pluto.cmbActivity"
        val balance = if (isCreditCard) null else extractBalanceCents(text)
        val direction = detectDirection(text) ?: return null
        val currencyAmount = extractCurrencyAndBase(text) ?: return null

        val cmbMerchant = Regex("(?:商户|附言|交易对方|备注)[：:]\\s*([^，。,\\s(]+)")
            .find(text)?.groupValues?.getOrNull(1)?.trim()
            ?: Regex("【([^】]{2,40})】").findAll(text)
                .map { it.groupValues[1].trim() }
                .firstOrNull { !it.contains("招商银行") && !it.contains("掌上生活") }
            ?: Regex("[（(]([^（）()]{2,30})[）)]").findAll(text)
                .map { it.groupValues[1].trim() }
                .firstOrNull { !it.contains("尾号") && !it.contains("人民币") && !it.matches(Regex("\\d{4}")) }

        val transferSubType = detectTransferSubType(text, direction, "招商银行")
        val source = if (input.source == DataSource.CMB_SMS || input.source == DataSource.GENERIC_BANK_SMS) {
            DataSource.CMB_SMS
        } else {
            DataSource.CMB_APP
        }

        val confidence = if ((last4 != null || isCreditCard) && currencyAmount.baseCents > 0L) 94 else 84

        return ParsedEvent(
            source = source,
            packageName = input.packageName,
            direction = direction,
            transferSubType = transferSubType,
            originalAmountCents = currencyAmount.originalCents,
            originalCurrency = currencyAmount.originalCurrency,
            exchangeRate = currencyAmount.exchangeRate,
            baseAmountCents = currencyAmount.baseCents,
            merchant = cmbMerchant,
            cardLast4 = last4,
            institution = "招商银行",
            accountHint = if (isCreditCard) "招商银行信用卡" else "招商银行储蓄卡",
            channelLinkHint = detectChannelLinkHint(text),
            reportedBalanceCents = balance,
            occurredAt = input.occurredAt,
            confidence = confidence,
            rawTitle = input.rawTitle,
            rawContent = input.rawContent,
            fingerprint = computeFingerprint(source, direction, currencyAmount.baseCents, text, input.occurredAt)
        )
    }

    private fun parseWeChat(input: RawEventInput, text: String): ParsedEvent? {
        // Ignore pure chat messages without financial markers
        val wechatFinancialMarkers = listOf(
            "微信支付", "微信收款", "付款", "零钱", "提现", "转账", "红包", "收款", "退款",
            "支付成功", "已支付", "已收钱", "收钱", "已存入零钱", "扣款", "消费",
            "账单", "服务通知", "到账", "入账", "支出"
        )
        val isBankOfficialNotice = text.contains("银行") && text.contains("尾号")
        if (wechatFinancialMarkers.none { text.contains(it) } && !isBankOfficialNotice) return null

        // Special handling: WeChat withdrawal with fee
        if (text.contains("提现")) {
            val amountCents = Regex("提现(?:金额)?[：:]?\\s*(?:¥|￥|RMB|CNY)?\\s*([0-9,]+\\.\\d{1,2}|[0-9,]+)\\s*元?")
                .find(text)?.groupValues?.getOrNull(1)?.let { parseYuanStringToCents(it) }
                ?: extractCentsFromText(text)
                ?: return null
            val feeCents = Regex("手续费[：:]?\\s*(?:¥|￥|RMB|CNY)?\\s*([0-9,]+\\.\\d{1,2}|[0-9,]+)\\s*元?")
                .find(text)?.groupValues?.getOrNull(1)?.let { parseYuanStringToCents(it) } ?: 0L
            val targetLast4 = extractCardLast4(text)
            val targetBank = when {
                text.contains("招商银行") || text.contains("招行") -> "招商银行"
                text.contains("工商银行") || text.contains("工行") -> "工商银行"
                else -> null
            }
            return ParsedEvent(
                source = input.source,
                packageName = input.packageName,
                direction = TransactionType.TRANSFER,
                transferSubType = TransferSubType.WECHAT_WITHDRAW,
                originalAmountCents = amountCents,
                baseAmountCents = amountCents,
                feeCents = feeCents,
                merchant = "微信零钱提现",
                cardLast4 = targetLast4,
                institution = "微信",
                accountHint = "微信零钱",
                targetAccountHint = targetBank,
                channelLinkHint = "微信提现",
                occurredAt = input.occurredAt,
                confidence = 95,
                rawTitle = input.rawTitle,
                rawContent = input.rawContent,
                fingerprint = computeFingerprint(input.source, TransactionType.TRANSFER, amountCents, text, input.occurredAt)
            )
        }

        val direction = detectWeChatDirection(text) ?: return null
        val currencyAmount = extractCurrencyAndBase(text) ?: return null
        val merchant = extractWeChatMerchant(text, direction)
        val last4 = extractCardLast4(text)
        val payMethodHint = extractPaymentMethodHint(text)
        val isPersonalTransferOrRedPacket =
            (text.contains("转账") || text.contains("红包")) && !text.contains("零钱通")
        val confidence = when {
            currencyAmount.baseCents <= 0L -> 40
            isPersonalTransferOrRedPacket -> 88
            merchant != null -> 95
            else -> 82
        }

        return ParsedEvent(
            source = input.source,
            packageName = input.packageName,
            direction = direction,
            transferSubType = detectTransferSubType(text, direction, "微信"),
            originalAmountCents = currencyAmount.originalCents,
            originalCurrency = currencyAmount.originalCurrency,
            exchangeRate = currencyAmount.exchangeRate,
            baseAmountCents = currencyAmount.baseCents,
            merchant = merchant,
            cardLast4 = last4,
            institution = if (last4 != null) detectBankInstitution(text) ?: "微信" else "微信",
            accountHint = payMethodHint ?: "微信零钱".takeIf { text.contains("零钱") },
            channelLinkHint = "财付通",
            occurredAt = input.occurredAt,
            confidence = confidence,
            rawTitle = input.rawTitle,
            rawContent = input.rawContent,
            fingerprint = computeFingerprint(input.source, direction, currencyAmount.baseCents, text, input.occurredAt)
        )
    }

    private fun parseAlipay(input: RawEventInput, text: String): ParsedEvent? {
        val markers = listOf(
            "支付宝", "花呗", "余额宝", "付款", "收款", "退款", "转账", "消费",
            "支付成功", "已支付", "支出", "收入", "扣款", "动账", "账单",
            "到账", "入账", "支付", "元", "¥", "￥"
        )
        if (markers.none { text.contains(it) }) return null

        val direction = when {
            text.contains("退款") -> TransactionType.REFUND
            text.contains("余额宝转入") || text.contains("转入余额宝") ||
                text.contains("余额宝转出") || text.contains("充值") || text.contains("提现") ->
                TransactionType.TRANSFER
            text.contains("收款") || text.contains("向你转账") || text.contains("已转入你") ||
                text.contains("收钱") || text.contains("收入") ||
                text.contains("到账") || text.contains("入账") || text.contains("转入") ->
                TransactionType.INCOME
            text.contains("付款") || text.contains("消费") || text.contains("支出") ||
                text.contains("扣款") || text.contains("已支付") ||
                text.contains("花呗") || text.contains("支付成功") || text.contains("支付") ->
                TransactionType.EXPENSE
            else -> detectDirection(text)
        } ?: return null

        val currencyAmount = extractCurrencyAndBase(text) ?: return null
        val merchant = Regex("向([^，。\\s]+?)付款").find(text)?.groupValues?.getOrNull(1)?.trim()
            ?: Regex("来自([^，。\\s的]+?)(?:的)?(?:转账|收款|退款)").find(text)?.groupValues?.getOrNull(1)?.trim()
            ?: Regex("(?:商户|收款方|付款方)[：:]\\s*([^，。\\s]+)").find(text)?.groupValues?.getOrNull(1)?.trim()
            ?: extractGenericMerchant(text)
        val last4 = extractCardLast4(text)
        val payHint = when {
            text.contains("花呗") -> "支付宝花呗"
            last4 != null -> detectBankInstitution(text)
            else -> "支付宝余额".takeIf { text.contains("支付宝余额") || text.contains("付款方式：余额") }
        }

        return ParsedEvent(
            source = input.source,
            packageName = input.packageName,
            direction = direction,
            transferSubType = detectTransferSubType(text, direction, "支付宝"),
            originalAmountCents = currencyAmount.originalCents,
            originalCurrency = currencyAmount.originalCurrency,
            exchangeRate = currencyAmount.exchangeRate,
            baseAmountCents = currencyAmount.baseCents,
            merchant = merchant,
            cardLast4 = last4,
            institution = detectBankInstitution(text) ?: "支付宝",
            accountHint = payHint,
            channelLinkHint = "支付宝",
            occurredAt = input.occurredAt,
            confidence = if (merchant != null) 93 else 84,
            rawTitle = input.rawTitle,
            rawContent = input.rawContent,
            fingerprint = computeFingerprint(input.source, direction, currencyAmount.baseCents, text, input.occurredAt)
        )
    }

    private fun parseUnionPay(input: RawEventInput, text: String): ParsedEvent? {
        val direction = detectDirection(text) ?: return null
        val currencyAmount = extractCurrencyAndBase(text) ?: return null
        val last4 = extractCardLast4(text)
        val merchant = Regex("在([^，。\\s]+?)(?:消费|付款|支出)").find(text)?.groupValues?.getOrNull(1)?.trim()
            ?: extractGenericMerchant(text)

        return ParsedEvent(
            source = input.source,
            packageName = input.packageName,
            direction = direction,
            transferSubType = detectTransferSubType(text, direction, "云闪付"),
            originalAmountCents = currencyAmount.originalCents,
            originalCurrency = currencyAmount.originalCurrency,
            exchangeRate = currencyAmount.exchangeRate,
            baseAmountCents = currencyAmount.baseCents,
            merchant = merchant,
            cardLast4 = last4,
            institution = detectBankInstitution(text) ?: "云闪付",
            channelLinkHint = "银联",
            occurredAt = input.occurredAt,
            confidence = 90,
            rawTitle = input.rawTitle,
            rawContent = input.rawContent,
            fingerprint = computeFingerprint(input.source, direction, currencyAmount.baseCents, text, input.occurredAt)
        )
    }

    private fun parseGenericBankFallback(input: RawEventInput, text: String): ParsedEvent? {
        val hasBankCue = text.contains("银行") || text.contains("尾号") || text.contains("储蓄卡") || text.contains("信用卡")
        if (!hasBankCue) return null
        val direction = detectDirection(text) ?: return null
        val currencyAmount = extractCurrencyAndBase(text) ?: return null
        val last4 = extractCardLast4(text)
        val balance = extractBalanceCents(text)
        val source = if (input.source == DataSource.GENERIC_BANK_SMS || input.source == DataSource.ICBC_SMS || input.source == DataSource.CMB_SMS) {
            DataSource.GENERIC_BANK_SMS
        } else {
            DataSource.GENERIC_BANK_NOTIFY
        }
        return ParsedEvent(
            source = source,
            packageName = input.packageName,
            direction = direction,
            transferSubType = detectTransferSubType(text, direction, null),
            originalAmountCents = currencyAmount.originalCents,
            originalCurrency = currencyAmount.originalCurrency,
            exchangeRate = currencyAmount.exchangeRate,
            baseAmountCents = currencyAmount.baseCents,
            merchant = extractGenericMerchant(text),
            cardLast4 = last4,
            institution = detectBankInstitution(text),
            channelLinkHint = detectChannelLinkHint(text),
            reportedBalanceCents = balance,
            occurredAt = input.occurredAt,
            confidence = if (last4 != null) 82 else 68,
            rawTitle = input.rawTitle,
            rawContent = input.rawContent,
            fingerprint = computeFingerprint(source, direction, currencyAmount.baseCents, text, input.occurredAt)
        )
    }

    private fun parseUniversalFinancialFallback(input: RawEventInput, text: String): ParsedEvent? {
        if (input.packageName == "com.tencent.mm") {
            val strongWechatMarkers = listOf("微信支付", "微信收款", "零钱", "银行", "尾号", "余额", "服务通知")
            if (strongWechatMarkers.none { text.contains(it) }) return null
        }
        val direction = detectDirection(text) ?: detectWeChatDirection(text) ?: return null
        val hasCurrencyCue = text.contains("¥") || text.contains("￥") || text.contains("元") ||
            text.contains("人民币") || text.contains("RMB") || text.contains("CNY") ||
            Regex("\\d+\\.\\d{2}").containsMatchIn(text)
        if (!hasCurrencyCue) return null
        val currencyAmount = extractCurrencyAndBase(text) ?: return null
        val last4 = extractCardLast4(text)
        val balance = extractBalanceCents(text)
        val source = if (input.source == DataSource.GENERIC_BANK_SMS || input.packageName == "sms") {
            DataSource.GENERIC_BANK_SMS
        } else {
            DataSource.GENERIC_BANK_NOTIFY
        }
        val inferredBank = detectBankInstitution(text)
        return ParsedEvent(
            source = source,
            packageName = input.packageName,
            direction = direction,
            transferSubType = detectTransferSubType(text, direction, inferredBank),
            originalAmountCents = currencyAmount.originalCents,
            originalCurrency = currencyAmount.originalCurrency,
            exchangeRate = currencyAmount.exchangeRate,
            baseAmountCents = currencyAmount.baseCents,
            merchant = extractGenericMerchant(text) ?: input.rawTitle.trim().takeIf { it.isNotBlank() && it.length <= 24 },
            cardLast4 = last4,
            institution = inferredBank,
            accountHint = inferredBank,
            channelLinkHint = detectChannelLinkHint(text),
            reportedBalanceCents = balance,
            occurredAt = input.occurredAt,
            confidence = if (last4 != null) 82 else 78,
            rawTitle = input.rawTitle,
            rawContent = input.rawContent,
            fingerprint = computeFingerprint(source, direction, currencyAmount.baseCents, text, input.occurredAt)
        )
    }

    private fun detectDirection(text: String): TransactionType? {
        val investTransferKeywords = listOf(
            "银期转账", "银期转入", "银期转出", "期货保证金", "期货入金", "期货出金",
            "银证转账", "证券转存", "证券转银行", "理财申购", "理财赎回", "基金申购", "基金赎回",
            "朝朝宝转入", "朝朝宝转出"
        )
        if (investTransferKeywords.any { text.contains(it) } &&
            !text.contains("收益") && !text.contains("分红") && !text.contains("利息")
        ) {
            return TransactionType.TRANSFER
        }
        val withoutPayBrands = text
            .replace("支付宝", "")
            .replace("微信支付", "")
            .replace("支付科技", "")
            .replace("支付平台", "")
        return when {
            text.contains("退款") || text.contains("退货") || text.contains("退回") -> TransactionType.REFUND
            text.contains("已收到还款") || text.contains("信用卡还款") || text.contains("还信用卡") -> TransactionType.TRANSFER
            text.contains("提现") && (text.contains("零钱") || text.contains("微信")) &&
                !text.contains("他行转入") && !text.contains("入账") -> TransactionType.TRANSFER
            text.contains("支出") || text.contains("消费") || text.contains("扣款") ||
                text.contains("转出") || text.contains("已支付") || text.contains("支付成功") ||
                text.contains("付款成功") -> TransactionType.EXPENSE
            text.contains("收入") || text.contains("入账") || text.contains("到账") ||
                text.contains("转入") || text.contains("收款") || text.contains("收到") ||
                text.contains("代发") || text.contains("昨日收益") || text.contains("今日收益") ||
                text.contains("收益") -> TransactionType.INCOME
            withoutPayBrands.contains("付款") || withoutPayBrands.contains("支付") -> TransactionType.EXPENSE
            else -> null
        }
    }

    private fun detectWeChatDirection(text: String): TransactionType? {
        return when {
            text.contains("退款") || text.contains("已退回") -> TransactionType.REFUND
            text.contains("提现") -> TransactionType.TRANSFER
            text.contains("收到") || text.contains("收款") || text.contains("已收钱") ||
                text.contains("向你付款") || text.contains("已存入零钱") ||
                text.contains("到账") || text.contains("入账") || text.contains("转入") -> TransactionType.INCOME
            text.contains("向") && text.contains("付款") -> TransactionType.EXPENSE
            text.contains("转账") && text.contains("发出") -> TransactionType.EXPENSE
            text.contains("向") && text.contains("转账") -> TransactionType.EXPENSE
            text.contains("支付成功") || text.contains("已支付") || text.contains("付款") ||
                text.contains("消费") || text.contains("扣款") || text.contains("支出") ||
                text.contains("发出") || text.contains("支付") -> TransactionType.EXPENSE
            else -> null
        }
    }

    private fun detectTransferSubType(
        text: String,
        direction: TransactionType,
        institution: String?
    ): TransferSubType? {
        if (direction != TransactionType.TRANSFER) {
            if (text.contains("信用卡还款") || text.contains("还信用卡")) {
                return TransferSubType.CREDIT_CARD_REPAY
            }
            return null
        }
        return when {
            text.contains("提现") -> TransferSubType.WECHAT_WITHDRAW
            text.contains("信用卡") || text.contains("还款") -> TransferSubType.CREDIT_CARD_REPAY
            text.contains("银期") || text.contains("期货") || text.contains("银证") ||
                text.contains("理财") || text.contains("基金") || text.contains("朝朝宝") ->
                TransferSubType.INVESTMENT_TRANSFER
            text.contains("余额宝") -> TransferSubType.YUEBAO_MOVE
            text.contains("充值") -> TransferSubType.TOP_UP
            institution != null && institution.contains("银行") -> TransferSubType.BANK_TRANSFER
            else -> TransferSubType.GENERAL_TRANSFER
        }
    }

    private fun extractWeChatMerchant(text: String, direction: TransactionType): String? {
        Regex("向([^，。\\s]+?)(?:付款|转账)").find(text)?.groupValues?.getOrNull(1)?.trim()?.let { return it }
        Regex("来自([^，。\\s的]+?)(?:的)?(?:退款|转账|红包)").find(text)?.groupValues?.getOrNull(1)?.trim()?.let { return it }
        Regex("(?:付款方|收款方|商户)[：:]\\s*([^，。\\s]+)").find(text)?.groupValues?.getOrNull(1)?.trim()?.let { return it }
        if (text.contains("支付成功")) {
            val afterSuccess = Regex("支付成功\\s+([^¥￥0-9\\s]+)").find(text)?.groupValues?.getOrNull(1)?.trim()
            if (!afterSuccess.isNullOrBlank()) return afterSuccess
        }
        if (text.contains("红包")) {
            return if (direction == TransactionType.INCOME) "微信红包收款" else "微信红包"
        }
        return extractGenericMerchant(text)
    }

    private fun extractGenericMerchant(text: String): String? {
        return Regex("(?:商户|对方|收款方|摘要|附言)[：:]\\s*([^，。,\\s]+)")
            .find(text)?.groupValues?.getOrNull(1)?.trim()
    }

    private fun extractPaymentMethodHint(text: String): String? {
        val bank = detectBankInstitution(text)
        return when {
            text.contains("零钱通") -> "微信零钱"
            text.contains("零钱") && bank == null -> "微信零钱"
            bank != null -> bank
            else -> null
        }
    }

    private fun detectBankInstitution(text: String): String? = when {
        text.contains("工商银行") || text.contains("工行") -> "中国工商银行"
        text.contains("招商银行") || text.contains("招行") -> "招商银行"
        text.contains("建设银行") || text.contains("建行") -> "中国建设银行"
        text.contains("农业银行") || text.contains("农行") -> "中国农业银行"
        text.contains("中国银行") -> "中国银行"
        text.contains("交通银行") -> "交通银行"
        else -> null
    }

    private fun detectChannelLinkHint(text: String): String? = when {
        text.contains("财付通") || text.contains("微信") -> "财付通"
        text.contains("支付宝") -> "支付宝"
        text.contains("银联") || text.contains("云闪付") -> "银联"
        text.contains("网联") -> "网联"
        else -> null
    }

    private fun extractCardLast4(text: String): String? {
        return Regex("(?:尾号为?|账户为?|卡号为?|\\*)\\s*[：:]?\\s*(\\d{4})").find(text)?.groupValues?.getOrNull(1)
            ?: Regex("[（(](\\d{4})[）)]").find(text)?.groupValues?.getOrNull(1)
    }

    private fun extractBalanceCents(text: String): Long? {
        val match = Regex("(?:余额|可用余额)(?:为)?(?:人民币|RMB|CNY|¥|￥)?\\s*([0-9,]+\\.\\d{1,2}|[0-9,]+)\\s*元?")
            .find(text) ?: return null
        return parseYuanStringToCents(match.groupValues[1])
    }

    private data class CurrencyAmount(
        val originalCents: Long,
        val originalCurrency: String,
        val exchangeRate: Double,
        val baseCents: Long
    )

    private fun extractCurrencyAndBase(text: String): CurrencyAmount? {
        // Check foreign currency + converted CNY first, e.g. "USD 19.99 ... 折合人民币144.80元"
        val fxMatch = Regex("(USD|美元|\\$|EUR|欧元|€|JPY|日元|HKD|港币|HK\\$|GBP|英镑|£)\\s*([0-9,]+(?:\\.\\d{1,2})?)")
            .find(text)
        if (fxMatch != null) {
            val rawCur = fxMatch.groupValues[1].uppercase(Locale.ROOT)
            val currency = when (rawCur) {
                "美元", "$" -> "USD"
                "欧元", "€" -> "EUR"
                "日元" -> "JPY"
                "港币", "HK$" -> "HKD"
                "英镑", "£" -> "GBP"
                else -> rawCur
            }
            val fxCents = parseYuanStringToCents(fxMatch.groupValues[2])
            if (fxCents != null && fxCents > 0L) {
                val cnyMatch = Regex("(?:折合人民币|入账人民币|约合人民币|折合RMB)\\s*([0-9,]+(?:\\.\\d{1,2})?)\\s*元?")
                    .find(text)
                val baseCents = cnyMatch?.groupValues?.getOrNull(1)?.let { parseYuanStringToCents(it) }
                    ?: (fxCents * defaultApproxRate(currency)).roundToLong()
                val rate = if (fxCents > 0L) baseCents.toDouble() / fxCents.toDouble() else 1.0
                return CurrencyAmount(fxCents, currency, rate, baseCents)
            }
        }

        val cnyCents = extractCentsFromText(text) ?: return null
        if (cnyCents <= 0L) return null
        return CurrencyAmount(cnyCents, "CNY", 1.0, cnyCents)
    }

    private fun defaultApproxRate(currency: String): Double = when (currency) {
        "USD" -> 7.25
        "EUR" -> 7.80
        "GBP" -> 9.15
        "HKD" -> 0.93
        "JPY" -> 0.048
        else -> 1.0
    }

    private fun extractCentsFromText(text: String): Long? {
        // Remove balance and fee portions so we don't accidentally pick balance/fee as transaction amount
        val withoutBalance = text.replace(
            Regex("(?:当前)?(?:余额|可用余额|可用额度)(?:为)?(?:人民币|RMB|CNY|¥|￥)?\\s*[0-9,]+(?:\\.\\d{1,2})?\\s*元?"),
            " "
        ).replace(
            Regex("手续费[：:]?\\s*(?:¥|￥|RMB|CNY)?\\s*[0-9,]+(?:\\.\\d{1,2})?\\s*元?"),
            " "
        )

        val patterns = listOf(
            Regex("(?:人民币|RMB|CNY|¥|￥)\\s*([0-9,]+(?:\\.\\d{1,2})?)\\s*元?"),
            Regex("([0-9,]+(?:\\.\\d{1,2})?)\\s*元"),
            Regex("(?:^|[^0-9])[+-]\\s*([0-9,]+\\.\\d{1,2})"),
            Regex("(?:支出|消费|扣款|付款|转出|收入|入账|到账|转入|收款|退款|还款|提现)[^0-9]{0,32}?([0-9,]+(?:\\.\\d{1,2})?)\\s*元?")
        )
        for (re in patterns) {
            val m = re.find(withoutBalance) ?: continue
            val cents = parseYuanStringToCents(m.groupValues[1])
            if (cents != null && cents > 0L) return cents
        }
        return null
    }

    fun parseYuanStringToCents(raw: String): Long? {
        val cleaned = raw.replace(",", "").trim()
        if (cleaned.isBlank()) return null
        return runCatching {
            val parts = cleaned.split(".")
            val yuan = parts[0].toLong()
            val fen = when {
                parts.size == 1 -> 0L
                parts[1].length == 1 -> parts[1].toLong() * 10L
                else -> parts[1].take(2).toLong()
            }
            yuan * 100L + fen
        }.getOrNull()
    }

    private fun computeFingerprint(
        source: DataSource,
        direction: TransactionType,
        cents: Long,
        text: String,
        occurredAt: Long
    ): String {
        // 30-second time bucket for exact duplicate suppression from same source notification updates
        val bucket = occurredAt / 30_000L
        val payload = "${source.name}|${direction.name}|$cents|$bucket|${text.take(80)}"
        val bytes = MessageDigest.getInstance("SHA-256").digest(payload.toByteArray())
        return bytes.take(12).joinToString("") { "%02x".format(it) }
    }
}
