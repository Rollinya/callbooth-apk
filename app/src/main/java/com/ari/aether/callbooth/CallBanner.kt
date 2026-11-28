package com.ari.aether.callbooth

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.net.Uri
import android.os.Build
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import java.net.HttpURLConnection
import java.net.URL

/**
 * 来电横幅：从屏幕顶部滑下，左侧头像 + 名字，右侧挂断(红) / 接听(绿)。
 * 不依赖通知栏权限，直接悬浮在应用内容层之上。
 */
object CallBanner {

    private const val CHANNEL = "call_banner"

    /** 把横幅挂到 host 顶部。返回横幅 View，便于外部移除。 */
    fun show(
        host: FrameLayout,
        avatarUrl: String?,
        callerName: String,
        subtitle: String,
        onAccept: () -> Unit,
        onDecline: () -> Unit
    ): View {
        val v = LayoutInflater.from(host.context)
            .inflate(R.layout.call_banner, host, false) as LinearLayout

        v.findViewById<TextView>(R.id.callerName).text = callerName
        v.findViewById<TextView>(R.id.callerSub).text = subtitle
        val iv = v.findViewById<ImageView>(R.id.avatar)
        iv.setImageBitmap(fallbackAvatar(callerName.take(1)))
        if (!avatarUrl.isNullOrBlank()) {
            Thread {
                val bmp = fetchBitmap(avatarUrl)
                if (bmp != null) {
                    host.post { iv.setImageBitmap(bmp) }
                }
            }.start()
        }

        v.findViewById<ImageButton>(R.id.btnAccept).setOnClickListener { onAccept() }
        v.findViewById<ImageButton>(R.id.btnDecline).setOnClickListener { onDecline() }

        val lp = FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT,
            FrameLayout.LayoutParams.WRAP_CONTENT
        ).apply { gravity = Gravity.TOP }
        host.addView(v, lp)

        // 从上方滑下 + 淡入
        v.post {
            v.translationY = -v.height.toFloat()
            v.alpha = 0f
            v.animate().translationY(0f).alpha(1f).setDuration(260).start()
        }

        try { postSystemNote(host, callerName, subtitle) } catch (_: Throwable) {}
        return v
    }

    /** 从横幅 host 里移除，带一点淡出。 */
    fun remove(host: FrameLayout, banner: View?) {
        if (banner == null) return
        banner.animate().translationY(-banner.height.toFloat()).alpha(0f)
            .setDuration(180)
            .withEndAction { try { host.removeView(banner) } catch (_: Throwable) {} }
            .start()
        try {
            host.context.getSystemService(NotificationManager::class.java).cancel(42)
        } catch (_: Throwable) {}
    }

    private fun fetchBitmap(url: String): Bitmap? {
        return try {
            val u = if (url.startsWith("http")) url else "http://127.0.0.1:18120" + url
            val conn = (URL(u).openConnection() as HttpURLConnection).apply {
                connectTimeout = 4000
                readTimeout = 4000
            }
            conn.inputStream.use { BitmapFactory.decodeStream(it) }
        } catch (_: Throwable) {
            null
        }
    }

    /** 没有头像图时画一个橙底白字圆。 */
    private fun fallbackAvatar(ch: String): Bitmap {
        val size = 96
        val bmp = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        val p = Paint(Paint.ANTI_ALIAS_FLAG)
        p.color = Color.parseColor("#FF8A3D")
        c.drawCircle(size / 2f, size / 2f, size / 2f, p)
        p.color = Color.WHITE
        p.textSize = 48f
        p.textAlign = Paint.Align.CENTER
        c.drawText(ch, size / 2f, size / 2f + p.textSize / 3, p)
        return bmp
    }

    /** 系统通知兜底：横幅不可见时至少有个记录。 */
    private fun postSystemNote(host: View, name: String, sub: String) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val ctx = host.context
        val nm = ctx.getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL, "电话", NotificationManager.IMPORTANCE_LOW)
        )
        val n = Notification.Builder(ctx, CHANNEL)
            .setSmallIcon(android.R.drawable.ic_menu_call)
            .setContentTitle(name)
            .setContentText(sub)
            .setOngoing(true)
            .build()
        nm.notify(42, n)
    }
}
