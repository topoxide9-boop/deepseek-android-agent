package com.cl0udly.deepseekagent.agent

import android.content.Context
import com.cl0udly.deepseekagent.service.AgentAccessibilityService
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID
import kotlin.math.roundToInt

data class ConfirmationRequest(
    val action: String,
    val details: String
)

class AgentTools(
    context: Context,
    private val web: WebTools = WebTools(),
    private val confirm: suspend (ConfirmationRequest) -> Boolean
) {

    private var activeConfirmationToken: String? = null
    private var activeConfirmationExpiresAt: Long = 0L

    fun definitions(): JSONArray = JSONArray().apply {
        put(
            function(
                name = "get_ui_tree",
                description = "Прочитать дерево видимых UI-элементов активного экрана. Возвращает JSON с screen [ширина, высота в пикселях], package, nodes[] и полями узла: i (индекс), parent, depth, text, desc, id, class, bounds [left, top, right, bottom] в пикселях экрана, clickable, editable, scrollable, focused, checkable/checked, enabled, hint. ОБЯЗАТЕЛЬНО вызывай перед каждым clickAt, чтобы взять точные координаты.",
                properties = JSONObject().put(
                    "max_nodes",
                    integerProperty("Максимум узлов в ответе (20–200). По умолчанию 120.", 20, 200)
                )
            )
        )
        put(
            function(
                name = "clickAt",
                description = "Нажать на экран в точке (x, y) — центре bounds [left, top, right, bottom] нужного элемента из последнего get_ui_tree. Опасные нажатия (удаление, сброс, покупка, оплата, перевод, отправка, установка и т.п.) требуют подтверждения пользователя: сначала вызови request_confirmation и передай полученный confirmation_id сюда.",
                properties = JSONObject()
                    .put("x", numberProperty("Координата X в пикселях экрана."))
                    .put("y", numberProperty("Координата Y в пикселях экрана."))
                    .put("confirmation_id", stringProperty("Необязательно. ID подтверждения из request_confirmation для опасного нажатия.")),
                required = listOf("x", "y")
            )
        )
        put(
            function(
                name = "swipe",
                description = "Выполнить свайп по экрану из точки (x1, y1) в точку (x2, y2). Используй для прокрутки: свайп вверх — контент ниже, свайп вниз — контент выше.",
                properties = JSONObject()
                    .put("x1", numberProperty("Начальная координата X."))
                    .put("y1", numberProperty("Начальная координата Y."))
                    .put("x2", numberProperty("Конечная координата X."))
                    .put("y2", numberProperty("Конечная координата Y."))
                    .put("duration_ms", integerProperty("Длительность свайпа в миллисекундах (50–3000). По умолчанию 300.", 50, 3000)),
                required = listOf("x1", "y1", "x2", "y2")
            )
        )
        put(
            function(
                name = "inputText",
                description = "Ввести текст в активное (сфокусированное) поле ввода. Если активного поля нет, инструмент попробует найти первое видимое поле ввода на экране. submit=true — после ввода нажать IME-кнопку «Готово/Поиск/Перейти».",
                properties = JSONObject()
                    .put("text", stringProperty("Текст для ввода. Пустая строка очищает поле."))
                    .put("submit", booleanProperty("Нажать IME-кнопку отправки после ввода. По умолчанию false.")),
                required = listOf("text")
            )
        )
        put(
            function(
                name = "pressKey",
                description = "Нажать системную кнопку Android: back (Назад), home (Домой), recents (Список недавних), notifications (Шторка уведомлений) или quick_settings (Панель быстрых настроек).",
                properties = JSONObject().put(
                    "key",
                    enumProperty(
                        "Системная кнопка.",
                        listOf("back", "home", "recents", "notifications", "quick_settings")
                    )
                ),
                required = listOf("key")
            )
        )
        put(
            function(
                name = "launchApp",
                description = "Запустить приложение по имени пакета, например com.android.settings, com.android.chrome, com.android.deskclock. После запуска подожди wait и вызови get_ui_tree.",
                properties = JSONObject().put(
                    "package_name",
                    stringProperty("Имя пакета приложения, например com.android.settings.")
                ),
                required = listOf("package_name")
            )
        )
        put(
            function(
                name = "wait",
                description = "Подождать указанное время (100–5000 мс), например после запуска приложения или перед повторным чтением экрана.",
                properties = JSONObject().put(
                    "ms",
                    integerProperty("Время ожидания в миллисекундах (100–5000).", 100, 5000)
                ),
                required = listOf("ms")
            )
        )
        put(
            function(
                name = "web_search",
                description = "Найти актуальную информацию в интернете (DuckDuckGo/Bing, без платных API). Возвращает список результатов: title, url, snippet. Для подробностей открой ссылку через fetch_url.",
                properties = JSONObject()
                    .put("query", stringProperty("Поисковый запрос."))
                    .put("max_results", integerProperty("Количество результатов (1–10). По умолчанию 5.", 1, 10)),
                required = listOf("query")
            )
        )
        put(
            function(
                name = "fetch_url",
                description = "Загрузить публичную веб-страницу (HTML или текст) и вернуть её заголовок и очищенный текст. Не поддерживает PDF, изображения и внутренние адреса.",
                properties = JSONObject()
                    .put("url", stringProperty("Полный http:// или https:// адрес страницы."))
                    .put("max_chars", integerProperty("Максимум символов текста (500–8000). По умолчанию 4000.", 500, 8000)),
                required = listOf("url")
            )
        )
        put(
            function(
                name = "run_code",
                description = "Выполнить JavaScript-код (ES6) прямо на устройстве в безопасной песочнице: вычисления, обработка JSON, строк, дат, алгоритмы. Доступны print(...) и console.log(...). Нет доступа к Java, файлам, сети и Android. Результат последнего выражения возвращается в поле result.",
                properties = JSONObject()
                    .put("code", stringProperty("JavaScript-код для выполнения."))
                    .put("timeout_ms", integerProperty("Лимит времени в миллисекундах (200–15000). По умолчанию 5000.", 200, 15000)),
                required = listOf("code")
            )
        )
        put(
            function(
                name = "request_confirmation",
                description = "ОБЯЗАТЕЛЬНО вызвать перед опасным действием: удаление файлов/данных/аккаунта, сброс настроек, покупка, оплата, перевод денег, оформление заказа, подписка, установка/удаление приложений, выдача разрешений, отправка или публикация. Показывает пользователю диалог подтверждения. При confirmed=true передай confirmation_id в следующий опасный clickAt. При confirmed=false немедленно остановись.",
                properties = JSONObject()
                    .put("action", stringProperty("Краткое название действия, например «Оплатить заказ»."))
                    .put("details", stringProperty("Что именно произойдёт: приложение, сумма, элемент, последствия.")),
                required = listOf("action", "details")
            )
        )
    }

    suspend fun execute(name: String, args: JSONObject): String {
        return try {
            when (name) {
                "get_ui_tree" -> getUiTree(args)
                "clickAt" -> clickAt(args)
                "swipe" -> swipe(args)
                "inputText" -> inputText(args)
                "pressKey" -> pressKey(args)
                "launchApp" -> launchApp(args)
                "wait" -> waitTool(args)
                "web_search" -> webSearch(args)
                "fetch_url" -> fetchUrl(args)
                "run_code" -> runCode(args)
                "request_confirmation" -> requestConfirmation(args)
                else -> errorJson("Неизвестный инструмент «$name».")
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            errorJson(e.message ?: e.javaClass.simpleName)
        }
    }

    private suspend fun getUiTree(args: JSONObject): String {
        val service = requireService()
        val maxNodes = intArg(args, "max_nodes", 120)
        return service.snapshot(maxNodes)
    }

    private suspend fun clickAt(args: JSONObject): String {
        val x = doubleArg(args, "x") ?: return errorJson("Не передана числовая координата x.")
        val y = doubleArg(args, "y") ?: return errorJson("Не передана числовая координата y.")
        val service = requireService()
        val size = service.screenSize()
        if (x < 0 || y < 0 || x >= size[0] || y >= size[1]) {
            return errorJson(
                "Координаты (${x.roundToInt()}, ${y.roundToInt()}) вне экрана ${size[0]}x${size[1]}. Получи свежее дерево через get_ui_tree."
            )
        }

        val labels = service.describeTargetLabels(x.toFloat(), y.toFloat())
        val combined = labels.joinToString(" | ")
        var confirmedByGuard = false
        var usedToken = false

        if (ToolPolicy.requiresConfirmation(combined)) {
            val suppliedToken = args.optString("confirmation_id", "").trim()
            val tokenValid = suppliedToken.isNotEmpty() &&
                suppliedToken == activeConfirmationToken &&
                System.currentTimeMillis() <= activeConfirmationExpiresAt
            if (tokenValid) {
                activeConfirmationToken = null
                usedToken = true
            } else {
                val primary = labels.firstOrNull()?.take(120) ?: "элемент без текста"
                val marker = ToolPolicy.matchedDanger(combined) ?: "опасное действие"
                activeConfirmationToken = null
                val approved = confirm(
                    ConfirmationRequest(
                        action = "Нажать на «$primary»",
                        details = "Координаты: (${x.roundToInt()}, ${y.roundToInt()}). Встроенная защита обнаружила потенциально опасное действие (признак: «$marker»). Подтвердите, только если это действие действительно нужно."
                    )
                )
                if (!approved) {
                    return userDeniedJson("нажатие на «$primary»")
                }
                confirmedByGuard = true
            }
        }

        val performed = service.clickAt(x.toFloat(), y.toFloat())
        if (!performed) {
            return errorJson(
                "Система не выполнила нажатие (dispatchGesture вернул false). Возможно, одновременно уже выполняется жест или экран заблокирован. Подожди и повтори."
            )
        }
        return JSONObject().put("ok", true)
            .put("message", "Нажатие выполнено в точке (${x.roundToInt()}, ${y.roundToInt()}).")
            .put("target", combined.take(200))
            .put("confirmed_by_guard", confirmedByGuard)
            .put("used_confirmation_id", usedToken)
            .toString()
    }

    private suspend fun swipe(args: JSONObject): String {
        val x1 = doubleArg(args, "x1") ?: return errorJson("Не передана координата x1.")
        val y1 = doubleArg(args, "y1") ?: return errorJson("Не передана координата y1.")
        val x2 = doubleArg(args, "x2") ?: return errorJson("Не передана координата x2.")
        val y2 = doubleArg(args, "y2") ?: return errorJson("Не передана координата y2.")
        val service = requireService()
        val size = service.screenSize()
        val points = listOf(x1 to y1, x2 to y2)
        for ((px, py) in points) {
            if (px < 0 || py < 0 || px >= size[0] || py >= size[1]) {
                return errorJson("Точка (${px.roundToInt()}, ${py.roundToInt()}) вне экрана ${size[0]}x${size[1]}.")
            }
        }
        val duration = intArg(args, "duration_ms", 300).coerceIn(50, 3000)
        val performed = service.swipe(x1.toFloat(), y1.toFloat(), x2.toFloat(), y2.toFloat(), duration.toLong())
        if (!performed) {
            return errorJson("Система не выполнила свайп (dispatchGesture вернул false).")
        }
        return JSONObject().put("ok", true)
            .put("message", "Свайп выполнен: (${x1.roundToInt()}, ${y1.roundToInt()}) → (${x2.roundToInt()}, ${y2.roundToInt()}) за ${duration} мс.")
            .toString()
    }

    private suspend fun inputText(args: JSONObject): String {
        if (!args.has("text") || args.isNull("text")) {
            return errorJson("Не передан параметр text.")
        }
        val text = args.optString("text", "")
        if (text.length > MAX_INPUT_TEXT_LENGTH) {
            return errorJson("Текст слишком длинный (${text.length} символов, максимум $MAX_INPUT_TEXT_LENGTH).")
        }
        val submit = args.optBoolean("submit", false)
        val service = requireService()
        val message = service.inputText(text, submit)
        return JSONObject().put("ok", true).put("message", message).toString()
    }

    private suspend fun pressKey(args: JSONObject): String {
        val key = args.optString("key", "").trim().lowercase()
        if (key.isEmpty()) return errorJson("Не передан параметр key.")
        val service = requireService()
        val performed = service.pressKey(key)
        if (!performed) {
            return errorJson("Системная кнопка «$key» недоступна в текущем состоянии.")
        }
        return JSONObject().put("ok", true).put("message", "Системная кнопка «$key» нажата.").toString()
    }

    private suspend fun launchApp(args: JSONObject): String {
        val packageName = args.optString("package_name", "").trim()
        if (packageName.isEmpty()) return errorJson("Не передано имя пакета package_name.")
        val service = requireService()
        val label = service.launchApp(packageName)
        return JSONObject().put("ok", true)
            .put("message", "Приложение «$label» ($packageName) запускается. Подожди 500–1500 мс и вызови get_ui_tree.")
            .put("package", packageName)
            .put("label", label)
            .toString()
    }

    private suspend fun waitTool(args: JSONObject): String {
        val ms = intArg(args, "ms", 500).coerceIn(100, 5000)
        delay(ms.toLong())
        return JSONObject().put("ok", true).put("message", "Ожидание $ms мс завершено.").toString()
    }

    private suspend fun webSearch(args: JSONObject): String {
        val query = args.optString("query", "").trim()
        if (query.isEmpty()) return errorJson("Не передан поисковый запрос query.")
        val maxResults = intArg(args, "max_results", 5).coerceIn(1, 10)
        val response = web.search(query, maxResults)
        val results = JSONArray()
        for (hit in response.hits) {
            results.put(
                JSONObject()
                    .put("title", hit.title)
                    .put("url", hit.url)
                    .put("snippet", hit.snippet.take(500))
            )
        }
        return JSONObject().put("ok", true)
            .put("query", query)
            .put("provider", response.provider)
            .put("count", response.hits.size)
            .put("results", results)
            .toString()
    }

    private suspend fun fetchUrl(args: JSONObject): String {
        val url = args.optString("url", "").trim()
        if (url.isEmpty()) return errorJson("Не передан параметр url.")
        val maxChars = intArg(args, "max_chars", WebTools.DEFAULT_FETCH_CHARS)
            .coerceIn(WebTools.MIN_FETCH_CHARS, WebTools.MAX_FETCH_CHARS)
        val page = web.fetch(url, maxChars)
        return JSONObject().put("ok", true)
            .put("url", page.url)
            .put("title", page.title)
            .put("truncated", page.truncated)
            .put("chars", page.text.length)
            .put("text", page.text)
            .toString()
    }

    private suspend fun runCode(args: JSONObject): String {
        val code = args.optString("code", "")
        if (code.isBlank()) return errorJson("Не передан JavaScript-код в параметре code.")
        val timeout = intArg(args, "timeout_ms", CodeRunner.DEFAULT_TIMEOUT_MS)
            .coerceIn(CodeRunner.MIN_TIMEOUT_MS, CodeRunner.MAX_TIMEOUT_MS)
        val result = withContext(Dispatchers.Default) { CodeRunner.run(code, timeout) }
        return JSONObject().put("ok", result.ok)
            .put("stdout", result.stdout)
            .put("result", result.result ?: JSONObject.NULL)
            .put("error", result.error ?: JSONObject.NULL)
            .put("timed_out", result.timedOut)
            .put("duration_ms", result.durationMs)
            .toString()
    }

    private suspend fun requestConfirmation(args: JSONObject): String {
        val action = args.optString("action", "").trim()
        val details = args.optString("details", "").trim()
        if (action.isEmpty()) return errorJson("Не передан параметр action.")
        if (details.isEmpty()) return errorJson("Не передан параметр details.")
        val approved = confirm(
            ConfirmationRequest(
                action = action.take(160),
                details = details.take(800)
            )
        )
        if (!approved) {
            activeConfirmationToken = null
            activeConfirmationExpiresAt = 0L
            return JSONObject().put("ok", false)
                .put("confirmed", false)
                .put("error", "user_denied")
                .put("next_step", "Пользователь отклонил действие. Немедленно остановись и сообщи ему об этом.")
                .toString()
        }
        val token = UUID.randomUUID().toString()
        activeConfirmationToken = token
        activeConfirmationExpiresAt = System.currentTimeMillis() + CONFIRMATION_TTL_MS
        return JSONObject().put("ok", true)
            .put("confirmed", true)
            .put("confirmation_id", token)
            .put("expires_in_sec", CONFIRMATION_TTL_MS / 1000)
            .put("next_step", "Передай confirmation_id в следующий clickAt для подтверждённого опасного действия.")
            .toString()
    }

    private suspend fun requireService(): AgentAccessibilityService =
        AgentAccessibilityService.instanceOrNull() ?: throw IllegalStateException(
            "Служба специальных возможностей «DeepSeek Android Agent» выключена или ещё не подключена. Попроси пользователя включить её в Настройках → Специальные возможности (кнопка «Включить службу» в приложении)."
        )

    private fun function(
        name: String,
        description: String,
        properties: JSONObject,
        required: List<String> = emptyList()
    ): JSONObject {
        val parameters = JSONObject()
            .put("type", "object")
            .put("properties", properties)
        if (required.isNotEmpty()) {
            parameters.put("required", JSONArray(required))
        }
        return JSONObject().put("type", "function").put(
            "function",
            JSONObject()
                .put("name", name)
                .put("description", description)
                .put("parameters", parameters)
        )
    }

    private fun stringProperty(description: String): JSONObject =
        JSONObject().put("type", "string").put("description", description)

    private fun numberProperty(description: String): JSONObject =
        JSONObject().put("type", "number").put("description", description)

    private fun integerProperty(description: String, minimum: Int, maximum: Int): JSONObject =
        JSONObject().put("type", "integer")
            .put("description", description)
            .put("minimum", minimum)
            .put("maximum", maximum)

    private fun booleanProperty(description: String): JSONObject =
        JSONObject().put("type", "boolean").put("description", description)

    private fun enumProperty(description: String, values: List<String>): JSONObject =
        JSONObject().put("type", "string")
            .put("description", description)
            .put("enum", JSONArray(values))

    private fun doubleArg(args: JSONObject, key: String): Double? {
        if (!args.has(key) || args.isNull(key)) return null
        return when (val raw = args.opt(key)) {
            is Number -> raw.toDouble()
            is String -> raw.trim().replace(',', '.').toDoubleOrNull()
            else -> null
        }?.takeIf { it.isFinite() }
    }

    private fun intArg(args: JSONObject, key: String, default: Int): Int {
        val raw = doubleArg(args, key) ?: return default
        return raw.toInt()
    }

    private fun errorJson(message: String): String =
        JSONObject().put("ok", false).put("error", message).toString()

    private fun userDeniedJson(actionDescription: String): String =
        JSONObject().put("ok", false)
            .put("error", "user_denied")
            .put(
                "message",
                "Пользователь отклонил действие: $actionDescription. Немедленно остановись, не пытайся повторить или обойти отказ, сообщи пользователю о результате."
            )
            .toString()

    companion object {
        private const val CONFIRMATION_TTL_MS = 120_000L
        private const val MAX_INPUT_TEXT_LENGTH = 4000
    }
}
