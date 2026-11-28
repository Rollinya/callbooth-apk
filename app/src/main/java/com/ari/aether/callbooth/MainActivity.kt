package com.ari.aether.callbooth

import android.annotation.SuppressLint
import android.content.pm.PackageManager
import android.media.MediaRecorder
import android.os.Build
import android.os.Bundle
import android.util.Base64
import android.webkit.JsCallback
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import java.util.concurrent.Executors

/**
 * 澄的通话亭：WebView 壳 + 原生麦克风桥。
 * 页面加载 127.0.0.1:18120/call，录音走原生 MediaRecorder，
 * 通过 JS 回调把 WAV base64 交回前端，前端照旧 POST /turn-stream。
 */
class MainActivity : AppCompatActivity() {

    private lateinit var webView: WebView
    private val recorder = MediaRecorder(this)
    private var recording = false
    private val audioExecutor = Executors.newSingleThreadExecutor()

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)
        webView = findViewById(R.id.web)
        webView.settings.javaScriptEnabled = true
        webView.settings.mediaPlaybackRequiresUserGesture = false
        webView.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                return request.url.host != "127.0.0.1" && request.url.host != "localhost"
            }
        }
        // 前端调 window.startRecording() 开始，stopRecording() 结束并拿 base64
        webView.addJavascriptInterface(object : JsCallback() {
            override fun onInvoked(method: String, vararg args: String) {
                when (method) {
                    "startRec" -> audioExecutor.execute { startRec() }
                    "stopRec" -> audioExecutor.execute { stopRec() }
                }
            }
        }, "__booth")

        // 录音回调：WAV 分块推给 JS，避免整段 base64 一次塞爆
        webView.loadUrl("http://127.0.0.1:18120/call")
    }

    private fun startRec() {
        if (recording) return
        if (ContextCompat.checkSelfPermission(this, android.Manifest.permission.RECORD_AUDIO)
            != PackageManager.PERMISSION_GRANTED) {
            callJs("onRecChunk", "")
            callJs("onRecDone", "ERR_PERMISSION")
            return
        }
        recorder.apply {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                setAudioSource(MediaRecorder.AudioSource.MIC)
            } else {
                @Suppress("DEPRECATION") setAudioSource(MediaRecorder.AudioSource.MIC)
            }
            setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
            setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
            setAudioSamplingRate(16000)
            setAudioChannels(1)
            setOutputFile(android.os.Environment.getExternalStorageDirectory().absolutePath
                + "/callbooth_tmp.m4a")
        }
        try {
            recorder.prepare()
            recorder.start()
            recording = true
            callJs("onRecChunk", "")
        } catch (e: Exception) {
            recording = false
            callJs("onRecDone", "ERR_" + e.message?.replace(" ", "_"))
        }
    }

    private fun stopRec() {
        if (!recording) return
        recording = false
        try {
            recorder.stop()
        } catch (e: Exception) { /* ignore */ }
        recorder.reset()
        val file = android.os.Environment.getExternalStorageDirectory()
            .absolutePath + "/callbooth_tmp.m4a"
        try {
            val bytes = java.io.File(file).readBytes()
            val b64 = Base64.encodeToString(bytes, Base64.NO_WRAP)
            callJs("onRecChunk", b64)
            callJs("onRecDone", "")
        } catch (e: Exception) {
            callJs("onRecDone", "ERR_READ")
        } finally {
            try { java.io.File(file).delete() } catch (_: Exception) {}
        }
    }

    private fun callJs(fn: String, payload: String) {
        val escaped = payload.replace("\\", "\\\\").replace("'", "\\'")
        webView.evaluateJavascript(
            "if(window.$fn)window.$fn('$escaped')", null
        )
    }

    override fun onBackPressed() {
        if (webView.canGoBack()) webView.goBack() else super.onBackPressed()
    }
}
