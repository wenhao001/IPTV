package tv.flowlight.android

import android.content.Context
import android.net.Uri
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import android.util.JsonReader
import android.util.JsonToken
import org.json.JSONArray
import org.json.JSONObject
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.security.KeyStore
import java.security.MessageDigest
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

internal fun digest(value: String): String = Base64.encodeToString(
    MessageDigest.getInstance("SHA-256").digest(value.toByteArray()), Base64.NO_WRAP or Base64.URL_SAFE
)

internal class Vault(context: Context) {
    private val prefs = context.getSharedPreferences("local_library", 0)
    internal val key by lazy {
        val alias = "flowtv.library.v1"
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        store.getKey(alias, null) as? SecretKey ?: KeyGenerator.getInstance("AES", "AndroidKeyStore").run {
            init(KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).build())
            generateKey()
        }
    }
    private fun getJson(id: String): JSONArray {
        val data = prefs.getString(id, null) ?: return JSONArray()
        val bytes = Base64.decode(data, Base64.NO_WRAP)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, bytes, 0, 12))
        return JSONArray(String(cipher.doFinal(bytes, 12, bytes.size - 12), Charsets.UTF_8))
    }
    fun load(): List<Source> {
        val json = getJson("sources")
        return List(json.length()) { i ->
            val obj = json.getJSONObject(i)
            Source.fromConfig(obj)
        }
    }
    fun save(sources: List<Source>) {
        val json = JSONArray()
        sources.forEach { json.put(it.config()) }
        putJson("sources", json)
    }
    fun saved(owner: String, favorites: Boolean): List<Entry> {
        val json = getJson(owner + if (favorites) ".stars" else ".history")
        return List(json.length()) {
            val obj = json.getJSONObject(it)
            Entry(obj.getString("title"), obj.getString("url"), live = obj.getBoolean("live"), poster=obj.optString("poster"),meta=obj.optString("meta"),watchedAt=obj.optLong("watchedAt",0))
        }
    }
    private fun storeItems(id: String, items: List<Entry>,record:Boolean=false) {
        val json = JSONArray()
        items.forEachIndexed { index,it -> json.put(JSONObject().put("watchedAt",if(record && index==0) System.currentTimeMillis() else it.watchedAt).put("url",it.url).put("title",it.title).put("live",it.live).put("poster",it.poster).put("meta",it.meta)) }
        putJson(id, json)
    }
    fun toggle(owner: String, item: Entry): Boolean {
        val old = saved(owner, true)
        val others = old.filterNot { it.url == item.url }
        val add = old.size == others.size
        storeItems(owner + ".stars", if (add) listOf(item) + others else others)
        return add
    }
    fun record(owner: String, item: Entry) {
        val rest = saved(owner, false).filterNot { it.url == item.url }
        storeItems(owner + ".history", listOf(item) + rest.take(99),true)
    }
    fun rememberLive(owner:String, item:Entry) {
        storeItems(owner+".lastLive",listOf(item))
    }
    fun lastLive(owner:String):Entry? {
        val row = getJson(owner+".lastLive").optJSONObject(0)
        if (row != null) return Entry(row.getString("title"),row.getString("url"),live=true)
        return saved(owner,false).firstOrNull { it.live }
    }
    fun position(owner: String, item: Entry) = prefs.getLong(owner + "." + digest(item.url), 0)
    fun completed(owner:String,item:Entry)=prefs.getBoolean(owner+".done."+digest(item.url),false)
    fun savePosition(owner: String, item: Entry, ms: Long,done:Boolean=false) {
        prefs.edit().putLong(owner + "." + digest(item.url),ms).putBoolean(owner+".done."+digest(item.url),done).apply()
    }
    fun forget(owner: String) {
        val edit = prefs.edit()
        prefs.all.keys.filter { it.startsWith(owner + ".") }.forEach { edit.remove(it) }
        edit.apply()
    }
    private fun putJson(id: String, json: JSONArray) {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key)
        val data = cipher.iv + cipher.doFinal(json.toString().toByteArray())
        check(prefs.edit().putString(id, Base64.encodeToString(data, Base64.NO_WRAP)).commit())
    }
}

internal class Entry(val title: String, val url: String = "", val group: String = "",
                     val live: Boolean = false, val series: String = "", val guideId: String = "",
                     val poster:String = "", val meta:String = "", val mediaId:String = "",
                     val season:Int = 0, val episode:Int = 0,val watchedAt:Long=0)

internal class Source private constructor(
    val raw: String, val http: Boolean, val xtream: Boolean, private val base: String,
    private val user: String, private val password: String
) {
    val key = digest(if (xtream) "$base\n$user" else raw)
    private var alias = ""
    internal var guideUrls = ""
        private set
    fun config() = JSONObject().put("url", raw).put("http", http).put("m3u", !xtream)
        .put("alias", alias).put("guides", guideUrls)
    val label get() = alias.ifBlank { fallbackLabel }
    private val fallbackLabel = (if (xtream) "Xtream" else "M3U") + "  ·  " + Uri.parse(raw).host +
        if (xtream) "  ·  **" + user.takeLast(if (user.length > 3) 2 else 0) else ""
    companion object {
        fun fromConfig(obj: JSONObject): Source {
            return parse(obj.getString("url"), obj.getBoolean("http"), obj.getBoolean("m3u")).apply {
                alias = obj.optString("alias").trim().take(120)
                guideUrls = obj.optString("guides")
            }
        }
        fun parse(raw: String, http: Boolean, m3u: Boolean): Source {
            val uri = Uri.parse(raw)
            require(raw.none { it.isWhitespace() } && uri.userInfo == null && !uri.host.isNullOrBlank())
            require(uri.scheme == "https" || (http && uri.scheme == "http"))
            val xtream = !m3u && uri.lastPathSegment?.lowercase() in listOf("get.php", "player_api.php")
            val user = uri.getQueryParameter("username").orEmpty()
            val pass = uri.getQueryParameter("password").orEmpty()
            require(m3u || (xtream && user.isNotBlank() && pass.isNotBlank()))
            val url = URL(raw)
            require(url.userInfo == null && url.host.equals(uri.host, true))
            val base = url.protocol + "://" + url.host.lowercase() +
                (if (url.port > 0 && url.port != url.defaultPort) ":" + url.port else "") +
                url.path.substringBeforeLast('/', "")
            return Source(raw, http, xtream, base, user, pass)
        }
    }

    internal fun <T> read(address: String, parse: (InputStream) -> T): T {
        var url = URL(address)
        repeat(5) {
            check(url.protocol == "https" || (http && url.protocol == "http"))
            val conn = url.openConnection() as HttpURLConnection
            try {
                conn.connectTimeout = 8000
                conn.readTimeout = 16000
                conn.instanceFollowRedirects = false
                conn.setRequestProperty("User-Agent", "FlowTV/0.2")
                when (conn.responseCode) {
                    in 200..299 -> return conn.inputStream.buffered().use(parse)
                    in 300..399 -> {
                        val next = URL(url, requireNotNull(conn.getHeaderField("Location")))
                        check(url.protocol != "https" || next.protocol == "https")
                        url = next
                    }
                    else -> error("HTTP " + conn.responseCode)
                }
            } finally { conn.disconnect() }
        }
        error("redirects")
    }

    private fun api(action: String, series: String = ""): String {
        val builder = Uri.parse("$base/player_api.php").buildUpon()
            .appendQueryParameter("username", user).appendQueryParameter("password", password)
            
        if (action.isNotEmpty()) builder.appendQueryParameter("action",action)
        if (series.isNotEmpty()) builder.appendQueryParameter("series_id", series)
        return builder.build().toString()
    }

    fun expiry(): Expiry {
        require(xtream)
        return read(api("")) { input ->
            val info = JSONObject(input.bufferedReader().readText()).getJSONObject("user_info")
            val status = info.optString("status")
            check(info.optInt("auth",1) != 0 || status.equals("Expired",true) || info.optLong("exp_date") > 0)
            Expiry.parse(info.optString("exp_date"),status)
        }
    }

    fun shortGuide(item: Entry): List<Broadcast> {
        val id = Uri.parse(item.url).lastPathSegment?.substringBefore('.') ?: return emptyList()
        require(id.isNotEmpty() && id.all { it.isDigit() })
        val address = Uri.parse(api("get_short_epg")).buildUpon()
            .appendQueryParameter("stream_id", id).appendQueryParameter("limit", "12").build()
        return read(address.toString()) { input ->
            val array = JSONObject(input.bufferedReader().readText()).optJSONArray("epg_listings") ?: JSONArray()
            (0 until array.length()).mapNotNull { i ->
                val obj = array.optJSONObject(i) ?: return@mapNotNull null
                val start = obj.optLong("start_timestamp")
                val end = obj.optLong("stop_timestamp",obj.optLong("end_timestamp"))
                val text = obj.optString("title")
                val decoded = runCatching {
                    val bytes = Base64.decode(text, Base64.DEFAULT)
                    val value = String(bytes, Charsets.UTF_8)
                    require(value.none { it == '\uFFFD' || it.isISOControl() })
                    value
                }.getOrDefault(text)
                if (start > 0 && end > start && decoded.isNotBlank()) Broadcast(start*1000, end*1000, decoded) else null
            }.sortedBy { it.start }
        }
    }

    private fun rows(address: String, add: (Map<String, String>) -> Unit) {
        read(address) { input ->
            val reader = JsonReader(input.reader())
            reader.beginArray()
            while (reader.hasNext()) {
                if (Thread.interrupted()) throw InterruptedException()
                if (reader.peek() != JsonToken.BEGIN_OBJECT) { reader.skipValue(); continue }
                reader.beginObject()
                val row = mutableMapOf<String, String>()
                while (reader.hasNext()) {
                    val name = reader.nextName()
                    if (name in fields && reader.peek() in listOf(JsonToken.STRING, JsonToken.NUMBER))
                        row[name] = reader.nextString()
                    else reader.skipValue()
                }
                reader.endObject()
                add(row)
            }
            reader.endArray()
        }
    }

    private val fields = setOf("cover","stream_icon","rating","year","releaseDate","release_date","genre","epg_channel_id","parent_id", "category_id", "category_name", "stream_id", "series_id", "name", "container_extension")
    private fun stream(type: String, id: String, ext: String): String {
        require(id.matches(Regex("[0-9]+")))
        val suffix = ext.takeIf { it.matches(Regex("[A-Za-z0-9]{1,8}")) } ?: "mp4"
        return "$base/$type/" + Uri.encode(user) + "/" + Uri.encode(password) + "/$id.$suffix"
    }

    fun catalog(section: Int): List<Entry> {
        if (!xtream) return playlist()
        val type = listOf("live", "vod", "series")[section]
        val categories = mutableMapOf<String, String>()
        val parents = mutableMapOf<String, String>()
        try {
            rows(api("get_" + type + "_categories")) {
                val key = it["category_id"].orEmpty()
                categories[key] = it["category_name"].orEmpty()
                parents[key] = it["parent_id"].orEmpty()
            }
        } catch (e: InterruptedException) { throw e } catch (_: Exception) { /* Some providers omit groups. */ }
        val paths = if (section == 0) GroupPath.encode(categories, parents) else categories
        val entries = ArrayList<Entry>()
        rows(api(if (section == 2) "get_series" else "get_" + type + "_streams")) { row ->
            val id = row[if (section == 2) "series_id" else "stream_id"] ?: return@rows
            if (!id.all { it.isDigit() } || id.isEmpty()) return@rows
            val title = row["name"].orEmpty().ifBlank { id }
            val group = paths[row["category_id"]].orEmpty().ifBlank { "其他" }
            entries.add(when (section) {
                0 -> Entry(title, stream("live", id, "ts"), group, true, guideId = row["epg_channel_id"].orEmpty(),poster=row["stream_icon"].orEmpty())
                1 -> Entry(title, stream("movie", id, row["container_extension"].orEmpty()), group)
                else -> Entry(title, group = group, series = id)
            })
        }
        return entries
    }

    fun vodGroups(series:Boolean):List<Entry> {
        val groups = linkedMapOf<String,Entry>()
        val parents = mutableMapOf<String,String>()
        try {
            rows(api(if (series) "get_series_categories" else "get_vod_categories")) { row ->
                val id = row["category_id"]?.takeIf { it.isNotBlank() } ?: return@rows
                parents[id] = row["parent_id"].orEmpty()
                groups[id] = Entry(row["category_name"].orEmpty().ifBlank { "分类 $id" }, group=id)
            }
        } catch (e:InterruptedException) { throw e } catch (_:Exception) { /* Some sources only provide titles. */ }
        val paths = GroupPath.encode(groups.mapValues { it.value.title },parents)
        return groups.map { (id,item) -> Entry(item.title,group=id,meta=paths.getValue(id)) } + Entry(if (series) "全部剧集" else "全部电影")
    }

    fun vodItems(series:Boolean, category:Entry):List<Entry> {
        val endpoint = Uri.parse(api(if (series) "get_series" else "get_vod_streams")).buildUpon()
        if (category.group.isNotEmpty()) endpoint.appendQueryParameter("category_id",category.group)
        val entries = arrayListOf<Entry>()
        rows(endpoint.toString()) { row ->
            val id = row[if (series) "series_id" else "stream_id"] ?: return@rows
            if (id.isEmpty() || !id.all { it in '0'..'9' }) return@rows
            val name = row["name"].orEmpty().ifBlank { id }
            val cover = (if (series) row["cover"] else row["stream_icon"]).orEmpty()
            val rating = row["rating"].orEmpty().takeIf { (it.toDoubleOrNull() ?: 0.0)>0 }
            val year = (row["year"] ?: row["releaseDate"] ?: row["release_date"]).orEmpty().take(4)
            val meta = listOfNotNull(year.takeIf { it.length==4 && it.all(Char::isDigit) },
                rating?.let { "★ $it" },row["genre"]?.takeIf { it.isNotBlank() }).joinToString("   ·   ")
            entries += Entry(name, if (series) "" else stream("movie",id,row["container_extension"].orEmpty()),
                series=if(series) id else "", poster=cover, meta=meta, mediaId=id)
        }
        return entries
    }

    fun summary(item:Entry):String {
        val address = if (item.series.isNotEmpty()) api("get_series_info",item.series)
            else Uri.parse(api("get_vod_info")).buildUpon().appendQueryParameter("vod_id",item.mediaId).build().toString()
        return read(address) { input ->
            val info = JSONObject(input.bufferedReader().readText()).optJSONObject("info")
            val plot=info?.optString("plot").orEmpty().ifBlank { info?.optString("description").orEmpty() }
            val credits=listOf("duration" to "时长","director" to "导演","cast" to "演员").mapNotNull { (key,label) ->
                info?.optString(key)?.trim()?.takeIf { it.isNotEmpty() && it!="null" && it!="N/A" }?.let { label+" "+it.take(65) }
            }
            listOf(plot,credits.joinToString("   ·   ")).filter { it.isNotBlank() }.joinToString("\n")
        }
    }

    fun episodes(show: Entry): Pair<String,List<Entry>> = read(api("get_series_info", show.series)) { input ->
        val data=JSONObject(input.bufferedReader().readText())
        val info=data.optJSONObject("info")
        val plot=info?.optString("plot").orEmpty().ifBlank { info?.optString("description").orEmpty() }
        val json=data.get("episodes")
        val result = arrayListOf<Entry>()
        fun collect(value:Any?, fallback:Int) {
            when (value) {
                is JSONArray -> for (i in 0 until value.length()) {
                    val part = value.opt(i)
                    collect(part, if (part is JSONArray) i+1 else fallback)
                }
                is JSONObject -> {
                    val id = value.optString("id",value.optString("stream_id"))
                    if (id.isEmpty()) {
                        value.keys().forEach { key -> collect(value.opt(key),key.toIntOrNull() ?: fallback) }
                        return
                    }
                    if (!id.all { it in '0'..'9' }) return
                    val season = value.optInt("season",value.optInt("season_number",fallback))
                    val num = value.optInt("episode_num",value.optInt("episode_number",0))
                    val name = value.optString("title").ifBlank { show.title }
                    val prefix = if (num>0) "第 ${num} 集  " else ""
                    result.add(Entry("第 ${season} 季 · $prefix$name",
                        stream("series",id,value.optString("container_extension")),poster=show.poster,meta=show.meta,season=season,episode=num))
                }
            }
        }
        collect(json,1)
        plot to result.sortedWith(compareBy<Entry> { it.season }.thenBy { it.episode })
    }

    private fun playlist(): List<Entry> = read(raw) { input ->
        val entries = ArrayList<Entry>()
        val groupPattern = Regex("group-title=\"([^\"]*)\"", RegexOption.IGNORE_CASE)
        val idPattern = Regex("""tvg-id\s*=\s*"([^"]+)"""", RegexOption.IGNORE_CASE)
        val logoPattern=Regex("tvg-logo\\s*=\\s*\"([^\"]+)\"",RegexOption.IGNORE_CASE)
        var logo=""
        var guideId = ""
        var title = ""
        var group = ""
        input.bufferedReader().forEachLine { line ->
            if (Thread.interrupted()) throw InterruptedException()
            val value = line.trim().removePrefix("\uFEFF")
            if (value.startsWith("#EXT-X-")) error("HLS manifest")
            if (value.startsWith("#EXTINF", true)) {
                logo=logoPattern.find(value)?.groupValues?.get(1).orEmpty()
                guideId = idPattern.find(value)?.groupValues?.get(1).orEmpty()
                title = value.substringAfterLast(',').trim()
                group = groupPattern.find(value)?.groupValues?.get(1).orEmpty()
            } else if (value.isNotEmpty() && !value.startsWith("#")) {
                val url = runCatching { URL(URL(raw), value) }.getOrNull()
                if (url != null && (url.protocol == "https" || url.protocol == "http")) {
                    // Android URL drops the empty query delimiter when serializing.
                    val address = if (url.query == "" && url.ref == null)
                        url.toString().removeSuffix("?") + "?" else url.toString()
                    entries.add(Entry(title.ifEmpty { "频道 " + (entries.size + 1) }, address, GroupPath.clean(group).ifEmpty { "其他" }, true, guideId = guideId,poster=logo))
                guideId = ""
                }
                logo=""
                title = ""
                group = ""
            }
        }
        entries
    }
}
