package tv.flowlight.android

import android.util.Xml
import org.json.JSONArray
import org.xmlpull.v1.XmlPullParser
import java.io.InputStream
import java.time.LocalDateTime
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.zip.GZIPInputStream

internal data class Broadcast(val start: Long, val end: Long, val title: String)
internal data class Schedule(val shows: List<Broadcast>, val status: String = "暂无节目",val updated:Long=System.currentTimeMillis())

internal class GuideData {
    private data class Cached<T>(val value: T, val expires: Long)
    private val short = object : LinkedHashMap<String,Cached<Schedule>>(80,.75f,true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String,Cached<Schedule>>) = size > 80
    }
    private var xml: Cached<Map<String,List<Broadcast>>>? = null
    private var xmlOwner = ""
    private val format = DateTimeFormatter.ofPattern("yyyyMMddHHmmss")
    private fun time(raw: String?): Long {
        if (raw == null) return 0
        return runCatching {
            val zone = raw.drop(14).trim().ifEmpty { "Z" }
            LocalDateTime.parse(raw.take(14),format).toInstant(ZoneOffset.of(zone)).toEpochMilli()
        }.getOrDefault(0)
    }
    private fun norm(s:String) = s.lowercase().filter { it.isLetterOrDigit() }
    private fun parse(input:InputStream, now:Long):Map<String,List<Broadcast>> {
        val buf = input.buffered()
        buf.mark(2)
        val gzip = buf.read()==31 && buf.read()==139
        buf.reset()
        val parser = Xml.newPullParser()
        parser.setFeature(XmlPullParser.FEATURE_PROCESS_DOCDECL,false)
        parser.setInput(if (gzip) GZIPInputStream(buf) else buf,null)
        val data = mutableMapOf<String,MutableList<Broadcast>>()
        val aliases = mutableMapOf<String,String>()
        var id = ""
        var channel = ""
        var start = 0L
        var end = 0L
        var count = 0
        while (parser.next() != XmlPullParser.END_DOCUMENT) {
            if (Thread.currentThread().isInterrupted) throw InterruptedException()
            if (parser.eventType != XmlPullParser.START_TAG) continue
            when(parser.name) {
                "channel" -> channel = parser.getAttributeValue(null,"id").orEmpty()
                "display-name" -> aliases[norm(parser.nextText())] = channel
                "programme" -> {
                    id = parser.getAttributeValue(null,"channel").orEmpty()
                    start = time(parser.getAttributeValue(null,"start"))
                    end = time(parser.getAttributeValue(null,"stop"))
                }
                "title" -> if (id.isNotBlank() && start > 0 && end > now-1800000 && start < now+14400000 && end>start) {
                    val title = parser.nextText().trim()
                    if (title.isNotEmpty()) data.getOrPut(id){mutableListOf()}.add(Broadcast(start,end,title))
                    id = ""
                    if (++count >= 50000) break
                }
            }
        }
        data.values.forEach { it.sortBy { row -> row.start } }
        aliases.forEach { (alias,key) -> data[key]?.let { data.putIfAbsent(alias,it) } }
        return data
    }

    // Called only from the guide's serial executor. Never request a video URL.
    fun get(src:Source, item:Entry,force:Boolean=false):Schedule {
        val now = System.currentTimeMillis()
        val key = src.key + item.url
        short[key]?.takeIf { !force && it.expires > now }?.let { return it.value }
        val result = try {
            val shows = if (src.xtream) runCatching { src.shortGuide(item) }.getOrElse {
                if (src.guideUrls.isBlank() || src.guideUrls == "[]") throw it else emptyList()
            } else emptyList()
            if (shows.isNotEmpty()) Schedule(shows) else {
                val urls = runCatching {
                    val a = JSONArray(src.guideUrls)
                    List(a.length()) { a.optString(it) }
                }.getOrDefault(listOf(src.guideUrls)).filter { it.startsWith("https://") || src.http && it.startsWith("http://") }
                if (urls.isEmpty()) Schedule(emptyList(),if (src.xtream) "暂无节目" else "未配置节目源")
                else {
                    if (xmlOwner != src.key || (xml?.expires ?: 0) <= now) {
                        val map = mutableMapOf<String,List<Broadcast>>()
                        var success = false
                        for (url in urls) {
                            if (Thread.currentThread().isInterrupted) throw InterruptedException()
                            runCatching { src.read(url) { parse(it,now) } }.onSuccess { map.putAll(it); success = true }
                        }
                        check(success)
                        xml = Cached(map,now+1800000)
                        xmlOwner = src.key
                    }
                    val map = xml!!.value
                    Schedule(map[item.guideId] ?: map[norm(item.guideId)] ?: map[norm(item.title)].orEmpty())
                }
            }
        } catch (_:Exception) { short[key]?.value?.takeIf { it.shows.isNotEmpty() }?.copy(status="指南加载失败") ?: Schedule(emptyList(),"指南加载失败") }
        if (!Thread.currentThread().isInterrupted)
            short[key] = Cached(result,now + if (result.shows.isEmpty()) 60000L else 300000L)
        return result
    }
}
