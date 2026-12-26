package tv.flowlight.android

import android.annotation.SuppressLint
import android.app.Activity
import android.os.Bundle
import android.view.KeyEvent
import android.webkit.*
import androidx.webkit.WebViewAssetLoader
import androidx.webkit.WebViewClientCompat

class LegacyActivity : Activity() {
    private lateinit var page: WebView
    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        val loader = WebViewAssetLoader.Builder()
            .addPathHandler("/assets/", WebViewAssetLoader.AssetsPathHandler(this)).build()
        val home = "https://appassets.androidplatform.net/assets/tv/index.html"
        page = WebView(this)
        page.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            allowFileAccess = false
            allowContentAccess = false
            mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
        }
        page.webViewClient = object : WebViewClientCompat() {
            override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest) =
                loader.shouldInterceptRequest(request.url)
            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest) =
                request.isForMainFrame && request.url.toString() != home
        }
        setContentView(page)
        page.loadUrl(home)
        page.requestFocus()
        android.widget.Toast.makeText(this, "长按返回键回到流光 TV", android.widget.Toast.LENGTH_LONG).show()
    }
    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (event.keyCode != KeyEvent.KEYCODE_BACK) return super.dispatchKeyEvent(event)
        if (event.isLongPress) finish()
        else if (event.action == KeyEvent.ACTION_UP) page.evaluateJavascript(
            "document.dispatchEvent(new KeyboardEvent('keydown',{key:'Escape',bubbles:true}))", null)
        return true
    }
    override fun onPause() { page.onPause(); super.onPause() }
    override fun onResume() { super.onResume(); page.onResume() }
    override fun onDestroy() { page.destroy(); super.onDestroy() }
}
