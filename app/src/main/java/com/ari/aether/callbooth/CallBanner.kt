package com.ari.aether.callbooth

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.drawable.BitmapDrawable
import android.os.Build
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.animation.AlphaAnimation
import android.view.animation.DecelerateInterpolator
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.TextView
import android.widget.FrameLayout
import android.widget.LinearLayout
import androidx.core.content.ContextCompat

/**
 * 来电横幅：从屏幕顶部滑下，左侧头像 + 名字，右侧挂断(红) / 接听(绿)。
 * 不依赖通知栏权限，直接悬浮在应用层之上。
 */
object CallBanner {

    private const val CHANNEL = "call_banner"

    fun show(
        host: FrameLayout,
        avatarUri: String?,
        callerName: String,
        subtitle: String,
        onAccept: () -> Unit,
        onDecline: () -> Unit
    ) {
        val v = LayoutInflater.from(host.context)
            .inflate(R.layout.call_banner, host, false)
        wire(host, v, avatarUri, callerName, subtitle, onAccept, onDecline)

        val root = v as LinearLayout
        host.addView(root, FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT,
            FrameLayout.LayoutParams.WRAP_CONTENT
        ).apply { gravity = Gravity.TOP })

        // 滑入动画
        val slide = AlphaAnimation(0f, 1f).also { it.duration = 220 }
        slide.interpolator = DecelerateInterpolator()
        root.setTranslationY(-root.height.toFloat().coerceAtLeast(0f))
        root.alpha = 0f
        root.animate().translationY(0f).alpha(1f).setDuration(260).start()

        // 兜底：走系统通知（横幅被杀/不可见时还有记录）
        try { postSystemFallback(host, callerName, subtitle) } catch (_: Throwable) {}
    }

    private fun wire(
        host: FrameLayout, view: View,
        avatarUri: String?, callerName: String, subtitle: String,
        onAccept: () -> Unit, onDecline: () -> Unit
    ) {
        val av = view.findViewById<ImageView>(R.id.avatar)
        view.findViewById<TextView>(R.id.callerName).text = callerName
        view.findViewById<TextView>(R.id.callerSub).text = subtitle
        loadAvatar(av, avatarUri)
        view.findViewById<ImageButton>(R.id.btnAccept).setOnClickListener { view.clearFocus(); onAccept() }
        view.findViewById<ImageButton>(R.id.btnDecline).setOnClickListener { view.clearFocus(); onDecline() }
    }

    private fun loadAvatar(iv: ImageView, uri: String?) {
        if (uri.isNullOrBlank()) {
            // 没有图就画一个橙色圆底+首字
            iv.setImageBitmap(makeFallbackAvatar("澄"))
            return
        }
        try {
            val bmd = ContextCompat.getDrawable(iv.context, android.net.Uri.parse(uri))
                ?: BitmapDrawable(iv.resources, android.net.Uri.parse(uri).let { null } ?: iv.resources) 
            iv.setImageDrawable(null)
        } catch (_: Throwable) {
            iv.setImageBitmap(makeFallbackAvatar(uri))
        }
    }

    private fun makeFallbackAvatar(text: String): Bitmap {
        val size = 88
        val bmp = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        val p = Paint(Paint.ANTI_ALIAS_FLAG)
        p.color = Color.parseColor("#FF8A3D")
        c.drawCircle(size / 2f, size / 2f, size / 2f, p)
        p.color = Color.WHITE
        p.textSize = 46f
        p.textAlign = Paint.Align.CENTER
        c.drawText(text, size / 2f, size / 2f + p.textSize / 3, p)
        return bmp
    }

    private fun postSystemFallback(host: View, name: String, sub: String) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val ctx = host.context
        val nm = ctx.getSystemService(android.app.NotificationManager::class.java)
        val ch = NotificationChannel(CHANNEL, "电话", NotificationManager.IMPORTANCE_LOW)
        nm.createNotificationChannel(ch)
        val n = Notification.Builder(ctx, CHANNEL)
            .setSmallIcon(android.R.drawable.ic_menu_call)
            .setContentTitle(name).setContentText(sub)
            .setOngoing(true)
            .build()
        nm.notify(42, n)
    }

    fun dismissAll(host: View) {
        try {
            val nm = host.context.getSystemService(NotificationManager::class.java)
            nm.cancel(42)
        } catch (_: Throwable) {}
    }
}
