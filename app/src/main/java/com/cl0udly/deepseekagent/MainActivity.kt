package com.cl0udly.deepseekagent

import android.content.Context
import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.Typeface
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.text.Spannable
import android.text.SpannableStringBuilder
import android.text.style.ForegroundColorSpan
import android.text.style.StyleSpan
import android.view.KeyEvent
import android.view.View
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.cl0udly.deepseekagent.agent.AgentException
import com.cl0udly.deepseekagent.agent.AgentLog
import com.cl0udly.deepseekagent.agent.AgentTools
import com.cl0udly.deepseekagent.agent.CodeRunner
import com.cl0udly.deepseekagent.agent.ConfirmationRequest
import com.cl0udly.deepseekagent.agent.ConversationTurn
import com.cl0udly.deepseekagent.agent.DeepSeekAgent
import com.cl0udly.deepseekagent.agent.LogType
import com.cl0udly.deepseekagent.agent.WebTools
import com.cl0udly.deepseekagent.service.AgentAccessibilityService
import com.cl0udly.deepseekagent.ui.ChatAdapter
import com.cl0udly.deepseekagent.ui.ChatMessage
import com.cl0udly.deepseekagent.ui.ChatRole
import com.cl0udly.deepseekagent.ui.FloatingStopOverlay
import com.google.android.material.button.MaterialButton
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.textfield.TextInputEditText
import kotlinx.coroutines.CancellableContinuation
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.coroutines.resume

class MainActivity : AppCompatActivity() {

    private lateinit var rvChat: RecyclerView
    private lateinit var chatAdapter: ChatAdapter
    private lateinit var etInput: EditText
    private lateinit var etApiKey: TextInputEditText
    private lateinit var btnSend: ImageButton
    private lateinit var btnSaveKey: MaterialButton
    private lateinit var btnAccessibility: MaterialButton
    private lateinit var btnOverlay: MaterialButton
    private lateinit var tvSubtitle: TextView
    private lateinit var tvKeyStatus: TextView
    private lateinit var tvLogs: TextView
    private lateinit var tvLogCount: TextView
    private lateinit var scrollLogs: ScrollView
    private lateinit var btnClearLogs: TextView
    private lateinit var settingsContent: View
    private lateinit var ivChevron: ImageView

    private val chatMessages = mutableListOf<ChatMessage>()
    private val apiHistory = mutableListOf<ConversationTurn>()
    private val logBuilder = SpannableStringBuilder()
    private var logEntriesCount = 0
    private var settingsExpanded = true
    private var isRunning = false
    private var currentJob: Job? = null
    private var pendingConfirmation: CancellableContinuation<Boolean>? = null
    private val timeFormat = SimpleDateFormat("HH:mm:ss", Locale.getDefault())

    private lateinit var tools: AgentTools
    private lateinit var agent: DeepSeekAgent
    private lateinit var overlay: FloatingStopOverlay

    private val prefs by lazy {
        getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    }

    private val apiKey: String
        get() = prefs.getString(KEY_API_KEY, "").orEmpty().trim()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        bindViews()
        setupChat()
        setupSettings()
        setupInput()

        overlay = FloatingStopOverlay(this) { stopCurrentTask() }
        tools = AgentTools(applicationContext, WebTools()) { request -> askConfirmation(request) }
        agent = DeepSeekAgent(apiKeyProvider = { apiKey }, tools = tools)

        etApiKey.setText(apiKey)
        updateKeyStatus()
        settingsExpanded = apiKey.isBlank()
        renderSettingsExpanded(animate = false)
        refreshStatusUi()

        addChat(ChatMessage(ChatRole.ASSISTANT, getString(R.string.welcome_message)), scroll = false)

        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                AgentAccessibilityService.connected.collect {
                    refreshStatusUi()
                }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        refreshStatusUi()
        if (isRunning) {
            overlay.show()
        } else {
            overlay.hide()
        }
    }

    override fun onDestroy() {
        currentJob?.cancel()
        pendingConfirmation?.let { continuation ->
            if (continuation.isActive) continuation.resume(false)
        }
        pendingConfirmation = null
        overlay.hide()
        agent.close()
        super.onDestroy()
    }

    private fun bindViews() {
        rvChat = findViewById(R.id.rvChat)
        etInput = findViewById(R.id.etInput)
        etApiKey = findViewById(R.id.etApiKey)
        btnSend = findViewById(R.id.btnSend)
        btnSaveKey = findViewById(R.id.btnSaveKey)
        btnAccessibility = findViewById(R.id.btnAccessibility)
        btnOverlay = findViewById(R.id.btnOverlay)
        tvSubtitle = findViewById(R.id.tvSubtitle)
        tvKeyStatus = findViewById(R.id.tvKeyStatus)
        tvLogs = findViewById(R.id.tvLogs)
        tvLogCount = findViewById(R.id.tvLogCount)
        scrollLogs = findViewById(R.id.scrollLogs)
        btnClearLogs = findViewById(R.id.btnClearLogs)
        settingsContent = findViewById(R.id.settingsContent)
        ivChevron = findViewById(R.id.ivChevron)
    }

    private fun setupChat() {
        chatAdapter = ChatAdapter()
        rvChat.layoutManager = LinearLayoutManager(this)
        rvChat.adapter = chatAdapter
    }

    private fun setupSettings() {
        findViewById<View>(R.id.rowSettingsHeader).setOnClickListener {
            settingsExpanded = !settingsExpanded
            renderSettingsExpanded(animate = true)
        }

        btnSaveKey.setOnClickListener { saveApiKey() }

        etApiKey.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_DONE) {
                saveApiKey()
                true
            } else {
                false
            }
        }

        btnAccessibility.setOnClickListener { openAccessibilitySettings() }

        btnOverlay.setOnClickListener { openOverlaySettings() }

        btnClearLogs.setOnClickListener {
            logBuilder.clear()
            logBuilder.clearSpans()
            logEntriesCount = 0
            tvLogCount.text = "0"
            tvLogs.text = getString(R.string.logs_cleared)
        }
    }

    private fun setupInput() {
        btnSend.setOnClickListener {
            if (isRunning) {
                stopCurrentTask()
            } else {
                sendCurrentInput()
            }
        }

        etInput.setOnEditorActionListener { _, actionId, event ->
            val sendByAction = actionId == EditorInfo.IME_ACTION_SEND || actionId == EditorInfo.IME_ACTION_DONE
            val sendByEnter = event != null &&
                event.keyCode == KeyEvent.KEYCODE_ENTER &&
                event.action == KeyEvent.ACTION_DOWN &&
                !event.isShiftPressed
            if (sendByAction || sendByEnter) {
                if (isRunning) {
                    stopCurrentTask()
                } else {
                    sendCurrentInput()
                }
                true
            } else {
                false
            }
        }
    }

    private fun renderSettingsExpanded(animate: Boolean) {
        settingsContent.visibility = if (settingsExpanded) View.VISIBLE else View.GONE
        val targetRotation = if (settingsExpanded) 180f else 0f
        if (animate) {
            ivChevron.animate().rotation(targetRotation).setDuration(160).start()
        } else {
            ivChevron.rotation = targetRotation
        }
    }

    private fun updateKeyStatus() {
        val key = apiKey
        if (key.isBlank()) {
            tvKeyStatus.setText(R.string.key_not_saved)
            tvKeyStatus.setTextColor(getColor(R.color.on_surface_variant))
        } else {
            tvKeyStatus.text = getString(R.string.key_saved, key.takeLast(4))
            tvKeyStatus.setTextColor(getColor(R.color.secondary))
        }
    }

    private fun refreshStatusUi() {
        val keySaved = apiKey.isNotBlank()
        val enabled = AgentAccessibilityService.isEnabledInSettings(this)
        val connected = AgentAccessibilityService.connected.value
        val overlayAllowed = Settings.canDrawOverlays(this)

        btnAccessibility.setText(
            when {
                enabled && connected -> R.string.btn_access_settings
                enabled -> R.string.btn_access_starting
                else -> R.string.btn_access_enable
            }
        )
        btnOverlay.setText(
            if (overlayAllowed) R.string.btn_overlay_enabled else R.string.btn_overlay_enable
        )
        tvSubtitle.setText(
            when {
                !keySaved -> R.string.subtitle_need_key
                !connected -> R.string.subtitle_need_access
                else -> R.string.subtitle_ready
            }
        )
    }

    private fun saveApiKey() {
        val key = etApiKey.text?.toString()?.trim().orEmpty()
        if (key.isEmpty()) {
            Toast.makeText(this, R.string.toast_key_empty, Toast.LENGTH_SHORT).show()
            return
        }
        prefs.edit().putString(KEY_API_KEY, key).apply()
        updateKeyStatus()
        refreshStatusUi()
        Toast.makeText(this, R.string.toast_key_saved, Toast.LENGTH_SHORT).show()
        hideKeyboard(etApiKey)
        etApiKey.clearFocus()
        settingsExpanded = false
        renderSettingsExpanded(animate = true)
    }

    private fun openAccessibilitySettings() {
        try {
            startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
        } catch (_: Exception) {
            Toast.makeText(this, R.string.toast_no_accessibility_settings, Toast.LENGTH_SHORT).show()
        }
    }

    private fun openOverlaySettings() {
        try {
            startActivity(
                Intent(
                    Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                    Uri.parse("package:$packageName")
                )
            )
        } catch (_: Exception) {
            try {
                startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION))
            } catch (_: Exception) {
                Toast.makeText(this, R.string.toast_no_overlay_settings, Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun sendCurrentInput() {
        if (isRunning) return
        val text = etInput.text?.toString()?.trim().orEmpty()
        if (text.isEmpty()) return

        if (apiKey.isBlank()) {
            appendLog(AgentLog(LogType.ERROR, "API-ключ не сохранён — запрос не отправлен"))
            addChat(ChatMessage(ChatRole.ERROR, getString(R.string.msg_no_key)))
            settingsExpanded = true
            renderSettingsExpanded(animate = true)
            etApiKey.requestFocus()
            showKeyboard(etApiKey)
            return
        }

        etInput.setText("")
        addChat(ChatMessage(ChatRole.USER, text))
        if (settingsExpanded) {
            settingsExpanded = false
            renderSettingsExpanded(animate = true)
        }
        startAgentTask(text)
    }

    private fun startAgentTask(userText: String) {
        chatMessages.add(ChatMessage(ChatRole.ASSISTANT, ChatAdapter.PENDING_TEXT))
        chatAdapter.submit(chatMessages.toList())
        scrollChatToBottom()
        setRunning(true)

        val historySnapshot = apiHistory.toList()
        val job = lifecycleScope.launch(start = CoroutineStart.LAZY) {
            try {
                val answer = agent.run(
                    userMessage = userText,
                    history = historySnapshot,
                    onLog = { entry -> runOnUiThread { appendLog(entry) } }
                )
                apiHistory.add(ConversationTurn("user", userText))
                apiHistory.add(ConversationTurn("assistant", answer))
                trimApiHistory()
                replacePendingAssistant(answer, asError = false)
            } catch (e: CancellationException) {
                appendLog(AgentLog(LogType.ERROR, getString(R.string.log_stopped)))
                replacePendingAssistant(getString(R.string.msg_stopped), asError = true)
                throw e
            } catch (e: AgentException) {
                handleAgentFailure(e.message ?: "Ошибка агента.")
            } catch (e: Exception) {
                handleAgentFailure(
                    e.message?.takeIf { it.isNotBlank() }
                        ?: "Неизвестная ошибка (${e.javaClass.simpleName})."
                )
            } finally {
                currentJob = null
                setRunning(false)
            }
        }
        currentJob = job
        job.start()
    }

    private fun handleAgentFailure(message: String) {
        appendLog(AgentLog(LogType.ERROR, message))
        replacePendingAssistant(message, asError = true)
    }

    private fun stopCurrentTask() {
        val job = currentJob
        if (job != null && job.isActive) {
            appendLog(AgentLog(LogType.INFO, "Нажата кнопка «Стоп»: отменяю текущую задачу…"))
            job.cancel()
        } else {
            appendLog(AgentLog(LogType.INFO, "Нет активной задачи для остановки."))
        }
    }

    private fun replacePendingAssistant(text: String, asError: Boolean) {
        if (chatMessages.isEmpty()) return
        val lastIndex = chatMessages.lastIndex
        if (chatMessages[lastIndex].content != ChatAdapter.PENDING_TEXT) return
        chatMessages[lastIndex] = ChatMessage(
            role = if (asError) ChatRole.ERROR else ChatRole.ASSISTANT,
            content = text
        )
        chatAdapter.submit(chatMessages.toList())
        scrollChatToBottom()
    }

    private fun addChat(message: ChatMessage, scroll: Boolean = true) {
        chatMessages.add(message)
        chatAdapter.submit(chatMessages.toList())
        if (scroll) scrollChatToBottom()
    }

    private fun scrollChatToBottom() {
        rvChat.post {
            if (chatMessages.isNotEmpty()) {
                rvChat.smoothScrollToPosition(chatMessages.size - 1)
            }
        }
    }

    private fun setRunning(running: Boolean) {
        isRunning = running
        if (running) {
            btnSend.setImageResource(R.drawable.ic_stop)
            btnSend.contentDescription = getString(R.string.stop)
            btnSend.backgroundTintList = ColorStateList.valueOf(getColor(R.color.error))
            overlay.show()
        } else {
            btnSend.setImageResource(R.drawable.ic_send)
            btnSend.contentDescription = getString(R.string.send)
            btnSend.backgroundTintList = ColorStateList.valueOf(getColor(R.color.primary))
            overlay.hide()
        }
    }

    private fun trimApiHistory() {
        while (apiHistory.size > MAX_HISTORY_TURNS) {
            apiHistory.removeAt(0)
        }
        while (apiHistory.isNotEmpty() && apiHistory.first().role != "user") {
            apiHistory.removeAt(0)
        }
    }

    private suspend fun askConfirmation(request: ConfirmationRequest): Boolean {
        return withContext(Dispatchers.Main.immediate) {
            appendLog(AgentLog(LogType.INFO, getString(R.string.log_confirmation, request.action)))
            if (isFinishing || isDestroyed) return@withContext false
            suspendCancellableCoroutine { continuation ->
                pendingConfirmation?.let { previous ->
                    if (previous.isActive) previous.resume(false)
                }
                pendingConfirmation = continuation
                val dialog = MaterialAlertDialogBuilder(this@MainActivity)
                    .setTitle(R.string.confirm_title)
                    .setMessage("${request.action}\n\n${request.details}")
                    .setPositiveButton(R.string.confirm_positive) { _, _ ->
                        finishConfirmation(continuation, true)
                    }
                    .setNegativeButton(R.string.confirm_negative) { _, _ ->
                        finishConfirmation(continuation, false)
                    }
                    .setOnCancelListener {
                        finishConfirmation(continuation, false)
                    }
                    .create()
                dialog.setOnDismissListener {
                    if (pendingConfirmation === continuation) pendingConfirmation = null
                }
                continuation.invokeOnCancellation {
                    if (pendingConfirmation === continuation) pendingConfirmation = null
                    runOnUiThread {
                        try {
                            if (dialog.isShowing) dialog.dismiss()
                        } catch (_: Exception) {
                        }
                    }
                }
                dialog.show()
            }
        }
    }

    private fun finishConfirmation(continuation: CancellableContinuation<Boolean>, approved: Boolean) {
        if (continuation.isActive) {
            val resultWord = getString(
                if (approved) R.string.confirmation_approved else R.string.confirmation_denied
            )
            appendLog(AgentLog(LogType.INFO, getString(R.string.log_confirmation_result, resultWord)))
        }
        if (pendingConfirmation === continuation) {
            pendingConfirmation = null
        }
        if (continuation.isActive) {
            continuation.resume(approved)
        }
    }

    private fun appendLog(entry: AgentLog) {
        if (logEntriesCount == 0) {
            logBuilder.clear()
            logBuilder.clearSpans()
            tvLogs.text = ""
        }
        logEntriesCount++

        val time = timeFormat.format(Date(entry.timeMs))
        val (label, color) = when (entry.type) {
            LogType.INFO -> "INFO" to COLOR_LOG_INFO
            LogType.THOUGHT -> "THINK" to COLOR_LOG_THOUGHT
            LogType.TOOL_CALL -> "TOOL" to COLOR_LOG_TOOL
            LogType.TOOL_RESULT -> "RESULT" to COLOR_LOG_RESULT
            LogType.FINAL -> "ANSWER" to COLOR_LOG_FINAL
            LogType.ERROR -> "ERROR" to COLOR_LOG_ERROR
        }

        val timeStart = logBuilder.length
        logBuilder.append("[$time] ")
        logBuilder.setSpan(
            ForegroundColorSpan(COLOR_LOG_TIME),
            timeStart,
            logBuilder.length,
            Spannable.SPAN_EXCLUSIVE_EXCLUSIVE
        )

        val labelStart = logBuilder.length
        logBuilder.append(label)
        logBuilder.setSpan(
            ForegroundColorSpan(color),
            labelStart,
            logBuilder.length,
            Spannable.SPAN_EXCLUSIVE_EXCLUSIVE
        )
        logBuilder.setSpan(
            StyleSpan(Typeface.BOLD),
            labelStart,
            logBuilder.length,
            Spannable.SPAN_EXCLUSIVE_EXCLUSIVE
        )

        logBuilder.append("  ")
        val textStart = logBuilder.length
        val compact = entry.text.replace(Regex("\\s+"), " ").trim()
        logBuilder.append(compact.take(MAX_LOG_ENTRY_CHARS))
        logBuilder.setSpan(
            ForegroundColorSpan(color),
            textStart,
            logBuilder.length,
            Spannable.SPAN_EXCLUSIVE_EXCLUSIVE
        )
        logBuilder.append("\n\n")

        if (logBuilder.length > MAX_LOG_BUFFER_CHARS) {
            val cutFrom = logBuilder.length - MAX_LOG_BUFFER_CHARS
            val boundary = logBuilder.indexOf("\n\n", cutFrom)
            val cutTo = if (boundary >= 0) boundary + 2 else cutFrom
            logBuilder.delete(0, cutTo.coerceAtMost(logBuilder.length))
        }

        tvLogs.text = logBuilder
        tvLogCount.text = logEntriesCount.toString()
        scrollLogs.post { scrollLogs.fullScroll(View.FOCUS_DOWN) }
    }

    private fun hideKeyboard(view: View) {
        val manager = getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
        manager.hideSoftInputFromWindow(view.windowToken, 0)
    }

    private fun showKeyboard(view: View) {
        val manager = getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
        view.postDelayed({
            view.requestFocus()
            manager.showSoftInput(view, InputMethodManager.SHOW_IMPLICIT)
        }, 150)
    }

    companion object {
        private const val PREFS_NAME = "deepseek_agent_prefs"
        private const val KEY_API_KEY = "deepseek_api_key"
        private const val MAX_HISTORY_TURNS = 20
        private const val MAX_LOG_ENTRY_CHARS = 1800
        private const val MAX_LOG_BUFFER_CHARS = 24_000

        private val COLOR_LOG_TIME = 0xFF8291AD.toInt()
        private val COLOR_LOG_INFO = 0xFF94A9D6.toInt()
        private val COLOR_LOG_THOUGHT = 0xFFC4B5FD.toInt()
        private val COLOR_LOG_TOOL = 0xFF7DD3FC.toInt()
        private val COLOR_LOG_RESULT = 0xFF86EFAC.toInt()
        private val COLOR_LOG_FINAL = 0xFFFDE68A.toInt()
        private val COLOR_LOG_ERROR = 0xFFFCA5A5.toInt()
    }
}
