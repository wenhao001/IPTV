package tv.flowlight.android

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.text.SpannableString
import android.text.TextUtils
import android.text.style.RelativeSizeSpan
import android.widget.TextView
import java.util.concurrent.Executors

internal class SourceDates(context: Context, private val changed: () -> Unit) {
    private val cache = context.getSharedPreferences("source_dates",0)
    private val main = Handler(Looper.getMainLooper())
    private val pool = Executors.newFixedThreadPool(2)
    private val pending = mutableMapOf<String,Source>()
    private val retry = mutableMapOf<String,Long>()

    private fun cached(k:String) = Expiry(cache.getLong(k,0),cache.getBoolean(k+".expired",false))

    fun expired(src:Source?) = src != null && src.xtream && cached(src.key).isExpired()

    fun checkIfDue(src:Source?) {
        if (src == null || !src.xtream) return
        val k = src.key
        val now = System.currentTimeMillis()
        val age = now-cache.getLong(k+".checked",0)
        if (age !in 0L until 21600000L && now >= (retry[k] ?: 0L)) refresh(src)
    }

    fun cachedLine(src:Source)=if(!src.xtream || !cache.contains(src.key)) "" else cached(src.key).label()
    fun priority(src:Source):Int {
        if(expired(src)) return 2
        val at=cache.getLong(src.key,0)
        return if(at>0 && at-System.currentTimeMillis()<=7L*86400000) 1 else 0
    }
    fun line(src:Source):String {
        checkIfDue(src)
        val k = src.key
        if (!cache.contains(k)) return if (k in pending) "查询到期日…" else "到期日查询失败"
        val label = cached(k).label()
        return if (k in retry) "$label · 缓存" else label
    }

    fun refresh(src:Source) {
        val k = src.key
        if (!src.xtream || pool.isShutdown || k in pending) return
        pending[k] = src
        pool.execute {
            val result = runCatching { src.expiry() }.getOrNull()
            main.post {
                if (!pool.isShutdown && pending[k] === src) {
                    pending.remove(k)
                    if (result == null) retry[k] = System.currentTimeMillis()+60000L
                    else {
                        retry.remove(k)
                        cache.edit().putLong(k,result.millis).putBoolean(k+".expired",result.expired)
                            .putLong(k+".checked",System.currentTimeMillis()).apply()
                    }
                    changed()
                }
            }
        }
    }
    fun remove(k:String) {
        pending.remove(k)
        retry.remove(k)
        cache.edit().remove(k).remove(k+".expired").remove(k+".checked").apply()
    }
    fun close() { pool.shutdownNow(); main.removeCallbacksAndMessages(null) }
}

internal fun TextView.sourceLine(title:String, detail:String?, available:Int) {
    isSingleLine = detail == null
    if (detail == null) {
        text = title
        return
    }
    maxLines = 2
    ellipsize = TextUtils.TruncateAt.END
    val name = TextUtils.ellipsize(title.replace('\n',' '),paint,available.coerceAtLeast(1).toFloat(),TextUtils.TruncateAt.END)
    val s = SpannableString("$name\n$detail")
    s.setSpan(RelativeSizeSpan(.77f),name.length+1,s.length,0)
    text = s
}
