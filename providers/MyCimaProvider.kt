package providers

import okhttp3.*
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import java.io.IOException
import java.util.concurrent.TimeUnit
import java.util.regex.Pattern

/**
 * MyCimaProvider.kt
 *
 * Adapted provider for domain: https://cima.wecima.show
 * Reuses typical MyCimaProvider patterns:
 *  - listing/category parsing
 *  - series & movie detail parsing
 *  - episode parsing
 *  - player extraction (iframe, inline JS, known-host resolvers)
 *
 * NOTE:
 *  - Replace package and integration points to match your CloudStream project.
 *  - This implementation is a generic scraper; if external "embed hosts" are used,
 *    consider adding host-specific resolvers (see TODO markers).
 */

data class MediaItem(val title: String, val url: String, val poster: String? = null)
data class MediaDetail(val title: String, val summary: String?, val poster: String?, val episodes: List<Episode> = emptyList())
data class Episode(val title: String, val url: String, val season: Int = 0, val episode: Int = 0)
data class VideoLink(val url: String, val quality: String = "auto", val isM3u8: Boolean = false)

class MyCimaProvider {
    companion object {
        const val BASE = "https://cima.wecima.show"
        const val USER_AGENT = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120 Safari/537.36"
        val M3U8_REGEX = Regex("""https?://[^"]+\.m3u8[^"]*""", RegexOption.IGNORE_CASE)
        val MP4_REGEX = Regex("""https?://[^"]+\.mp4[^"]*""", RegexOption.IGNORE_CASE)
    }

    private val client: OkHttpClient = OkHttpClient.Builder()
        .followRedirects(true)
        .callTimeout(30, TimeUnit.SECONDS)
        .build()

    @Throws(IOException::class)
    private fun get(url: String, referer: String? = null, headers: Map<String, String> = emptyMap()): String {
        val reqBuilder = Request.Builder().url(url)
            .header("User-Agent", USER_AGENT)
            .header("Accept", "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8")
        if (!referer.isNullOrBlank()) reqBuilder.header("Referer", referer)
        headers.forEach { (k, v) -> reqBuilder.header(k, v) }
        val resp = client.newCall(reqBuilder.build()).execute()
        if (!resp.isSuccessful) throw IOException("HTTP ${'${'}resp.code} for $url")
        return resp.body?.string() ?: ""
    }

    // --- Category listing (series/movies) ---
    fun listFromCategory(categoryUrl: String, page: Int = 1): List<MediaItem> {
        val url = if (page <= 1) categoryUrl else categoryUrl.trimEnd('/') + "/page/$page/"
        val html = get(url, referer = BASE)
        val doc = Jsoup.parse(html, url)
        val items = mutableListOf<MediaItem>()

        // Flexible selectors for common WP themes
        val selectors = listOf(
            "article.post", "div.post-item", "div.movie-item", "div.block-post", ".loop-item"
        )

        for (sel in selectors) {
            val found = doc.select(sel)
            if (found.isNotEmpty()) {
                for (el in found) {
                    val a = el.selectFirst("a[href]") ?: continue
                    val title = a.attr("title").ifBlank { a.text().ifBlank { el.selectFirst("h2, h3, .title")?.text() ?: "Unknown" } }
                    val href = a.absUrl("href")
                    val poster = el.selectFirst("img")?.absUrl("src")
                    items.add(MediaItem(title, href, poster))
                }
                if (items.isNotEmpty()) return items
            }
        }

        // fallback: generic links in grid
        val fallback = doc.select("a[href].movie, a[href].series, .item a[href]")
        for (a in fallback) {
            val title = a.attr("title").ifBlank { a.text() }
            val href = a.absUrl("href")
            val poster = a.selectFirst("img")?.absUrl("src")
            items.add(MediaItem(title, href, poster))
        }
        return items
    }

    // --- Parse movie or series page ---
    fun parseDetail(url: String): MediaDetail {
        val html = get(url, referer = BASE)
        val doc = Jsoup.parse(html, url)

        val title = doc.selectFirst("h1.entry-title, h1.post-title, .title h1")?.text()
            ?: doc.selectFirst("h1")?.text() ?: "Unknown"
        val summary = doc.selectFirst("div.entry-content, .summary, .post-content, .desc")?.text()
        val poster = doc.selectFirst("div.post-thumb img, .thumb img, .poster img, .entry-thumbnail img")?.absUrl("src")

        val episodes = mutableListOf<Episode>()
        // Look for episodes lists (series)
        val epSelectors = listOf("ul.episodes li a", "div.episodes a", ".episode-list a", "a[href*="/watch/"]")
        for (sel in epSelectors) {
            val nodes = doc.select(sel)
            if (nodes.isNotEmpty()) {
                for (a in nodes) {
                    val t = a.text().ifBlank { a.attr("title") }
                    val href = a.absUrl("href")
                    val epNum = extractEpisodeNumber(t)
                    episodes.add(Episode(t, href, 0, epNum))
                }
                break
            }
        }

        // dedupe episodes
        val uniqueEps = episodes.fold(mutableListOf<Episode>()) { acc, it ->
            if (acc.none { e -> e.url == it.url }) acc.add(it)
            acc
        }

        return MediaDetail(title, summary, poster, uniqueEps)
    }

    // --- Extract video links from episode or movie watch page ---
    fun extractVideoLinks(watchUrl: String): List<VideoLink> {
        val html = get(watchUrl, referer = BASE)
        val doc = Jsoup.parse(html, watchUrl)
        val results = mutableListOf<VideoLink>()

        // 1) Direct <video> sources
        val videoSources = doc.select("video source")
        for (s in videoSources) {
            val src = s.absUrl("src")
            if (src.isNotBlank()) {
                val isM3u8 = src.endsWith(".m3u8", true)
                results.add(VideoLink(src, "auto", isM3u8))
            }
        }

        // 2) Inline JS player config contains file/m3u8
        val inlineText = html
        M3U8_REGEX.findAll(inlineText).forEach {
            results.add(VideoLink(it.value, "auto", true))
        }
        MP4_REGEX.findAll(inlineText).forEach {
            results.add(VideoLink(it.value, "auto", false))
        }

        // 3) Iframes (many providers embed external hosts)
        val iframes = doc.select("iframe[src], iframe[data-src]")
        for (f in iframes) {
            val src = f.absUrl("src").ifBlank { f.attr("data-src") }
            if (src.isBlank()) continue
            try {
                val iframeHtml = get(src, referer = watchUrl)
                // search iframe for m3u8/mp4
                M3U8_REGEX.findAll(iframeHtml).forEach { results.add(VideoLink(it.value, "auto", true)) }
                MP4_REGEX.findAll(iframeHtml).forEach { results.add(VideoLink(it.value, "auto", false)) }

                // look for player config keys like file: "..." or sources: [{file: "..."}]
                val filePattern = Pattern.compile("""file["']?\s*:\s*["'](https?://[^"']+)["']""", Pattern.CASE_INSENSITIVE)
                val fileMatcher = filePattern.matcher(iframeHtml)
                if (fileMatcher.find()) {
                    results.add(VideoLink(fileMatcher.group(1), if (fileMatcher.group(1).endsWith(".m3u8")) "auto" else "auto", fileMatcher.group(1).endsWith(".m3u8")))
                }

                // If this iframe points to a known external host (streamsb, vidcdn, mp4upload, okru...)
                // you may need to implement host-specific resolvers here.
                // TODO: call hostResolver(domain, iframeHtml or src) for stronger extraction.
            } catch (e: Exception) {
                // ignore iframe errors for now
            }
        }

        // 4) If nothing found, attempt to call known APIs or json endpoints (site-specific)
        // TODO: if original MyCimaProvider uses an API call or token generation, port that logic here.

        // Deduplicate by url order-preserving
        val unique = results.fold(mutableListOf<VideoLink>()) { acc, it ->
            if (acc.none { v -> v.url == it.url }) acc.add(it)
            acc
        }
        return unique
    }

    // Helper: naive Arabic/English episode number extraction
    private fun extractEpisodeNumber(text: String?): Int {
        if (text.isNullOrBlank()) return 0
        // try common Arabic words 'حلقة' or digits
        val r = Regex("""(?:حلقة|حلقة\s*|Episode\s*|E\s*)?(\d{1,4})""", RegexOption.IGNORE_CASE)
        val m = r.find(text)
        if (m != null) return m.groupValues[1].toIntOrNull() ?: 0
        val any = Regex("""(\d{1,4})""").find(text)
        return any?.groupValues?.get(1)?.toIntOrNull() ?: 0
    }
}
