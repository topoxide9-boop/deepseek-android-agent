package com.cl0udly.deepseekagent.agent

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.FormBody
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import org.jsoup.Jsoup
import org.jsoup.nodes.Element
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.Inet4Address
import java.net.Inet6Address
import java.net.InetAddress
import java.net.URI
import java.nio.charset.Charset
import java.util.concurrent.TimeUnit

class WebTools(
    private val searchClient: OkHttpClient = newSearchClient(),
    private val fetchClient: OkHttpClient = newFetchClient()
) {

    data class SearchHit(val title: String, val url: String, val snippet: String)

    data class SearchResponse(val hits: List<SearchHit>, val provider: String)

    data class FetchResult(
        val url: String,
        val title: String,
        val text: String,
        val truncated: Boolean
    )

    class WebException(message: String) : IOException(message)

    suspend fun search(query: String, maxResults: Int = 5): SearchResponse = withContext(Dispatchers.IO) {
        val cleanQuery = query.trim()
        if (cleanQuery.isEmpty()) throw WebException("Пустой поисковый запрос.")
        val limit = maxResults.coerceIn(1, 10)
        val errors = mutableListOf<String>()
        val providers: List<Pair<String, (String, Int) -> List<SearchHit>>> = listOf(
            "DuckDuckGo HTML" to ::searchDuckDuckGoHtml,
            "DuckDuckGo Lite" to ::searchDuckDuckGoLite,
            "Bing" to ::searchBing
        )
        for ((name, provider) in providers) {
            try {
                val hits = provider(cleanQuery, limit)
                if (hits.isNotEmpty()) {
                    return@withContext SearchResponse(hits.take(limit), name)
                }
                errors.add("$name: пустая выдача")
            } catch (e: InterruptedException) {
                Thread.currentThread().interrupt()
                throw WebException("Поиск прерван.")
            } catch (e: Exception) {
                errors.add("$name: ${e.message ?: e.javaClass.simpleName}")
            }
        }
        throw WebException(
            "Не удалось получить результаты поиска. Попробуйте переформулировать запрос. Детали: ${errors.joinToString("; ")}"
        )
    }

    suspend fun fetch(url: String, maxChars: Int = DEFAULT_FETCH_CHARS): FetchResult =
        withContext(Dispatchers.IO) {
            val limit = maxChars.coerceIn(MIN_FETCH_CHARS, MAX_FETCH_CHARS)
            var currentUrl = validatePublicUrl(url)
                ?: throw WebException("URL отклонён: разрешены только публичные http/https-адреса (без localhost и внутренних сетей).")
            var redirects = 0

            while (true) {
                val request = Request.Builder()
                    .url(currentUrl)
                    .header("User-Agent", DESKTOP_USER_AGENT)
                    .header("Accept", "text/html,application/xhtml+xml,text/plain;q=0.9,*/*;q=0.5")
                    .header("Accept-Language", ACCEPT_LANGUAGE)
                    .get()
                    .build()
                var response: Response? = null
                try {
                    response = fetchClient.newCall(request).execute()
                    val code = response.code
                    if (code in 300..399) {
                        val location = response.header("Location")
                            ?: throw WebException("Сервер вернул редирект HTTP $code без заголовка Location.")
                        if (++redirects > MAX_REDIRECTS) {
                            throw WebException("Слишком много редиректов (максимум $MAX_REDIRECTS).")
                        }
                        val resolved = response.request.url.resolve(location.trim())?.toString()
                            ?: throw WebException("Некорректный адрес редиректа.")
                        currentUrl = validatePublicUrl(resolved)
                            ?: throw WebException("Редирект ведёт на недопустимый адрес.")
                        continue
                    }
                    if (code !in 200..299) {
                        throw WebException("Сайт ответил HTTP $code.")
                    }
                    val body = response.body ?: throw WebException("Пустой ответ сервера.")
                    val contentType = response.header("Content-Type").orEmpty()
                    val mime = contentType.substringBefore(';').trim().lowercase()
                    val isHtml = mime.isEmpty() || mime == "text/html" || mime == "application/xhtml+xml"
                    val isPlain = mime == "text/plain"
                    if (!isHtml && !isPlain) {
                        throw WebException(
                            "Тип содержимого «$mime» не поддерживается: можно читать только HTML и текстовые страницы."
                        )
                    }
                    val (bytes, exceeded) = readLimited(body.byteStream(), MAX_RESPONSE_BYTES)
                    var truncated = exceeded
                    val result = if (isPlain) {
                        val raw = String(bytes, charsetFrom(contentType))
                        val text = normalizeWhitespace(raw)
                        if (text.length > limit) truncated = true
                        FetchResult(
                            url = currentUrl,
                            title = "",
                            text = if (text.length > limit) text.take(limit) + "…" else text,
                            truncated = truncated
                        )
                    } else {
                        val document = Jsoup.parse(ByteArrayInputStream(bytes), null, currentUrl)
                        document.select("script, style, noscript, svg, canvas, iframe, nav, footer, header, aside, form, button").remove()
                        val title = normalizeWhitespace(document.title())
                        val main = document.selectFirst("main, article, [role=main]") ?: document.body()
                        val text = normalizeWhitespace(main?.text().orEmpty())
                        if (text.length > limit) truncated = true
                        FetchResult(
                            url = currentUrl,
                            title = title,
                            text = if (text.length > limit) text.take(limit) + "…" else text,
                            truncated = truncated
                        )
                    }
                    if (result.text.isEmpty()) {
                        throw WebException("На странице не найдено текстового содержимого.")
                    }
                    return@withContext result
                } finally {
                    response?.close()
                }
            }
            @Suppress("UNREACHABLE_CODE")
            throw WebException("Не удалось загрузить страницу.")
        }

    private fun searchDuckDuckGoHtml(query: String, limit: Int): List<SearchHit> {
        val request = Request.Builder()
            .url("https://html.duckduckgo.com/html/")
            .header("User-Agent", DESKTOP_USER_AGENT)
            .header("Accept-Language", ACCEPT_LANGUAGE)
            .post(FormBody.Builder().add("q", query).add("kl", "wt-wt").build())
            .build()
        val html = executeForHtml(searchClient, request)
        return parseDuckDuckGoHtml(html, limit)
    }

    private fun searchDuckDuckGoLite(query: String, limit: Int): List<SearchHit> {
        val request = Request.Builder()
            .url("https://lite.duckduckgo.com/lite/")
            .header("User-Agent", DESKTOP_USER_AGENT)
            .header("Accept-Language", ACCEPT_LANGUAGE)
            .post(FormBody.Builder().add("q", query).add("kl", "wt-wt").build())
            .build()
        val html = executeForHtml(searchClient, request)
        return parseDuckDuckGoLiteHtml(html, limit)
    }

    private fun searchBing(query: String, limit: Int): List<SearchHit> {
        val base = "https://www.bing.com/search".toHttpUrlOrNull()
            ?: throw WebException("Не удалось сформировать URL Bing.")
        val url = base.newBuilder()
            .addQueryParameter("q", query)
            .addQueryParameter("count", limit.coerceAtLeast(5).toString())
            .addQueryParameter("setlang", "ru")
            .build()
        val request = Request.Builder()
            .url(url)
            .header("User-Agent", DESKTOP_USER_AGENT)
            .header("Accept-Language", ACCEPT_LANGUAGE)
            .get()
            .build()
        val html = executeForHtml(searchClient, request)
        return parseBingHtml(html, limit)
    }

    private fun executeForHtml(client: OkHttpClient, request: Request): String {
        client.newCall(request).execute().use { response ->
            if (!response.isSuccessful) throw WebException("HTTP ${response.code}")
            val body = response.body ?: throw WebException("Пустой ответ поисковика.")
            return body.string()
        }
    }

    private fun validatePublicUrl(raw: String): String? {
        val trimmed = raw.trim()
        if (trimmed.isEmpty() || trimmed.length > 2048) return null
        val uri = try {
            URI(trimmed)
        } catch (_: Exception) {
            return null
        }
        val scheme = uri.scheme?.lowercase() ?: return null
        if (scheme != "http" && scheme != "https") return null
        if (!uri.userInfo.isNullOrEmpty()) return null
        if (uri.port != -1 && uri.port != 80 && uri.port != 443) return null
        val host = uri.host?.lowercase()?.trimEnd('.') ?: return null
        if (host.isEmpty() || host.length > 253) return null
        if (isBlockedHost(host)) return null
        return trimmed
    }

    private fun readLimited(stream: ByteArrayInputStream, maxBytes: Int): Pair<ByteArray, Boolean> =
        readLimited(stream as java.io.InputStream, maxBytes)

    private fun readLimited(stream: java.io.InputStream, maxBytes: Int): Pair<ByteArray, Boolean> {
        val output = ByteArrayOutputStream()
        val buffer = ByteArray(8192)
        var total = 0
        var exceeded = false
        stream.use { input ->
            while (true) {
                val read = input.read(buffer)
                if (read < 0) break
                val keep = minOf(read, maxBytes - total)
                if (keep > 0) {
                    output.write(buffer, 0, keep)
                    total += keep
                }
                if (read > keep) {
                    exceeded = true
                    break
                }
            }
        }
        return output.toByteArray() to exceeded
    }

    private fun charsetFrom(contentType: String): Charset {
        val match = Regex("charset\\s*=\\s*\"?([A-Za-z0-9._-]+)", RegexOption.IGNORE_CASE)
            .find(contentType) ?: return Charsets.UTF_8
        return try {
            Charset.forName(match.groupValues[1])
        } catch (_: Exception) {
            Charsets.UTF_8
        }
    }

    companion object {
        private const val DESKTOP_USER_AGENT =
            "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0 Safari/537.36"
        private const val ACCEPT_LANGUAGE = "ru-RU,ru;q=0.9,en-US;q=0.8,en;q=0.7"
        private const val MAX_RESPONSE_BYTES = 600_000
        private const val MAX_REDIRECTS = 4
        const val DEFAULT_FETCH_CHARS = 4000
        const val MIN_FETCH_CHARS = 500
        const val MAX_FETCH_CHARS = 8000

        private fun newSearchClient(): OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(15, TimeUnit.SECONDS)
            .callTimeout(25, TimeUnit.SECONDS)
            .followRedirects(true)
            .followSslRedirects(true)
            .retryOnConnectionFailure(true)
            .build()

        private fun newFetchClient(): OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(15, TimeUnit.SECONDS)
            .callTimeout(25, TimeUnit.SECONDS)
            .followRedirects(false)
            .followSslRedirects(false)
            .retryOnConnectionFailure(true)
            .build()

        fun decodeDuckDuckGoUrl(href: String): String? {
            val raw = href.trim()
            if (raw.isEmpty()) return null
            val absolute = when {
                raw.startsWith("//") -> "https:$raw"
                raw.startsWith("/") -> "https://duckduckgo.com$raw"
                else -> raw
            }
            val parsed = absolute.toHttpUrlOrNull() ?: return null
            val host = parsed.host.lowercase()
            val isDuckDuckGo = host == "duckduckgo.com" || host.endsWith(".duckduckgo.com")
            if (isDuckDuckGo && (parsed.encodedPath.startsWith("/l/") || parsed.encodedPath == "/l")) {
                val target = parsed.queryParameter("uddg") ?: return null
                return target.takeIf { it.startsWith("http://") || it.startsWith("https://") }
            }
            if (isDuckDuckGo && (parsed.encodedPath.startsWith("/y.js") || parsed.encodedPath.startsWith("/l.js"))) {
                return null
            }
            return parsed.toString()
        }

        fun parseDuckDuckGoHtml(html: String, limit: Int = 5): List<SearchHit> {
            val document = Jsoup.parse(html, "https://duckduckgo.com")
            val hits = mutableListOf<SearchHit>()
            for (element in document.select("div.result")) {
                if (element.hasClass("result--ad")) continue
                val link = element.selectFirst("a.result__a") ?: continue
                val url = decodeDuckDuckGoUrl(link.attr("href")) ?: continue
                if (!url.startsWith("http://") && !url.startsWith("https://")) continue
                if (url.contains("duckduckgo.com/y.js") || url.contains("ad_domain=")) continue
                val title = normalizeWhitespace(link.text())
                if (title.isEmpty()) continue
                val snippet = normalizeWhitespace(
                    element.selectFirst(".result__snippet")?.text().orEmpty()
                )
                if (hits.none { it.url == url }) hits.add(SearchHit(title, url, snippet))
                if (hits.size >= limit) break
            }
            return hits
        }

        fun parseDuckDuckGoLiteHtml(html: String, limit: Int = 5): List<SearchHit> {
            val document = Jsoup.parse(html, "https://lite.duckduckgo.com")
            val hits = mutableListOf<SearchHit>()
            val links = document.select("a.result-link")
            for (link in links) {
                val url = decodeDuckDuckGoUrl(link.attr("href")) ?: continue
                if (!url.startsWith("http://") && !url.startsWith("https://")) continue
                val title = normalizeWhitespace(link.text())
                if (title.isEmpty()) continue
                val row = link.closest("tr")
                val snippetRow: Element? = row?.nextElementSibling()
                val snippet = normalizeWhitespace(
                    snippetRow?.selectFirst(".result-snippet")?.text()
                        ?: row?.selectFirst(".result-snippet")?.text().orEmpty()
                )
                if (hits.none { it.url == url }) hits.add(SearchHit(title, url, snippet))
                if (hits.size >= limit) break
            }
            return hits
        }

        fun parseBingHtml(html: String, limit: Int = 5): List<SearchHit> {
            val document = Jsoup.parse(html, "https://www.bing.com")
            val hits = mutableListOf<SearchHit>()
            for (element in document.select("li.b_algo")) {
                val link = element.selectFirst("h2 a") ?: continue
                val href = link.attr("href").trim()
                if (!href.startsWith("http://") && !href.startsWith("https://")) continue
                val title = normalizeWhitespace(link.text())
                if (title.isEmpty()) continue
                val snippet = normalizeWhitespace(
                    element.selectFirst(".b_caption p")?.text()
                        ?: element.selectFirst(".b_snippet")?.text()
                        ?: element.selectFirst(".b_algoSlug")?.text().orEmpty()
                )
                if (hits.none { it.url == href }) hits.add(SearchHit(title, href, snippet))
                if (hits.size >= limit) break
            }
            return hits
        }

        fun isBlockedHost(host: String): Boolean {
            val normalized = host.lowercase().trimEnd('.')
            if (normalized.isEmpty()) return true
            if (normalized == "localhost" || normalized.endsWith(".localhost") ||
                normalized.endsWith(".local") || normalized.endsWith(".internal") ||
                normalized.endsWith(".home.arpa")
            ) {
                return true
            }
            val addresses = try {
                InetAddress.getAllByName(normalized)
            } catch (_: Exception) {
                return true
            }
            if (addresses.isEmpty()) return true
            return addresses.any { isBlockedAddress(it) }
        }

        private fun isBlockedAddress(address: InetAddress): Boolean {
            if (address.isAnyLocalAddress || address.isLoopbackAddress ||
                address.isLinkLocalAddress || address.isSiteLocalAddress ||
                address.isMulticastAddress
            ) {
                return true
            }
            if (address is Inet4Address) {
                val bytes = address.address
                val first = bytes[0].toInt() and 0xff
                val second = bytes[1].toInt() and 0xff
                if (first == 0) return true
                if (first == 100 && second in 64..127) return true
                if (first == 192 && second == 0 && (bytes[2].toInt() and 0xff) == 0) return true
                if (first == 198 && (second == 18 || second == 19)) return true
                if (first >= 240) return true
            }
            if (address is Inet6Address) {
                val first = address.address[0].toInt() and 0xff
                if ((first and 0xfe) == 0xfc) return true
            }
            return false
        }

        fun normalizeWhitespace(text: String): String =
            text.replace('\u00A0', ' ').replace(Regex("\\s+"), " ").trim()
    }
}
