package com.howmuch.app.domain.engine

import com.howmuch.app.data.local.SeedData
import com.howmuch.app.data.local.entity.MerchantCategoryRuleEntity
import com.howmuch.app.domain.interfaces.AccountingStore
import com.howmuch.app.domain.interfaces.CategoryClassificationResult
import com.howmuch.app.domain.interfaces.CategoryClassifier
import com.howmuch.app.domain.model.TransactionType
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class LocalRuleCategoryClassifier @Inject constructor(
    private val store: AccountingStore
) : CategoryClassifier {

    private val expenseKeywordMap: List<Pair<List<String>, String>> = listOf(
        listOf("瑞幸", "星巴克", "喜茶", "奈雪", "霸王茶姬", "蜜雪", "麦当劳", "肯德基", "汉堡王", "美团外卖", "饿了么", "外卖", "餐饮", "饭店", "火锅", "烧烤", "拉面", "食堂", "面包", "咖啡", "奶茶", "必胜客", "海底捞", "便利店", "全家", "罗森", "7-11") to "cat_exp_food",
        listOf("滴滴", "高德打车", "打车", "地铁", "公交", "高铁", "12306", "铁路", "中国国航", "南方航空", "东方航空", "加油", "中石化", "中石油", "高速", "停车", "单车", "哈啰", "青桔", "出行") to "cat_exp_transport",
        listOf("淘宝", "天猫", "京东", "拼多多", "唯品会", "得物", "小米", "苹果", "Apple", "优衣库", "迪卡侬", "Amazon", "购物", "百货", "旗舰店") to "cat_exp_shopping",
        listOf("盒马", "山姆", "沃尔玛", "永辉", "大润发", "超市", "菜市场", "买菜", "叮咚", "朴朴", "屈臣氏", "纸巾", "日用") to "cat_exp_daily",
        listOf("电影", "猫眼", "淘票票", "网易云", "QQ音乐", "腾讯视频", "爱奇艺", "B站", "哔哩哔哩", "Steam", "游戏", "王者荣耀", "原神", "KTV", "剧本杀", "OpenAI", "ChatGPT") to "cat_exp_entertainment",
        listOf("水费", "电费", "燃气", "物业", "宽带", "房租", "话费", "中国移动", "中国联通", "中国电信", "装修", "宜家") to "cat_exp_housing",
        listOf("医院", "药店", "大药房", "挂号", "门诊", "体检", "牙科", "医疗") to "cat_exp_medical",
        listOf("红包", "份子", "礼金", "送礼", "花店", "鲜花") to "cat_exp_social",
        listOf("手续费", "服务费", "年费") to SeedData.CAT_EXPENSE_FEE,
        listOf("投资亏损", "期货亏损", "平仓亏损", "理财亏损") to SeedData.CAT_EXPENSE_INVEST_LOSS
    )

    private val incomeKeywordMap: List<Pair<List<String>, String>> = listOf(
        listOf("工资", "代发", "薪资", "薪酬", "月薪") to "cat_inc_salary",
        listOf("奖金", "年终奖", "绩效", "分红", "补贴") to "cat_inc_bonus",
        listOf("红包") to "cat_inc_redpacket",
        listOf("转账", "收款", "向你付款", "收钱") to "cat_inc_transfer",
        listOf("利息", "结息", "理财", "基金", "分红", "收益", "余额宝", "期货", "股指", "债券", "朝朝宝", "活期+", "平仓盈利", "投资收益") to SeedData.CAT_INCOME_INVEST,
        listOf("报销", "差旅") to "cat_inc_reimburse"
    )

    suspend fun forImport(): CategoryClassifier {
        val rules = store.getMerchantRules()
        val categories = listOf(TransactionType.EXPENSE, TransactionType.INCOME).associateWith { store.getCategoriesByType(it) }
        return LocalRuleCategoryClassifier(object : AccountingStore by store {
            override suspend fun getMerchantRules() = rules
            override suspend fun getCategoriesByType(type: TransactionType) = categories.getValue(type)
        })
    }

    override suspend fun classify(
        merchant: String?,
        rawText: String,
        type: TransactionType,
        amountCents: Long
    ): CategoryClassificationResult {
        val normalizedType = if (type == TransactionType.REFUND) TransactionType.EXPENSE else type
        val searchText = listOfNotNull(merchant, rawText).joinToString(" ").trim()
        val categories = store.getCategoriesByType(normalizedType)
        val catById = categories.associateBy { it.id }

        // 1. Learned user correction memory
        val learnedRules = store.getMerchantRules()
            .filter { it.transactionType == normalizedType }
            .sortedByDescending { it.merchantKeyword.length }
        for (rule in learnedRules) {
            if (!merchant.isNullOrBlank() && merchant.contains(rule.merchantKeyword, ignoreCase = true) ||
                searchText.contains(rule.merchantKeyword, ignoreCase = true)
            ) {
                val cat = catById[rule.categoryId]
                if (cat != null) {
                    return CategoryClassificationResult(
                        categoryId = cat.id,
                        categoryName = cat.name,
                        confidence = 96,
                        matchedBy = "记忆规则: ${rule.merchantKeyword}"
                    )
                }
            }
        }

        // 2. Built-in separated Expense / Income keyword dictionaries
        val table = when (normalizedType) {
            TransactionType.INCOME -> incomeKeywordMap
            else -> expenseKeywordMap
        }
        for ((keywords, targetCatId) in table) {
            val matchedKw = keywords.firstOrNull { kw -> searchText.contains(kw, ignoreCase = true) }
            if (matchedKw != null) {
                val cat = catById[targetCatId]
                if (cat != null) {
                    return CategoryClassificationResult(
                        categoryId = cat.id,
                        categoryName = cat.name,
                        confidence = 88,
                        matchedBy = "关键词: $matchedKw"
                    )
                }
            }
        }

        // 3. Fallback to system uncategorized bucket for Expense or Income
        val fallbackId = if (normalizedType == TransactionType.INCOME) {
            SeedData.CAT_INCOME_UNCATEGORIZED
        } else {
            SeedData.CAT_EXPENSE_UNCATEGORIZED
        }
        val fallbackCat = catById[fallbackId] ?: categories.firstOrNull()
        return CategoryClassificationResult(
            categoryId = fallbackCat?.id ?: fallbackId,
            categoryName = fallbackCat?.name ?: if (normalizedType == TransactionType.INCOME) "待分类(收入)" else "待分类",
            confidence = 40,
            matchedBy = "待分类兜底"
        )
    }

    suspend fun learnMerchantMapping(
        merchantOrKeyword: String,
        type: TransactionType,
        categoryId: String
    ) {
        val clean = merchantOrKeyword.trim()
        if (clean.length < 2) return
        val normalizedType = if (type == TransactionType.REFUND) TransactionType.EXPENSE else type
        val existing = store.historicalMerchantRule(clean, normalizedType)
        val now = System.currentTimeMillis()
        if (existing != null) {
            store.upsertMerchantRule(
                existing.copy(
                    categoryId = categoryId,
                    hitCount = existing.hitCount + 1, deletedAt=null,
                    updatedAt = now,
                    syncVersion = existing.syncVersion + 1
                )
            )
        } else {
            store.upsertMerchantRule(
                MerchantCategoryRuleEntity(
                    id = UUID.randomUUID().toString(),
                    merchantKeyword = clean,
                    transactionType = normalizedType,
                    categoryId = categoryId,
                    hitCount = 1,
                    createdAt = now,
                    updatedAt = now
                )
            )
        }
    }
}
