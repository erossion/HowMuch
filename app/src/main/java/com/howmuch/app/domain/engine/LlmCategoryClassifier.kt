package com.howmuch.app.domain.engine

import com.howmuch.app.data.preferences.AppPreferencesRepository
import com.howmuch.app.domain.interfaces.AccountingStore
import com.howmuch.app.domain.interfaces.CategoryClassificationResult
import com.howmuch.app.domain.interfaces.CategoryClassifier
import com.howmuch.app.domain.model.TransactionType
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class LlmCategoryClassifier @Inject constructor(
    private val localClassifier: LocalRuleCategoryClassifier,
    private val store: AccountingStore,
    private val preferencesRepository: AppPreferencesRepository,
    private val okHttpClient: OkHttpClient,
    private val json: Json
) : CategoryClassifier {

    @Serializable
    private data class ChatMessage(val role: String, val content: String)

    @Serializable
    private data class ChatRequest(
        val model: String,
        val messages: List<ChatMessage>,
        val temperature: Double = 0.1
    )

    @Serializable
    private data class ChatChoice(val message: ChatMessage)

    @Serializable
    private data class ChatResponse(val choices: List<ChatChoice> = emptyList())

    override suspend fun classify(
        merchant: String?,
        rawText: String,
        type: TransactionType,
        amountCents: Long
    ): CategoryClassificationResult {
        val localResult = localClassifier.classify(merchant, rawText, type, amountCents)
        val settings = preferencesRepository.current()
        if (!settings.llmEnabled || settings.llmApiKey.isBlank() || !settings.llmBaseUrl.startsWith("https://", ignoreCase = true)) {
            return localResult
        }
        val isUnknown = localResult.categoryName.startsWith("待分类")
        if (settings.llmOnlyForUnknown && !isUnknown) {
            return localResult
        }

        val normalizedType = if (type == TransactionType.REFUND) TransactionType.EXPENSE else type
        val categories = store.getCategoriesByType(normalizedType)
            .filter { !it.isUncategorized }
        if (categories.isEmpty()) return localResult

        val categoryNames = categories.joinToString(", ") { it.name }
        val prompt = buildString {
            appendLine("请为一条个人记账流水选择最合适的一个分类。")
            appendLine("交易方向: ${normalizedType.label}")
            appendLine("商户/对象: ${merchant ?: "未知"}")
            appendLine("金额(元): ${amountCents / 100.0}")
            appendLine("可选分类(只能原样回复其中之一): $categoryNames")
        }

        return withContext(Dispatchers.IO) {
            runCatching {
                val url = settings.llmBaseUrl.trimEnd('/') + "/chat/completions"
                val reqBodyObj = ChatRequest(
                    model = settings.llmModel.ifBlank { "gpt-4o-mini" },
                    messages = listOf(
                        ChatMessage("system", "你是精准的中文记账分类助手，只输出一个匹配的分类名称，不要多余解释。"),
                        ChatMessage("user", prompt)
                    )
                )
                val body = json.encodeToString(ChatRequest.serializer(), reqBodyObj)
                    .toRequestBody("application/json; charset=utf-8".toMediaType())
                val request = Request.Builder()
                    .url(url)
                    .header("Authorization", "Bearer ${settings.llmApiKey}")
                    .post(body)
                    .build()

                okHttpClient.newCall(request).execute().use { response ->
                    if (!response.isSuccessful) return@use localResult
                    val respText = response.body?.string().orEmpty()
                    val parsed = json.decodeFromString(ChatResponse.serializer(), respText)
                    val answer = parsed.choices.firstOrNull()?.message?.content?.trim().orEmpty()
                    val matchedCat = categories.firstOrNull { answer.contains(it.name) }
                    if (matchedCat != null) {
                        CategoryClassificationResult(
                            categoryId = matchedCat.id,
                            categoryName = matchedCat.name,
                            confidence = 82,
                            matchedBy = "LLM (${settings.llmModel})"
                        )
                    } else {
                        localResult
                    }
                }
            }.getOrDefault(localResult)
        }
    }
}
