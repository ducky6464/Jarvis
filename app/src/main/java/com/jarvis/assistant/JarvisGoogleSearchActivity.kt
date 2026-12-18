package com.jarvis.assistant

import android.os.Bundle
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.content.Intent
import android.net.Uri
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.unit.dp

class JarvisGoogleSearchActivity : ComponentActivity() {
    companion object {
        const val EXTRA_QUERY = "jarvis_google_query"
        const val EXTRA_IMAGE_SEARCH = "jarvis_google_image_search"
    }

    @OptIn(ExperimentalMaterial3Api::class)
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val query = intent.getStringExtra(EXTRA_QUERY).orEmpty().take(180)
        val imageSearch = intent.getBooleanExtra(EXTRA_IMAGE_SEARCH, false)
        if (query.isBlank()) {
            finish()
            return
        }

        setContent {
            val holder = remember { mutableStateOf<WebView?>(null) }
            var progress by remember { mutableIntStateOf(0) }
            var pageTitle by remember { mutableStateOf(if (imageSearch) "Google Images" else "Google Search") }
            var canGoBack by remember { mutableStateOf(false) }
            val destination = remember(query, imageSearch) {
                val base = if (imageSearch) "https://www.google.com/search?tbm=isch&q="
                    else "https://www.google.com/search?q="
                base + Uri.encode(query)
            }

            BackHandler(enabled = canGoBack) {
                holder.value?.goBack()
            }

            DisposableEffect(Unit) {
                onDispose {
                    holder.value?.let { view ->
                        runCatching {
                            view.stopLoading()
                            view.loadUrl("about:blank")
                            view.webChromeClient = null
                            view.webViewClient = WebViewClient()
                            view.removeAllViews()
                            view.destroy()
                        }
                    }
                    holder.value = null
                }
            }

            MaterialTheme(colorScheme = darkColorScheme(
                primary = Color(0xFF63DFFF),
                background = Color(0xFF070D15),
                surface = Color(0xFF101B28)
            )) {
                Scaffold(
                    topBar = {
                        TopAppBar(
                            title = {
                                Column {
                                    Text(pageTitle, color = Color(0xFF76E5FF))
                                    Text(
                                        "LIVE RESULTS • GOOGLE",
                                        color = Color(0xFF7E9CAF),
                                        style = MaterialTheme.typography.labelSmall
                                    )
                                }
                            },
                            navigationIcon = {
                                IconButton(onClick = {
                                    val view = holder.value
                                    if (view?.canGoBack() == true) view.goBack() else finish()
                                }) {
                                    Icon(Icons.Default.ArrowBack, contentDescription = "Back", tint = Color(0xFF76E5FF))
                                }
                            },
                            actions = {
                                IconButton(onClick = { finish() }) {
                                    Icon(Icons.Default.Close, contentDescription = "Close search", tint = Color(0xFF76E5FF))
                                }
                            },
                            colors = TopAppBarDefaults.topAppBarColors(containerColor = Color(0xFF080F18))
                        )
                    },
                    containerColor = Color(0xFF070D15)
                ) { padding ->
                    Column(Modifier.fillMaxSize().padding(padding)) {
                        if (progress in 1..99) {
                            LinearProgressIndicator(
                                progress = progress / 100f,
                                modifier = Modifier.fillMaxWidth(),
                                color = Color(0xFF49CFFF),
                                trackColor = Color(0xFF142B3A)
                            )
                        }
                        AndroidView(
                            modifier = Modifier.fillMaxSize(),
                            factory = { context ->
                                WebView(context).apply {
                                    settings.javaScriptEnabled = true
                                    settings.domStorageEnabled = true
                                    settings.cacheMode = WebSettings.LOAD_DEFAULT
                                    settings.mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
                                    settings.allowFileAccess = false
                                    settings.allowContentAccess = false
                                    settings.javaScriptCanOpenWindowsAutomatically = false
                                    settings.setSupportMultipleWindows(false)
                                    settings.builtInZoomControls = true
                                    settings.displayZoomControls = false
                                    settings.safeBrowsingEnabled = true
                                    webViewClient = object : WebViewClient() {
                                        override fun shouldOverrideUrlLoading(
                                            view: WebView?,
                                            request: WebResourceRequest?
                                        ): Boolean {
                                            val scheme = request?.url?.scheme?.lowercase()
                                            return scheme != "https" && scheme != "http"
                                        }
                                        override fun onPageFinished(view: WebView?, url: String?) {
                                            canGoBack = view?.canGoBack() == true
                                        }
                                    }
                                    webChromeClient = object : WebChromeClient() {
                                        override fun onProgressChanged(view: WebView?, newProgress: Int) {
                                            progress = newProgress
                                        }
                                        override fun onReceivedTitle(view: WebView?, title: String?) {
                                            if (!title.isNullOrBlank()) pageTitle = title.take(70)
                                        }
                                        override fun onReceivedIcon(view: WebView?, icon: android.graphics.Bitmap?) { }
                                    }
                                    holder.value = this
                                    loadUrl(destination)
                                }
                            },
                            update = { }
                        )
                    }
                }
            }
        }
    }
}
