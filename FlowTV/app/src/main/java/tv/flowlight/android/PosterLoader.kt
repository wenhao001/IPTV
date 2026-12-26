package tv.flowlight.android

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.LruCache
import android.widget.ImageView
import java.io.ByteArrayOutputStream
import java.util.concurrent.Executors
import java.util.concurrent.Future

internal class PosterLoader {
    private val pool = Executors.newFixedThreadPool(3)
    private val tasks = mutableMapOf<ImageView,Future<*>>()
    private val cache = object:LruCache<String,Bitmap>(10*1024*1024) {
        override fun sizeOf(key:String, value:Bitmap) = value.byteCount
    }
    fun bind(view:ImageView, src:Source, url:String) {
        if (view.tag==url && (view.drawable!=null || tasks[view]?.isDone==false)) return
        tasks.remove(view)?.cancel(true)
        view.tag = url
        view.setImageDrawable(null)
        if (!url.startsWith("https://") && !(src.http && url.startsWith("http://"))) {
            android.util.Log.d("FlowPoster",if (url.isBlank()) "Missing" else "Unsupported")
            return
        }
        cache.get(url)?.let { view.setImageBitmap(it); return }
        tasks[view] = pool.submit {
            val image = runCatching {
                src.read(url) { input ->
                    val out = ByteArrayOutputStream()
                    val buf = ByteArray(16384)
                    while (true) {
                        if (Thread.currentThread().isInterrupted) throw InterruptedException()
                        val n = input.read(buf)
                        if (n<0) break
                        check(out.size()+n <= 3145728)
                        out.write(buf,0,n)
                    }
                    val bytes = out.toByteArray()
                    val options = BitmapFactory.Options().apply { inSampleSize = 1; inJustDecodeBounds = true }
                    BitmapFactory.decodeByteArray(bytes,0,bytes.size,options)
                    require(options.outWidth in 1..16000 && options.outHeight in 1..16000)
                    options.inJustDecodeBounds = false
                    while (options.outWidth/options.inSampleSize>480 || options.outHeight/options.inSampleSize>720)
                        options.inSampleSize *= 2
                    BitmapFactory.decodeByteArray(bytes,0,bytes.size,options)
                }
            }.onFailure {
                if (it !is InterruptedException) android.util.Log.d("FlowPoster",it.javaClass.simpleName)
            }.getOrNull()
            if (image != null && !Thread.currentThread().isInterrupted) {
                cache.put(url,image)
                view.post { if (view.tag==url) view.setImageBitmap(image) }
            }
        }
    }
    fun cancel() { tasks.values.forEach { it.cancel(true) }; tasks.clear() }
    fun close() { cancel(); pool.shutdownNow(); cache.evictAll() }
}
