package com.cl0udly.deepseekagent.agent

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class WebToolsParserTest {

    @Test
    fun decodesDuckDuckGoRedirect() {
        val decoded = WebTools.decodeDuckDuckGoUrl(
            "//duckduckgo.com/l/?uddg=https%3A%2F%2Fexample.com%2Fpage%3Fa%3D1%26b%3D2&rut=abc"
        )
        assertEquals("https://example.com/page?a=1&b=2", decoded)
    }

    @Test
    fun ignoresDuckDuckGoAdsAndKeepsDirectLinks() {
        assertNull(WebTools.decodeDuckDuckGoUrl("https://duckduckgo.com/y.js?ad_domain=shop&u3=xyz"))
        assertEquals("https://developer.android.com/", WebTools.decodeDuckDuckGoUrl("https://developer.android.com/"))
        assertNull(WebTools.decodeDuckDuckGoUrl("javascript:alert(1)"))
    }

    @Test
    fun parsesDuckDuckGoHtmlResults() {
        val html = """
            <html><body>
              <div class="result results_links result--ad">
                <a class="result__a" href="https://duckduckgo.com/y.js?ad_domain=shop">Реклама</a>
              </div>
              <div class="result results_links">
                <h2><a class="result__a" href="//duckduckgo.com/l/?uddg=https%3A%2F%2Fkotlinlang.org%2F">Kotlin</a></h2>
                <a class="result__snippet">Язык <b>Kotlin</b> для JVM и Android</a>
              </div>
              <div class="result results_links">
                <a class="result__a" href="https://developer.android.com/">Android Developers</a>
                <div class="result__snippet">Документация Android</div>
              </div>
            </body></html>
        """.trimIndent()
        val hits = WebTools.parseDuckDuckGoHtml(html, 5)
        assertEquals(2, hits.size)
        assertEquals("Kotlin", hits[0].title)
        assertEquals("https://kotlinlang.org/", hits[0].url)
        assertTrue(hits[0].snippet.contains("Kotlin"))
        assertEquals("https://developer.android.com/", hits[1].url)
        assertEquals("Документация Android", hits[1].snippet)
    }

    @Test
    fun parsesBingHtmlResults() {
        val html = """
            <html><body>
              <ol>
                <li class="b_algo">
                  <h2><a href="https://example.org/article">Заголовок статьи</a></h2>
                  <div class="b_caption"><p>Краткое описание статьи.</p></div>
                </li>
                <li class="b_algo">
                  <h2><a href="https://example.net/">Второй результат</a></h2>
                  <div class="b_snippet">Ещё один сниппет</div>
                </li>
              </ol>
            </body></html>
        """.trimIndent()
        val hits = WebTools.parseBingHtml(html, 5)
        assertEquals(2, hits.size)
        assertEquals("https://example.org/article", hits[0].url)
        assertEquals("Краткое описание статьи.", hits[0].snippet)
        assertEquals("Ещё один сниппет", hits[1].snippet)
    }

    @Test
    fun blocksLocalAndPrivateHosts() {
        assertTrue(WebTools.isBlockedHost("localhost"))
        assertTrue(WebTools.isBlockedHost("127.0.0.1"))
        assertTrue(WebTools.isBlockedHost("192.168.1.10"))
        assertTrue(WebTools.isBlockedHost("10.0.0.5"))
        assertTrue(WebTools.isBlockedHost("169.254.169.254"))
        assertTrue(WebTools.isBlockedHost("100.64.1.1"))
        assertTrue(WebTools.isBlockedHost("fc00::1"))
        assertTrue(WebTools.isBlockedHost("::1"))
        assertFalse(WebTools.isBlockedHost("8.8.8.8"))
        assertFalse(WebTools.isBlockedHost("93.184.216.34"))
    }

    @Test
    fun normalizesWhitespace() {
        assertEquals("Привет мир", WebTools.normalizeWhitespace("  Привет\u00A0\n  мир  "))
    }
}
