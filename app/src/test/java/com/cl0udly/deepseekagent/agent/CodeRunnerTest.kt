package com.cl0udly.deepseekagent.agent

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CodeRunnerTest {

    @Test
    fun evaluatesExpressionAndCollectsOutput() {
        val result = CodeRunner.run(
            """
            const a = 21;
            print('a =', a);
            console.log(JSON.stringify({ answer: a * 2 }));
            a * 2;
            """.trimIndent(),
            timeoutMs = 3000
        )
        assertTrue("Ошибка: ${result.error}", result.ok)
        assertNull(result.error)
        assertEquals("42", result.result)
        assertTrue(result.stdout.contains("a = 21"))
        assertTrue(result.stdout.contains("{\"answer\":42}"))
        assertFalse(result.timedOut)
    }

    @Test
    fun blocksAccessToJavaClasses() {
        val result = CodeRunner.run(
            "const f = new java.io.File('/'); f.exists();",
            timeoutMs = 2000
        )
        assertFalse(result.ok)
        assertNotNull(result.error)
        assertNull(result.result)
    }

    @Test
    fun packagesAndJavaAreNotExposed() {
        val result = CodeRunner.run(
            "typeof Packages + ':' + typeof java",
            timeoutMs = 2000
        )
        assertTrue("Ошибка: ${result.error}", result.ok)
        assertEquals("undefined:undefined", result.result)
    }

    @Test
    fun stopsInfiniteLoopByTimeout() {
        val started = System.currentTimeMillis()
        val result = CodeRunner.run("while (true) {}", timeoutMs = 200)
        val elapsed = System.currentTimeMillis() - started
        assertTrue("Ожидался таймаут", result.timedOut)
        assertFalse(result.ok)
        assertTrue("Таймаут сработал слишком поздно: ${elapsed} мс", elapsed < 5000)
    }

    @Test
    fun reportsSyntaxErrorWithoutCrashing() {
        val result = CodeRunner.run("function (", timeoutMs = 2000)
        assertFalse(result.ok)
        assertNotNull(result.error)
        assertFalse(result.timedOut)
    }

    @Test
    fun handlesEmptyCode() {
        val result = CodeRunner.run("   ", timeoutMs = 1000)
        assertFalse(result.ok)
        assertNotNull(result.error)
    }
}
