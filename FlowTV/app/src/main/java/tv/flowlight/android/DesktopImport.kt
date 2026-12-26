package tv.flowlight.android

import android.system.Os
import android.system.OsConstants
import android.system.StructPollfd

import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File

// Debug-only migration through an app-private FIFO. No exported component,
// credential-bearing Intent, temporary plaintext file or network listener.
internal fun importDesktopSources(cache: File, vault: Vault, prior: List<Source>): List<Source> {
    val pipe = File(cache, "desktop-sources.pipe")
    if (!pipe.exists()) return prior
    val receipt = File(cache, "desktop-sources.result")
    var phase = "open"
    return try {
        val fd = Os.open(pipe.path, OsConstants.O_RDONLY or OsConstants.O_NONBLOCK or OsConstants.O_NOFOLLOW, 0)
        val data = ByteArrayOutputStream()
        try {
            phase = "read"
            check(OsConstants.S_ISFIFO(Os.fstat(fd).st_mode))
            val poll = StructPollfd().apply {
                this.fd = fd
                events = OsConstants.POLLIN.toShort()
            }
            val buffer = ByteArray(8192)
            val deadline = android.os.SystemClock.elapsedRealtime() + 1800
            while (data.size() < 1024 * 1024) {
                val left = deadline - android.os.SystemClock.elapsedRealtime()
                check(left > 0 && Os.poll(arrayOf(poll), left.toInt()) > 0)
                val n = Os.read(fd, buffer, 0, buffer.size)
                if (n == 0) break
                data.write(buffer, 0, n)
            }
        } finally {
            Os.close(fd)
        }
        phase = "decode"
        val batch = JSONObject(data.toString("UTF-8"))
        val input = batch.getJSONArray("sources")
        phase = "parse"
        val imported = List(input.length()) { Source.fromConfig(input.getJSONObject(it)) }
        val merged = (prior + imported).distinctBy { it.key }
        phase = "save"
        if (merged.size > prior.size) vault.save(merged)
        phase = "readback"
        val stored = vault.load()
        check(stored.map { it.key } == merged.map { it.key })
        val exact = imported.count { item -> stored.any { it.key == item.key && it.raw == item.raw } }
        receipt.writeText(JSONObject().put("id", batch.getString("id"))
            .put("before",prior.size).put("added",stored.size-prior.size).put("total",stored.size)
            .put("matched",exact).put("xtream",stored.count { it.xtream })
            .put("m3u",stored.count { !it.xtream }).toString())
        stored
    } catch (error: Exception) {
        runCatching { receipt.writeText(JSONObject().put("phase", phase).put("type", error.javaClass.simpleName).put("line",error.stackTrace.firstOrNull { it.fileName == "DesktopImport.kt" }?.lineNumber).toString()) }
        prior
    } finally {
        pipe.delete()
    }
}

