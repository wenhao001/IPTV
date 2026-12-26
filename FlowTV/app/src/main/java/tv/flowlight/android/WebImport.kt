package tv.flowlight.android

import android.net.LocalServerSocket
import android.net.Uri
import org.json.JSONObject
import java.util.concurrent.Executors


internal class WebImport(private val handle:(JSONObject,List<Source>)->JSONObject) {
    private val worker=Executors.newSingleThreadExecutor()
    @Volatile private var socket:LocalServerSocket?=null
    @Volatile private var closed=false
    fun start() {
        worker.execute {
            try {
                val server=LocalServerSocket("tv.flowlight.android.sources")
                socket=server
                while(!closed) {
                    server.accept().use { client ->
                        runCatching {
                            if(client.peerCredentials.uid !in listOf(0,2000)) return@runCatching
                            client.soTimeout=5000
                            val input=java.io.DataInputStream(client.inputStream)
                            val length=input.readInt()
                            require(length in 1..524288)
                            val bytes=ByteArray(length)
                            input.readFully(bytes)
                            val result=runCatching { process(JSONObject(String(bytes,Charsets.UTF_8))) }
                                .getOrElse { JSONObject().put("error","请求无效，请重新检查") }
                            client.outputStream.write(result.toString().toByteArray())
                        }
                    }
                }
            } catch (_:Exception) {
                if(!closed) android.util.Log.w("FlowTV","Source manager unavailable")
            } finally { runCatching { socket?.close() } }
        }
    }
    fun close() {
        closed=true
        runCatching { socket?.close() }
        worker.shutdown()
    }
    fun request(body:String):String = runCatching { process(JSONObject(body)).toString() }
        .getOrElse { JSONObject().put("error","操作失败，请检查输入或稍后重试").toString() }
    @Synchronized private fun process(data:JSONObject):JSONObject {
        val action=data.getString("action")
        if(action in listOf("list","rename","remove")) return handle(data,emptyList())
        require(action=="check" || action=="add")
        val links=data.getString("links").lines()
        require(links.count { it.isNotBlank() } in 1..200)
        val mode=data.optString("mode","auto")
        require(mode in listOf("auto","xtream","m3u"))
        val items=mutableListOf<Source>()
        val bad=mutableListOf<Int>()
        links.forEachIndexed { index,line ->
            val url=line.trim().replace("：／／","://")
            if(url.isEmpty()) return@forEachIndexed
            val source=runCatching {
                require(url.length<=8192 && url.none { it.isISOControl() })
                val xt=Uri.parse(url).lastPathSegment?.lowercase() in listOf("get.php","player_api.php")
                Source.parse(url,data.optBoolean("http"),mode=="m3u" || mode=="auto" && !xt)
            }.getOrNull()
            if(source==null) bad.add(index+1) else items.add(source)
        }
        return handle(data,items).put("invalid",org.json.JSONArray(bad))
    }
}

