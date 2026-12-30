package com.cl0udly.deepseekagent.agent

import org.mozilla.javascript.BaseFunction
import org.mozilla.javascript.ClassShutter
import org.mozilla.javascript.Context
import org.mozilla.javascript.ContextFactory
import org.mozilla.javascript.Scriptable
import org.mozilla.javascript.ScriptableObject
import org.mozilla.javascript.Undefined

object CodeRunner {

    data class Result(
        val stdout: String,
        val result: String?,
        val error: String?,
        val timedOut: Boolean,
        val durationMs: Long
    ) {
        val ok: Boolean get() = error == null
    }

    private class ScriptTimeoutException : RuntimeException("script timeout")

    private class SandboxContextFactory(private val deadlineNanos: Long) : ContextFactory() {
        override fun makeContext(): Context {
            val context = super.makeContext()
            context.optimizationLevel = -1
            context.instructionObserverThreshold = INSTRUCTION_OBSERVER_THRESHOLD
            context.maximumInterpreterStackDepth = MAX_STACK_DEPTH
            context.languageVersion = Context.VERSION_ES6
            return context
        }

        override fun hasFeature(cx: Context, featureIndex: Int): Boolean {
            if (featureIndex == Context.FEATURE_ENHANCED_JAVA_ACCESS) return false
            return super.hasFeature(cx, featureIndex)
        }

        override fun observeInstructionCount(cx: Context, instructionCount: Int) {
            if (System.nanoTime() > deadlineNanos) {
                throw ScriptTimeoutException()
            }
        }
    }

    fun run(code: String, timeoutMs: Int = DEFAULT_TIMEOUT_MS): Result {
        if (code.isBlank()) {
            return Result("", null, "Пустой код: нечего выполнять.", false, 0)
        }
        if (code.length > MAX_CODE_LENGTH) {
            return Result("", null, "Код слишком длинный (максимум $MAX_CODE_LENGTH символов).", false, 0)
        }
        val effectiveTimeout = timeoutMs.coerceIn(MIN_TIMEOUT_MS, MAX_TIMEOUT_MS)
        val started = System.nanoTime()
        val deadline = started + effectiveTimeout.toLong() * 1_000_000L
        val output = StringBuilder()
        val factory = SandboxContextFactory(deadline)
        var enteredContext: Context? = null

        return try {
            val cx = factory.enterContext()
            enteredContext = cx
            cx.optimizationLevel = -1
            cx.instructionObserverThreshold = INSTRUCTION_OBSERVER_THRESHOLD
            cx.maximumInterpreterStackDepth = MAX_STACK_DEPTH
            cx.languageVersion = Context.VERSION_ES6
            cx.setClassShutter(ClassShutter { false })

            val scope = cx.initSafeStandardObjects()
            val printFunction = object : BaseFunction() {
                override fun call(
                    cx: Context?,
                    scope: Scriptable?,
                    thisObj: Scriptable?,
                    args: Array<out Any>?
                ): Any? {
                    val line = (args ?: emptyArray()).joinToString(" ") { stringify(it) }
                    appendOutput(output, line)
                    return Undefined.instance
                }
            }
            ScriptableObject.putProperty(scope, "print", printFunction)
            val console = cx.newObject(scope)
            ScriptableObject.putProperty(console, "log", printFunction)
            ScriptableObject.putProperty(console, "info", printFunction)
            ScriptableObject.putProperty(console, "warn", printFunction)
            ScriptableObject.putProperty(console, "error", printFunction)
            ScriptableObject.putProperty(scope, "console", console)

            val raw = cx.evaluateString(scope, code, "agent.js", 1, null)
            val resultText = when {
                raw == null || raw === Undefined.instance -> null
                else -> {
                    val text = stringify(raw)
                    if (text.length > MAX_RESULT_CHARS) text.take(MAX_RESULT_CHARS) + "…" else text
                }
            }
            val stdout = output.toString().trimEnd('\n')
            Result(
                stdout = if (stdout.length > MAX_OUTPUT_CHARS) stdout.take(MAX_OUTPUT_CHARS) + "\n… (вывод обрезан)" else stdout,
                result = resultText,
                error = null,
                timedOut = false,
                durationMs = elapsedMs(started)
            )
        } catch (_: ScriptTimeoutException) {
            Result(
                stdout = output.toString().trimEnd('\n'),
                result = null,
                error = "Превышено время выполнения (${effectiveTimeout} мс). Возможно, бесконечный цикл.",
                timedOut = true,
                durationMs = elapsedMs(started)
            )
        } catch (_: StackOverflowError) {
            Result(
                stdout = output.toString().trimEnd('\n'),
                result = null,
                error = "Переполнение стека: слишком глубокая рекурсия.",
                timedOut = false,
                durationMs = elapsedMs(started)
            )
        } catch (e: Exception) {
            Result(
                stdout = output.toString().trimEnd('\n'),
                result = null,
                error = e.message ?: e.javaClass.simpleName,
                timedOut = false,
                durationMs = elapsedMs(started)
            )
        } finally {
            if (enteredContext != null) {
                Context.exit()
            }
        }
    }

    private fun appendOutput(output: StringBuilder, line: String) {
        val remaining = MAX_OUTPUT_CHARS - output.length
        if (remaining <= 0) return
        val cut = if (line.length <= remaining - 1) line else line.take(maxOf(0, remaining - 3)) + "…"
        output.append(cut).append('\n')
    }

    private fun stringify(value: Any?): String {
        if (value == null) return "null"
        return try {
            Context.toString(value)
        } catch (_: Exception) {
            value.javaClass.name
        }
    }

    private fun elapsedMs(startedNanos: Long): Long =
        (System.nanoTime() - startedNanos) / 1_000_000L

    private const val INSTRUCTION_OBSERVER_THRESHOLD = 10_000
    private const val MAX_STACK_DEPTH = 400
    const val DEFAULT_TIMEOUT_MS = 5000
    const val MIN_TIMEOUT_MS = 200
    const val MAX_TIMEOUT_MS = 15000
    const val MAX_CODE_LENGTH = 20_000
    const val MAX_OUTPUT_CHARS = 6000
    const val MAX_RESULT_CHARS = 4000
}
