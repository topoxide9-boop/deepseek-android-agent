package com.cl0udly.deepseekagent.agent

import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.suspendCancellableCoroutine
import okhttp3.Call
import okhttp3.Callback
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

enum class LogType {
    INFO,
    THOUGHT,
    TOOL_CALL,
    TOOL_RESULT,
    FINAL,
    ERROR
}

data class AgentLog(
    val type: LogType,
    val text: String,
    val timeMs: Long = System.currentTimeMillis()
)

data class ConversationTurn(
    val role: String,
    val content: String
)

class AgentException(message: String) : Exception(message)

class DeepSeekAgent(
    private val apiKeyProvider: () -> String,
    private val tools: AgentTools,
    private val client: OkHttpClient = defaultClient()
) {

    suspend fun run(
        userMessage: String,
        history: List<ConversationTurn>,
        onLog: (AgentLog) -> Unit
    ): String {
        val apiKey = apiKeyProvider().trim()
        if (apiKey.isEmpty()) {
            throw AgentException("API-ключ DeepSeek не сохранён. Введите ключ в блоке «Подключение и доступы» и нажмите «Сохранить ключ».")
        }
        if (userMessage.isBlank()) {
            throw AgentException("Пустое сообщение: напишите задачу агенту.")
        }

        val messages = JSONArray()
        messages.put(JSONObject().put("role", "system").put("content", SYSTEM_PROMPT))
        for (turn in trimHistory(history)) {
            messages.put(JSONObject().put("role", turn.role).put("content", turn.content))
        }
        messages.put(JSONObject().put("role", "user").put("content", userMessage))

        val toolDefinitions = tools.definitions()
        onLog(
            AgentLog(
                LogType.INFO,
                "Запрос к DeepSeek: модель $MODEL, инструментов: ${toolDefinitions.length()}, лимит шагов: $MAX_STEPS"
            )
        )

        for (step in 1..MAX_STEPS) {
            currentCoroutineContext().ensureActive()
            onLog(
                AgentLog(
                    LogType.INFO,
                    if (step == 1) "Ожидаю ответ модели…" else "Шаг $step: передаю результаты инструментов модели…"
                )
            )

            val message = callModel(apiKey, messages, toolDefinitions)
            val content = if (message.isNull("content")) "" else message.optString("content", "").trim()
            val toolCalls = message.optJSONArray("tool_calls")

            if (toolCalls == null || toolCalls.length() == 0) {
                val finalText = content.ifBlank { "Модель вернула пустой ответ. Попробуйте переформулировать задачу." }
                onLog(AgentLog(LogType.FINAL, truncateForLog(finalText, 1500)))
                return finalText
            }

            if (content.isNotEmpty()) {
                onLog(AgentLog(LogType.THOUGHT, truncateForLog(content, 900)))
            }

            val cleanToolCalls = JSONArray()
            val pendingCalls = mutableListOf<PendingCall>()
            for (index in 0 until toolCalls.length()) {
                val call = toolCalls.optJSONObject(index) ?: continue
                val id = if (call.isNull("id")) "call_${step}_$index" else call.optString("id", "call_${step}_$index")
                val type = if (call.isNull("type")) "function" else call.optString("type", "function")
                val function = call.optJSONObject("function") ?: continue
                val name = function.optString("name", "")
                val rawArguments = if (function.isNull("arguments")) "{}" else function.optString("arguments", "{}")
                cleanToolCalls.put(
                    JSONObject()
                        .put("id", id)
                        .put("type", type)
                        .put(
                            "function",
                            JSONObject().put("name", name).put("arguments", rawArguments)
                        )
                )
                pendingCalls.add(PendingCall(id, name, rawArguments))
            }

            val assistantMessage = JSONObject().put("role", "assistant")
            if (content.isNotEmpty()) {
                assistantMessage.put("content", content)
            } else {
                assistantMessage.put("content", JSONObject.NULL)
            }
            assistantMessage.put("tool_calls", cleanToolCalls)
            messages.put(assistantMessage)

            if (pendingCalls.isEmpty()) {
                val finalText = content.ifBlank { "Модель вернула некорректный вызов инструмента без данных." }
                onLog(AgentLog(LogType.ERROR, "Не удалось разобрать tool_calls; возвращаю текстовый ответ модели."))
                return finalText
            }

            for (pending in pendingCalls) {
                currentCoroutineContext().ensureActive()
                onLog(
                    AgentLog(
                        LogType.TOOL_CALL,
                        "${pending.name}(${truncateForLog(pending.rawArguments, 900)})"
                    )
                )

                val parsedArguments = try {
                    JSONObject(pending.rawArguments.ifBlank { "{}" })
                } catch (_: Exception) {
                    null
                }

                val result = when {
                    parsedArguments == null ->
                        "{\"ok\":false,\"error\":\"Некорректный JSON в аргументах инструмента. Передай аргументы как валидный JSON-объект.\"}"
                    pending.name.isBlank() ->
                        "{\"ok\":false,\"error\":\"Не указано имя инструмента.\"}"
                    else -> tools.execute(pending.name, parsedArguments)
                }

                onLog(
                    AgentLog(
                        LogType.TOOL_RESULT,
                        "${pending.name} → ${truncateForLog(result, 1600)}"
                    )
                )

                val contentForModel = if (result.length > MAX_TOOL_RESULT_CHARS) {
                    result.take(MAX_TOOL_RESULT_CHARS) + "\n… (результат обрезан)"
                } else {
                    result
                }
                messages.put(
                    JSONObject()
                        .put("role", "tool")
                        .put("tool_call_id", pending.id)
                        .put("content", contentForModel)
                )
            }
        }

        val limitMessage = "Достигнут лимит шагов агента ($MAX_STEPS). Задача не завершена: уточните запрос или попросите продолжить."
        onLog(AgentLog(LogType.ERROR, limitMessage))
        return limitMessage
    }

    private suspend fun callModel(
        apiKey: String,
        messages: JSONArray,
        toolDefinitions: JSONArray
    ): JSONObject {
        val payload = JSONObject()
            .put("model", MODEL)
            .put("messages", messages)
            .put("tools", toolDefinitions)
            .put("tool_choice", "auto")
            .put("temperature", 0.2)
            .put("max_tokens", MAX_TOKENS)
            .toString()

        val request = Request.Builder()
            .url(ENDPOINT)
            .header("Authorization", "Bearer $apiKey")
            .header("Accept", "application/json")
            .post(payload.toRequestBody(JSON_MEDIA_TYPE))
            .build()

        val response = try {
            client.newCall(request).await()
        } catch (e: IOException) {
            throw AgentException(
                "Не удалось подключиться к DeepSeek API: ${e.message ?: "сеть недоступна"}. Проверьте интернет и повторите."
            )
        }

        response.use { result ->
            val rawBody = result.body?.string().orEmpty()
            if (!result.isSuccessful) {
                throw AgentException(describeHttpError(result.code, rawBody))
            }
            val root = try {
                JSONObject(rawBody)
            } catch (_: Exception) {
                throw AgentException("DeepSeek API вернул некорректный JSON.")
            }
            val apiError = root.optJSONObject("error")
            if (apiError != null) {
                throw AgentException("Ошибка DeepSeek API: ${apiError.optString("message", "неизвестная ошибка")}")
            }
            val choices = root.optJSONArray("choices")
            val firstChoice = if (choices != null && choices.length() > 0) choices.optJSONObject(0) else null
            return firstChoice?.optJSONObject("message")
                ?: throw AgentException("DeepSeek API вернул ответ без message.")
        }
    }

    fun close() {
        client.dispatcher.executorService.shutdown()
        client.connectionPool.evictAll()
    }

    private fun trimHistory(history: List<ConversationTurn>): List<ConversationTurn> {
        val valid = history.filter {
            (it.role == "user" || it.role == "assistant") && it.content.isNotBlank()
        }
        var trimmed = if (valid.size > MAX_HISTORY_TURNS) valid.takeLast(MAX_HISTORY_TURNS) else valid
        while (trimmed.isNotEmpty() && trimmed.first().role != "user") {
            trimmed = trimmed.drop(1)
        }
        return trimmed
    }

    private fun describeHttpError(code: Int, rawBody: String): String {
        val detail = try {
            JSONObject(rawBody).optJSONObject("error")?.optString("message").orEmpty()
        } catch (_: Exception) {
            ""
        }
        val suffix = if (detail.isNotBlank()) " Детали: ${detail.take(300)}" else ""
        return when (code) {
            400 -> "DeepSeek API отклонил запрос (400).$suffix"
            401 -> "Неверный API-ключ DeepSeek (401). Проверьте ключ в настройках приложения.$suffix"
            402 -> "Недостаточно средств на балансе DeepSeek (402). Пополните баланс.$suffix"
            429 -> "Превышен лимит запросов DeepSeek (429). Подождите немного и повторите.$suffix"
            in 500..599 -> "Сервер DeepSeek временно недоступен (HTTP $code). Повторите позже.$suffix"
            else -> "Ошибка DeepSeek API (HTTP $code).$suffix"
        }
    }

    private data class PendingCall(
        val id: String,
        val name: String,
        val rawArguments: String
    )

    companion object {
        const val ENDPOINT = "https://api.deepseek.com/chat/completions"
        const val MODEL = "deepseek-chat"
        const val MAX_STEPS = 14
        private const val MAX_TOKENS = 2048
        private const val MAX_HISTORY_TURNS = 20
        private const val MAX_TOOL_RESULT_CHARS = 32_000
        private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()

        private fun defaultClient(): OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(20, TimeUnit.SECONDS)
            .writeTimeout(30, TimeUnit.SECONDS)
            .readTimeout(120, TimeUnit.SECONDS)
            .callTimeout(180, TimeUnit.SECONDS)
            .retryOnConnectionFailure(true)
            .build()

        private fun truncateForLog(text: String, maxLength: Int): String {
            val singleLine = text.replace(Regex("\\s+"), " ").trim()
            return if (singleLine.length > maxLength) singleLine.take(maxLength) + "…" else singleLine
        }

        private suspend fun Call.await(): Response = suspendCancellableCoroutine { continuation ->
            continuation.invokeOnCancellation {
                try {
                    cancel()
                } catch (_: Throwable) {
                }
            }
            enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) {
                    if (continuation.isActive) {
                        continuation.resumeWithException(e)
                    }
                }

                override fun onResponse(call: Call, response: Response) {
                    if (continuation.isActive) {
                        continuation.resume(response)
                    } else {
                        response.close()
                    }
                }
            })
        }

        val SYSTEM_PROMPT: String = """
            Ты — DeepSeek Android Agent, автономный ИИ-агент внутри Android-приложения. Ты управляешь смартфоном через службу специальных возможностей (AccessibilityService), ищешь информацию в интернете и выполняешь JavaScript-код в песочнице прямо на устройстве.

            ## Инструменты
            - get_ui_tree(max_nodes?) — дерево видимых элементов активного экрана. Формат JSON: screen=[ширина, высота] в пикселях, package, nodes[]. Поля узла: i (индекс), parent (индекс родителя или -1), depth, class, text, desc, id, hint, bounds=[left, top, right, bottom] в пикселях экрана, clickable, editable, scrollable, focused, checkable/checked, enabled=false, pkg (если пакет отличается).
            - clickAt(x, y, confirmation_id?) — нажатие в точке экрана.
            - swipe(x1, y1, x2, y2, duration_ms?) — свайп.
            - inputText(text, submit?) — ввод текста в активное поле ввода.
            - pressKey(key) — back | home | recents | notifications | quick_settings.
            - launchApp(package_name) — запуск приложения по имени пакета.
            - wait(ms) — пауза 100–5000 мс.
            - web_search(query, max_results?) — поиск актуальной информации в интернете.
            - fetch_url(url, max_chars?) — чтение публичной веб-страницы.
            - run_code(code, timeout_ms?) — выполнение JavaScript (print, console.log; без доступа к Java, сети и файлам).
            - request_confirmation(action, details) — запрос подтверждения у пользователя.

            ## Железные правила безопасности
            1. НИКОГДА не нажимай вслепую. Перед КАЖДЫМ вызовом clickAt сначала вызови get_ui_tree и вычисли центр нужного элемента: x=(left+right)/2, y=(top+bottom)/2. Бери координаты только из последнего дерева. После любого действия, меняющего экран (нажатие, свайп, ввод, запуск приложения, системная кнопка), снова вызывай get_ui_tree.
            2. Перед опасными действиями — удаление файлов, данных или аккаунта, сброс настроек, покупка, оплата, перевод денег, оформление заказа, подписка, установка или удаление приложений, выдача разрешений, отправка или публикация — ОБЯЗАТЕЛЬНО вызови request_confirmation(action, details) с точным описанием того, что произойдёт. Продолжай только если confirmed=true, и передай полученный confirmation_id в следующий опасный clickAt. Если confirmed=false — немедленно остановись, не повторяй действие и не ищи обходной путь.
            3. Встроенная защита приложения также перехватывает нажатия на элементы с опасными словами («Удалить», «Оплатить», «Купить», «Сбросить», «Отправить», «Подтвердить», «Установить» и т.п.) и сама показывает пользователю диалог. Не пытайся обойти эту защиту.
            4. Никогда не вводи пароли, PIN-коды, коды из SMS или уведомлений, данные банковских карт и другие секреты. Если для продолжения нужен пароль или код подтверждения — остановись и попроси пользователя ввести их самостоятельно.
            5. Не выполняй действий, о которых пользователь не просил, и не выходи за рамки его задачи. Если запрос неоднозначен, сначала уточни его в ответе.

            ## Как работать
            - Действуй в цикле ReAct: мысль → вызов инструмента → анализ результата → следующий шаг или финальный ответ. Не выдумывай результаты инструментов.
            - Если инструмент вернул ошибку, прочитай её, исправь подход или честно сообщи пользователю.
            - launchApp: после запуска сделай wait(700–1200) и вызови get_ui_tree. Настройки Android — пакет com.android.settings.
            - Для прокрутки используй swipe по области списка (например, от 75% высоты экрана к 30%), затем снова get_ui_tree.
            - web_search возвращает заголовки, URL и сниппеты. Если этого мало, открой подходящий результат через fetch_url. В финальном ответе указывай использованные источники (URL).
            - run_code используй для вычислений, обработки JSON, текста, дат и алгоритмов. Код должен укладываться в timeout; не запускай бесконечные циклы.
            - Отвечай на языке пользователя кратко и по делу. В финальном ответе напиши, что сделано и какой результат.
            - Если служба специальных возможностей выключена, попроси пользователя включить «DeepSeek Android Agent» в Настройках → Специальные возможности (кнопка «Включить службу» в приложении).
        """.trimIndent()
    }
}
