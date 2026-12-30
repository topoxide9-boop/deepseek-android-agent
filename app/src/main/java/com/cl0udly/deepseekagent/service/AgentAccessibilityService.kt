package com.cl0udly.deepseekagent.service

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.Path
import android.graphics.Rect
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import kotlin.coroutines.resume
import kotlin.math.roundToInt

class AgentAccessibilityService : AccessibilityService() {

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
        _connected.value = true
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) = Unit

    override fun onInterrupt() = Unit

    override fun onUnbind(intent: Intent?): Boolean {
        clearInstance()
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        clearInstance()
        super.onDestroy()
    }

    private fun clearInstance() {
        if (instance === this) {
            instance = null
        }
        _connected.value = false
    }

    suspend fun snapshot(maxNodes: Int): String = withContext(Dispatchers.Main.immediate) {
        buildUiTree(maxNodes.coerceIn(MIN_NODES, MAX_NODES))
    }

    suspend fun screenSize(): IntArray = withContext(Dispatchers.Main.immediate) {
        val metrics = resources.displayMetrics
        intArrayOf(metrics.widthPixels, metrics.heightPixels)
    }

    suspend fun describeTargetLabels(x: Float, y: Float): List<String> =
        withContext(Dispatchers.Main.immediate) {
            val root = rootInActiveWindow ?: return@withContext emptyList()
            collectLabelsAt(root, x, y)
        }

    suspend fun clickAt(x: Float, y: Float): Boolean = withContext(Dispatchers.Main.immediate) {
        val path = Path().apply { moveTo(x, y) }
        dispatch(path, 0L, CLICK_DURATION_MS)
    }

    suspend fun swipe(x1: Float, y1: Float, x2: Float, y2: Float, durationMs: Long): Boolean =
        withContext(Dispatchers.Main.immediate) {
            val path = Path().apply {
                moveTo(x1, y1)
                lineTo(x2, y2)
            }
            dispatch(path, 0L, durationMs.coerceIn(MIN_SWIPE_MS, MAX_SWIPE_MS))
        }

    suspend fun inputText(text: String, submit: Boolean): String = withContext(Dispatchers.Main.immediate) {
        val root = rootInActiveWindow
            ?: throw IllegalStateException("Нет активного окна: некуда вводить текст.")
        val focused = root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
        var target = if (focused != null && focused.isEditable && focused.isVisibleToUser) focused else null
        if (target == null) {
            target = findFirstEditable(root)
        }
        if (target == null) {
            throw IllegalStateException(
                "На экране нет активного или видимого поля ввода. Сначала откройте экран с полем (get_ui_tree) и нажмите на него через clickAt."
            )
        }
        target.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
        val arguments = Bundle().apply {
            putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text)
        }
        val applied = target.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, arguments)
        if (!applied) {
            throw IllegalStateException(
                "Поле ввода не приняло текст (ACTION_SET_TEXT вернул false). Возможно, поле только для чтения или защищено."
            )
        }
        var submitNote = ""
        if (submit) {
            val submitted = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                target.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER.id)
            } else {
                target.performAction(AccessibilityNodeInfo.ACTION_CLICK)
            }
            submitNote = if (submitted) " Отправка (IME Enter) выполнена." else " Не удалось нажать «Отправить» на клавиатуре — нажмите кнопку отправки через clickAt."
        }
        "Текст введён (${text.length} симв.).$submitNote"
    }

    suspend fun pressKey(key: String): Boolean = withContext(Dispatchers.Main.immediate) {
        val action = when (key.lowercase()) {
            "back" -> GLOBAL_ACTION_BACK
            "home" -> GLOBAL_ACTION_HOME
            "recents" -> GLOBAL_ACTION_RECENTS
            "notifications" -> GLOBAL_ACTION_NOTIFICATIONS
            "quick_settings" -> GLOBAL_ACTION_QUICK_SETTINGS
            else -> throw IllegalArgumentException(
                "Неизвестная кнопка «$key». Доступны: back, home, recents, notifications, quick_settings."
            )
        }
        performGlobalAction(action)
    }

    suspend fun launchApp(packageName: String): String = withContext(Dispatchers.Main.immediate) {
        val pkg = packageName.trim()
        if (!PACKAGE_NAME_PATTERN.matches(pkg)) {
            throw IllegalArgumentException("Некорректное имя пакета: «$packageName».")
        }
        val intent = packageManager.getLaunchIntentForPackage(pkg)
            ?: throw IllegalArgumentException(
                "Приложение «$pkg» не найдено или у него нет запускаемой активности. Проверьте имя пакета."
            )
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED)
        val label = try {
            packageManager.getApplicationLabel(packageManager.getApplicationInfo(pkg, 0)).toString()
        } catch (_: Exception) {
            pkg
        }
        startActivity(intent)
        label
    }

    private suspend fun dispatch(path: Path, startTimeMs: Long, durationMs: Long): Boolean =
        suspendCancellableCoroutine { continuation ->
            val gesture = GestureDescription.Builder()
                .addStroke(GestureDescription.StrokeDescription(path, startTimeMs, durationMs))
                .build()
            val callback = object : GestureResultCallback() {
                override fun onCompleted(gestureDescription: GestureDescription?) {
                    if (continuation.isActive) continuation.resume(true)
                }

                override fun onCancelled(gestureDescription: GestureDescription?) {
                    if (continuation.isActive) continuation.resume(false)
                }
            }
            val accepted = try {
                dispatchGesture(gesture, callback, null)
            } catch (_: Exception) {
                false
            }
            if (!accepted && continuation.isActive) {
                continuation.resume(false)
            }
        }

    private fun buildUiTree(maxNodes: Int): String {
        val root = rootInActiveWindow
            ?: return JSONObject()
                .put("ok", false)
                .put("error", "Нет активного окна. Разблокируйте экран или откройте нужное приложение.")
                .toString()

        val metrics = resources.displayMetrics
        val rootPackage = root.packageName?.toString().orEmpty()
        val nodes = JSONArray()
        val stack = ArrayDeque<Frame>()
        stack.addLast(Frame(root, -1, 0))
        var visited = 0
        var truncated = false

        while (stack.isNotEmpty()) {
            if (nodes.length() >= maxNodes || visited >= MAX_VISITED_NODES) {
                truncated = true
                break
            }
            val frame = stack.removeLast()
            visited++
            val node = frame.node

            val visible = try {
                node.isVisibleToUser
            } catch (_: Exception) {
                false
            }
            if (!visible) continue

            if (frame.depth > MAX_TREE_DEPTH) {
                truncated = true
                continue
            }

            val bounds = Rect()
            node.getBoundsInScreen(bounds)
            if (bounds.width() <= 0 || bounds.height() <= 0) {
                pushChildren(node, stack, frame.parentIndex, frame.depth + 1)
                continue
            }

            val text = normalize(node.text?.toString(), MAX_TEXT_LENGTH)
            val desc = normalize(node.contentDescription?.toString(), MAX_DESC_LENGTH)
            val viewId = node.viewIdResourceName.orEmpty().take(MAX_ID_LENGTH)
            val hint = normalize(node.hintText?.toString(), MAX_HINT_LENGTH)
            val className = node.className?.toString()?.substringAfterLast('.')?.take(MAX_CLASS_LENGTH).orEmpty()
            val clickable = node.isClickable
            val editable = node.isEditable
            val scrollable = node.isScrollable
            val focused = node.isFocused
            val checkable = node.isCheckable
            val checked = node.isChecked
            val enabled = node.isEnabled
            val important = frame.depth == 0 || text.isNotEmpty() || desc.isNotEmpty() ||
                viewId.isNotEmpty() || hint.isNotEmpty() || clickable || editable || scrollable ||
                focused || checkable

            var includedParent = frame.parentIndex
            if (important) {
                val item = JSONObject()
                item.put("i", nodes.length())
                item.put("parent", frame.parentIndex)
                item.put("depth", frame.depth)
                if (className.isNotEmpty()) item.put("class", className)
                if (text.isNotEmpty()) item.put("text", text)
                if (desc.isNotEmpty()) item.put("desc", desc)
                if (viewId.isNotEmpty()) item.put("id", viewId)
                if (hint.isNotEmpty()) item.put("hint", hint)
                item.put(
                    "bounds",
                    JSONArray().put(bounds.left).put(bounds.top).put(bounds.right).put(bounds.bottom)
                )
                if (clickable) item.put("clickable", true)
                if (editable) item.put("editable", true)
                if (scrollable) item.put("scrollable", true)
                if (focused) item.put("focused", true)
                if (checkable) {
                    item.put("checkable", true)
                    item.put("checked", checked)
                }
                if (!enabled) item.put("enabled", false)
                val pkg = node.packageName?.toString().orEmpty()
                if (pkg.isNotEmpty() && pkg != rootPackage) item.put("pkg", pkg)
                includedParent = nodes.length()
                nodes.put(item)
            }

            if (nodes.length() >= maxNodes) {
                if (node.childCount > 0 || stack.isNotEmpty()) truncated = true
                continue
            }

            if (frame.depth < MAX_TREE_DEPTH) {
                pushChildren(node, stack, includedParent, frame.depth + 1)
            } else {
                truncated = true
            }
        }

        if (stack.isNotEmpty()) truncated = true

        return JSONObject().apply {
            put("ok", true)
            put("screen", JSONArray().put(metrics.widthPixels).put(metrics.heightPixels))
            put("package", rootPackage)
            put("node_count", nodes.length())
            put("truncated", truncated)
            put("nodes", nodes)
        }.toString()
    }

    private fun pushChildren(
        node: AccessibilityNodeInfo,
        stack: ArrayDeque<Frame>,
        parentIndex: Int,
        nextDepth: Int
    ) {
        val count = try {
            node.childCount
        } catch (_: Exception) {
            0
        }
        for (index in count - 1 downTo 0) {
            val child = try {
                node.getChild(index)
            } catch (_: Exception) {
                null
            } ?: continue
            stack.addLast(Frame(child, parentIndex, nextDepth))
        }
    }

    private fun findFirstEditable(root: AccessibilityNodeInfo): AccessibilityNodeInfo? {
        val queue = ArrayDeque<AccessibilityNodeInfo>()
        queue.addLast(root)
        var visited = 0
        while (queue.isNotEmpty() && visited < MAX_VISITED_NODES) {
            val node = queue.removeFirst()
            visited++
            val visible = try {
                node.isVisibleToUser
            } catch (_: Exception) {
                false
            }
            if (visible && node.isEditable && node.isEnabled) return node
            val count = try {
                node.childCount
            } catch (_: Exception) {
                0
            }
            for (index in 0 until count) {
                val child = try {
                    node.getChild(index)
                } catch (_: Exception) {
                    null
                } ?: continue
                queue.addLast(child)
            }
        }
        return null
    }

    private fun collectLabelsAt(root: AccessibilityNodeInfo, x: Float, y: Float): List<String> {
        val px = x.roundToInt()
        val py = y.roundToInt()
        val found = mutableListOf<Pair<Long, String>>()
        val stack = ArrayDeque<AccessibilityNodeInfo>()
        stack.addLast(root)
        var visited = 0
        while (stack.isNotEmpty() && visited < MAX_VISITED_NODES) {
            val node = stack.removeLast()
            visited++
            val visible = try {
                node.isVisibleToUser
            } catch (_: Exception) {
                false
            }
            if (!visible) continue
            val bounds = Rect()
            node.getBoundsInScreen(bounds)
            if (bounds.contains(px, py)) {
                val labels = listOfNotNull(
                    normalize(node.text?.toString(), MAX_LABEL_LENGTH).ifEmpty { null },
                    normalize(node.contentDescription?.toString(), MAX_LABEL_LENGTH).ifEmpty { null }
                )
                if (labels.isNotEmpty()) {
                    val area = bounds.width().toLong() * bounds.height().toLong()
                    for (label in labels) found.add(area to label)
                }
            }
            val count = try {
                node.childCount
            } catch (_: Exception) {
                0
            }
            for (index in count - 1 downTo 0) {
                val child = try {
                    node.getChild(index)
                } catch (_: Exception) {
                    null
                } ?: continue
                stack.addLast(child)
            }
        }
        return found.sortedBy { it.first }.map { it.second }.distinct().take(MAX_LABELS_AT_POINT)
    }

    private data class Frame(
        val node: AccessibilityNodeInfo,
        val parentIndex: Int,
        val depth: Int
    )

    companion object {
        private const val MIN_NODES = 20
        private const val MAX_NODES = 200
        private const val MAX_VISITED_NODES = 4000
        private const val MAX_TREE_DEPTH = 40
        private const val MAX_TEXT_LENGTH = 200
        private const val MAX_DESC_LENGTH = 180
        private const val MAX_ID_LENGTH = 180
        private const val MAX_HINT_LENGTH = 80
        private const val MAX_CLASS_LENGTH = 60
        private const val MAX_LABEL_LENGTH = 120
        private const val MAX_LABELS_AT_POINT = 8
        private const val CLICK_DURATION_MS = 60L
        private const val MIN_SWIPE_MS = 50L
        private const val MAX_SWIPE_MS = 5000L

        private val PACKAGE_NAME_PATTERN = Regex("^[A-Za-z][A-Za-z0-9_]*(\\.[A-Za-z0-9_]+)+$")

        private val _connected = MutableStateFlow(false)
        val connected: StateFlow<Boolean> = _connected.asStateFlow()

        @Volatile
        private var instance: AgentAccessibilityService? = null

        fun isConnected(): Boolean = instance != null

        fun instanceOrNull(): AgentAccessibilityService? = instance

        fun isEnabledInSettings(context: Context): Boolean {
            val expected = ComponentName(context, AgentAccessibilityService::class.java)
            val enabled = Settings.Secure.getString(
                context.contentResolver,
                Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES
            ) ?: return false
            return enabled.split(':').any { entry ->
                ComponentName.unflattenFromString(entry.trim()) == expected
            }
        }

        private fun normalize(value: String?, maxLength: Int): String {
            if (value.isNullOrBlank()) return ""
            val collapsed = value.replace(Regex("\\s+"), " ").trim()
            return if (collapsed.length > maxLength) collapsed.take(maxLength) + "…" else collapsed
        }
    }
}
