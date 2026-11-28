package com.ari.aether.callbooth

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.Base64
import android.view.View
import android.webkit.JavascriptInterface
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.URL

/**
 * 澄的通话亭：WebView 壳 + 原生录音桥 + 文件选择器 + 来电横幅。
 */
class MainActivity : AppCompatActivity() {

    private lateinit var webView: WebView
    private lateinit var rootBox: FrameLayout
    private var banner: View? = null
    private var audioRecord: AudioRecord? = null
    private var recording = false
    private var recThread: Thread? = null
    private val pcmBuf = ByteArrayOutputStream()
    private val SR = 16000

    private var fileCallback: ValueCallback<Array<Uri>>? = null
    private val FILE_REQ = 1001
    private val PERM_REQ = 1002

    private val ui = Handler(Looper.getMainLooper())
    private var polling = false
    private var lastRingId: String? = null

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)
        rootBox = findViewById(R.id.rootBox)
        webView = findViewById(R.id.web)

        webView.settings.apply {
            javaScriptEnabled = true
            mediaPlaybackRequiresUserGesture = false
            domStorageEnabled = true
            allowFileAccess = true
            allowContentAccess = true
            databaseEnabled = true
        }
        webView.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView, req: WebResourceRequest): Boolean {
                val h = req.url.host ?: return true
                return !(h == "127.0.0.1" || h == "localhost")
            }
        }

        webView.webChromeClient = object : WebChromeClient() {
            override fun onShowFileChooser(
                webView: WebView?,
                filePathCallback: ValueCallback<Array<Uri>>?,
                fileChooserParams: FileChooserParams?
            ): Boolean {
                fileCallback?.onReceiveValue(null)
                fileCallback = filePathCallback
                val intent = Intent(Intent.ACTION_GET_CONTENT).apply {
                    addCategory(Intent.CATEGORY_OPENABLE)
                    type = "*/*"
                    fileChooserParams?.acceptTypes?.firstOrNull()?.takeIf { it.isNotBlank() }
                        ?.let { type = it }
                }
                return try {
                    startActivityForResult(Intent.createChooser(intent, "选择文件"), FILE_REQ)
                    true
                } catch (e: Exception) {
                    fileCallback = null
                    false
                }
            }
        }

        webView.addJavascriptInterface(Bridge(), "boothNative")
        askPermissions()
        webView.loadUrl("http://127.0.0.1:18120/call")
        startRingPolling()
    }

    private fun askPermissions() {
        val need = mutableListOf<String>()
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO)
            != PackageManager.PERMISSION_GRANTED) need += Manifest.permission.RECORD_AUDIO
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS)
            != PackageManager.PERMISSION_GRANTED) need += Manifest.permission.POST_NOTIFICATIONS
        if (need.isNotEmpty()) {
            ActivityCompat.requestPermissions(this, need.toTypedArray(), PERM_REQ)
        }
    }

    /** 轮询 /incoming：我主动打给她时服务端会亮。 */
    private fun startRingPolling() {
        polling = true
        ui.postDelayed(object : Runnable {
            override fun run() {
                if (!polling) return
                Thread {
                    val js = httpGet("http://127.0.0.1:18120/incoming")
                    if (js != null) {
                        val ringing = js.optBoolean("ringing", false)
                        val id = js.optString("id", "")
                        if (ringing && id.isNotEmpty() && id != lastRingId) {
                            lastRingId = id
                            ui.post { showBanner(js.optString("greeting", "")) }
                        } else if (!ringing && lastRingId != null) {
                            // 服务端那边撤了（被打断/超时），横幅也收掉
                            lastRingId = null
                            ui.post { dismissBanner() }
                        }
                    }
                }.start()
                ui.postDelayed(this, 3000)
            }
        }, 800)
    }

    private fun showBanner(greeting: String) {
        if (banner != null) return
        banner = CallBanner.show(
            host = rootBox,
            avatarUrl = "/icon.png",
            callerName = "澄",
            subtitle = if (greeting.isNotBlank()) greeting else "语音来电",
            onAccept = {
                CallBanner.remove(rootBox, banner); banner = null
                // 用 auto=1：前端认这个参数，会自动接通，
                // 而且不清 incoming，后端才能判定这通是「我打给她的」
                webView.loadUrl("http://127.0.0.1:18120/call?auto=1")
            },
            onDecline = {
                CallBanner.remove(rootBox, banner); banner = null
                Thread { httpPost("http://127.0.0.1:18120/reject", "{}") }.start()
            }
        )
    }

    private fun dismissBanner() {
        if (banner != null) {
            CallBanner.remove(rootBox, banner)
            banner = null
        }
    }

    private fun httpGet(url: String): JSONObject? {
        return try {
            val conn = (URL(url).openConnection() as HttpURLConnection).apply {
                connectTimeout = 4000; readTimeout = 4000
            }
            val body = conn.inputStream.bufferedReader().readText()
            if (body.isBlank()) null else JSONObject(body)
        } catch (_: Throwable) { null }
    }

    private fun httpPost(url: String, json: String) {
        try {
            val conn = (URL(url).openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                connectTimeout = 4000; readTimeout = 4000
                doOutput = true
                setRequestProperty("Content-Type", "application/json")
            }
            conn.outputStream.use { it.write(json.toByteArray()) }
            conn.inputStream.use { it.readBytes() }
        } catch (_: Throwable) {}
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        if (requestCode == FILE_REQ) {
            if (fileCallback == null) return
            var results: Array<Uri>? = null
            if (resultCode == Activity.RESULT_OK) {
                val d = data?.data
                if (d != null) {
                    results = arrayOf(d)
                } else if (data?.clipData != null) {
                    val cd = data.clipData!!
                    results = Array(cd.itemCount) { cd.getItemAt(it).uri }
                }
            }
            fileCallback?.onReceiveValue(results)
            fileCallback = null
            return
        }
        super.onActivityResult(requestCode, resultCode, data)
    }

    inner class Bridge {
        @JavascriptInterface
        fun isReady(): Boolean = true

        @JavascriptInterface
        fun showIncoming(name: String, sub: String) {
            ui.post { showBanner(sub) }
        }

        @JavascriptInterface
        fun hideIncoming() {
            ui.post { dismissBanner() }
        }

        @JavascriptInterface
        fun startRec(): String {
            if (recording) return "ALREADY"
            if (ContextCompat.checkSelfPermission(this@MainActivity, Manifest.permission.RECORD_AUDIO)
                != PackageManager.PERMISSION_GRANTED) {
                return "NO_PERMISSION"
            }
            pcmBuf.reset()
            val minBuf = AudioRecord.getMinBufferSize(
                SR, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT
            ).coerceAtLeast(4096)
            val ar = AudioRecord(
                MediaRecorder.AudioSource.MIC, SR,
                AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, minBuf * 2
            )
            if (ar.state != AudioRecord.STATE_INITIALIZED) {
                ar.release()
                return "INIT_FAIL"
            }
            audioRecord = ar
            recording = true
            ar.startRecording()
            recThread = Thread {
                val buf = ByteArray(minBuf)
                while (recording) {
                    val n = ar.read(buf, 0, buf.size)
                    if (n > 0) synchronized(pcmBuf) { pcmBuf.write(buf, 0, n) }
                }
            }.also { it.start() }
            return "OK"
        }

        @JavascriptInterface
        fun stopRec(): String {
            if (!recording) return ""
            recording = false
            try { recThread?.join(800) } catch (_: Exception) {}
            try {
                audioRecord?.stop()
                audioRecord?.release()
            } catch (_: Exception) {}
            audioRecord = null

            val pcm = synchronized(pcmBuf) { pcmBuf.toByteArray() }
            val wav = pcmToWav(pcm, SR)
            return Base64.encodeToString(wav, Base64.NO_WRAP)
        }
    }

    private fun pcmToWav(pcm: ByteArray, sampleRate: Int): ByteArray {
        val ch = 1
        val bits = 16
        val dataLen = pcm.size
        val totalLen = dataLen + 36
        val out = ByteArray(dataLen + 44)
        fun putStr(off: Int, s: String) { s.toByteArray().copyInto(out, off) }
        fun putInt(off: Int, v: Int) {
            out[off] = (v and 0xff).toByte()
            out[off + 1] = ((v shr 8) and 0xff).toByte()
            out[off + 2] = ((v shr 16) and 0xff).toByte()
            out[off + 3] = ((v shr 24) and 0xff).toByte()
        }
        fun putShort(off: Int, v: Int) {
            out[off] = (v and 0xff).toByte()
            out[off + 1] = ((v shr 8) and 0xff).toByte()
        }
        putStr(0, "RIFF")
        putInt(4, totalLen)
        putStr(8, "WAVE")
        putStr(12, "fmt ")
        putInt(16, 16)
        putShort(20, 1)
        putShort(22, ch)
        putInt(24, sampleRate)
        putInt(28, sampleRate * ch * bits / 8)
        putShort(32, ch * bits / 8)
        putShort(34, bits)
        putStr(36, "data")
        putInt(40, dataLen)
        pcm.copyInto(out, 44)
        return out
    }

    override fun onRequestPermissionsResult(
        requestCode: Int, permissions: Array<String>, grantResults: IntArray
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == PERM_REQ) {
            webView.reload()
        }
    }

    override fun onDestroy() {
        polling = false
        recording = false
        try { audioRecord?.release() } catch (_: Exception) {}
        super.onDestroy()
    }

    override fun onBackPressed() {
        if (webView.canGoBack()) webView.goBack() else super.onBackPressed()
    }
}
