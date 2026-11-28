package com.hypernpu.ai.web

import com.hypernpu.ai.core.logging.HyperLog
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.net.URLEncoder
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import java.util.concurrent.TimeUnit
import java.util.regex.Pattern

/**
 * Live Internet Engine for HyperNPU:
 * - Exact local date/time & Hebrew/English day-of-week
 * - Live Google News RSS headlines (Israel Hebrew or Global English)
 * - Live DuckDuckGo HTML Lite web search snippets
 */
class WebSearchEngine {

    private val client = OkHttpClient.Builder()
        .followRedirects(true)
        .followSslRedirects(true)
        .connectTimeout(12, TimeUnit.SECONDS)
        .readTimeout(15, TimeUnit.SECONDS)
        .build()

    fun getLiveDateTimeContext(): String {
        val now = Date()
        val cal = Calendar.getInstance()
        val hebDay = when (cal.get(Calendar.DAY_OF_WEEK)) {
            Calendar.SUNDAY -> "יום ראשון"
            Calendar.MONDAY -> "יום שני"
            Calendar.TUESDAY -> "יום שלישי"
            Calendar.WEDNESDAY -> "יום רביעי"
            Calendar.THURSDAY -> "יום חמישי"
            Calendar.FRIDAY -> "יום שישי"
            Calendar.SATURDAY -> "שבת"
            else -> ""
        }
        val engFmt = SimpleDateFormat("EEEE, MMMM d, yyyy HH:mm", Locale.ENGLISH).format(now)
        val isoDate = SimpleDateFormat("yyyy-MM-dd", Locale.US).format(now)
        return "$hebDay | $engFmt ($isoDate)"
    }

    suspend fun fetchTopNews(hebrew: Boolean, limit: Int = 7): List<String> = withContext(Dispatchers.IO) {
        val url = if (hebrew) {
            "https://news.google.com/rss?hl=he&gl=IL&ceid=IL:he"
        } else {
            "https://news.google.com/rss?hl=en-US&gl=US&ceid=US:en"
        }
        val t0 = System.currentTimeMillis()
        runCatching {
            val req = Request.Builder()
                .url(url)
                .header("User-Agent", "Mozilla/5.0 (Android 15; Mobile) HyperNPU/0.2")
                .build()
            val body = client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) error("HTTP ${resp.code}")
                resp.body?.string().orEmpty()
            }
            val titles = extractRssTitles(body, limit)
            HyperLog.i("Web", "Fetched ${titles.size} news headlines in ${System.currentTimeMillis() - t0}ms (he=$hebrew)")
            titles
        }.getOrElse { err ->
            HyperLog.w("Web", "News RSS fetch failed", err)
            emptyList()
        }
    }

    suspend fun searchWeb(query: String, limit: Int = 5): List<String> = withContext(Dispatchers.IO) {
        val t0 = System.currentTimeMillis()
        val encoded = URLEncoder.encode(query, "UTF-8")
        val url = "https://html.duckduckgo.com/html/?q=$encoded"
        runCatching {
            val req = Request.Builder()
                .url(url)
                .header("User-Agent", "Mozilla/5.0 (Linux; Android 15; Xiaomi 15T Pro) AppleWebKit/537.36 Chrome/130.0 Mobile Safari/537.36")
                .build()
            val html = client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) error("HTTP ${resp.code}")
                resp.body?.string().orEmpty()
            }
            val snippets = extractDuckDuckGoSnippets(html, limit)
            HyperLog.i("Web", "Web search '$query' -> ${snippets.size} snippets in ${System.currentTimeMillis() - t0}ms")
            snippets
        }.getOrElse { err ->
            HyperLog.w("Web", "DuckDuckGo search failed", err)
            emptyList()
        }
    }

    private fun extractRssTitles(xml: String, limit: Int): List<String> {
        val out = mutableListOf<String>()
        val itemPattern = Pattern.compile("<item>.*?<title>(.*?)</title>.*?</item>", Pattern.DOTALL)
        val matcher = itemPattern.matcher(xml)
        while (matcher.find() && out.size < limit) {
            val raw = matcher.group(1).orEmpty()
                .replace("<![CDATA[", "")
                .replace("]]>", "")
                .let { decodeHtml(it) }
                .trim()
            if (raw.isNotBlank()) out += raw
        }
        return out
    }

    private fun extractDuckDuckGoSnippets(html: String, limit: Int): List<String> {
        val out = mutableListOf<String>()
        val snippetPattern = Pattern.compile("class=\"result__snippet\"[^>]*>(.*?)</a>", Pattern.DOTALL)
        val matcher = snippetPattern.matcher(html)
        while (matcher.find() && out.size < limit) {
            val clean = matcher.group(1).orEmpty()
                .replace(Regex("<[^>]+>"), " ")
                .let { decodeHtml(it) }
                .replace(Regex("\\s+"), " ")
                .trim()
            if (clean.length > 20) out += clean
        }
        return out
    }

    private fun decodeHtml(s: String): String = s
        .replace("&amp;", "&")
        .replace("&quot;", "\"")
        .replace("&#39;", "'")
        .replace("&apos;", "'")
        .replace("&lt;", "<")
        .replace("&gt;", ">")
        .replace("&nbsp;", " ")
}
