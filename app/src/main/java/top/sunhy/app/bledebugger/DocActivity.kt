package top.sunhy.app.bledebugger

import android.annotation.SuppressLint
import android.os.Bundle
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.appcompat.app.AppCompatActivity
import top.sunhy.app.bledebugger.databinding.ActivityDocBinding

/**
 * 极客说明指南 Activity
 * 使用 WebView 高效加载本地 assets 目录下的炫酷说明书 HTML
 */
class DocActivity : AppCompatActivity() {

    private lateinit var binding: ActivityDocBinding

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityDocBinding.inflate(layoutInflater)
        setContentView(binding.root)

        // 顶栏返回按键监听
        binding.btnBack.setOnClickListener {
            onBackPressed()
        }

        // 配置高可用本地 WebView 容器环境
        binding.webView.apply {
            webViewClient = WebViewClient()
            settings.apply {
                javaScriptEnabled = true
                domStorageEnabled = true
                useWideViewPort = true
                loadWithOverviewMode = true
                defaultTextEncodingName = "UTF-8"
                // 允许 assets 本地资源安全跨域与加载
                allowFileAccess = true
                allowContentAccess = true
            }
            loadUrl("file:///android_asset/app_docs.html")
        }
    }

    override fun onBackPressed() {
        if (binding.webView.canGoBack()) {
            binding.webView.goBack()
        } else {
            super.onBackPressed()
        }
    }
}
