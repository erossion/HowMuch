package com.howmuch.app.domain.model

import kotlinx.serialization.Serializable

@Serializable
enum class TransactionType(val label: String) {
    EXPENSE("支出"),
    INCOME("收入"),
    TRANSFER("内部转账"),
    REFUND("退款")
}

@Serializable
enum class TransferSubType(val label: String) {
    WECHAT_WITHDRAW("微信零钱提现"),
    CREDIT_CARD_REPAY("信用卡还款"),
    TOP_UP("账户充值"),
    YUEBAO_MOVE("余额宝互转"),
    BANK_TRANSFER("银行卡互转"),
    INVESTMENT_TRANSFER("银期/理财划转"),
    GENERAL_TRANSFER("内部转账")
}

@Serializable
enum class AccountType(val label: String) {
    DEBIT_CARD("储蓄卡"),
    CREDIT_CARD("信用卡"),
    WECHAT("微信"),
    ALIPAY("支付宝"),
    CASH("现金"),
    INVESTMENT("投资理财"),
    OTHER("其他账户")
}

@Serializable
enum class DataSource(val displayName: String, val channelGroup: String) {
    ICBC_APP("工商银行App", "ICBC"),
    ICBC_SMS("工商银行短信", "ICBC"),
    CMB_APP("招商银行App", "CMB"),
    CMB_SMS("招商银行短信", "CMB"),
    WECHAT_NOTIFY("微信通知", "WECHAT"),
    WECHAT_A11Y("微信界面", "WECHAT"),
    ALIPAY_NOTIFY("支付宝通知", "ALIPAY"),
    ALIPAY_A11Y("支付宝界面", "ALIPAY"),
    UNIONPAY_NOTIFY("云闪付通知", "UNIONPAY"),
    UNIONPAY_A11Y("云闪付界面", "UNIONPAY"),
    GENERIC_BANK_NOTIFY("银行通知", "BANK_OTHER"),
    GENERIC_BANK_SMS("银行短信", "BANK_OTHER"),
    BILL_IMPORT("账单导入", "IMPORT"),
    MANUAL("手动记账", "MANUAL");

    fun isBankSource(): Boolean = channelGroup in setOf("ICBC", "CMB", "BANK_OTHER")
    fun isPaymentAppSource(): Boolean = channelGroup in setOf("WECHAT", "ALIPAY", "UNIONPAY")
}

@Serializable
enum class NotificationMode(val label: String, val description: String) {
    SINGLE_MERGE("单笔合并", "每笔跨渠道合并后立即发1条通知"),
    PERIODIC_SUMMARY("周期汇总", "静默记账并清理原通知，按时间或笔数汇总"),
    HYBRID("智能混合", "按勾选条件即时提醒，其余归入汇总")
}

@Serializable
enum class TransactionStatus(val label: String) {
    BOOKED("已入账"),
    PENDING_REVIEW("待确认"),
    IGNORED("已忽略")
}

@Serializable
enum class DashboardCardType(val title: String, val defaultEnabled: Boolean) {
    MONTHLY_OVERVIEW("本月收支概览", true),
    PENDING_ACTIONS("待分类与待确认", true),
    RECENT_LEDGER("近期会计流水", true),
    NOTIFICATION_MODE_SWITCH("通知模式快切", false),
    NET_WORTH("净资产总览", false),
    BUDGET_PROGRESS("预算执行进度", false),
    CREDIT_CARD_DUE("信用卡还款提醒", false),
    TOP_CATEGORIES("分类支出排行", false)
}
