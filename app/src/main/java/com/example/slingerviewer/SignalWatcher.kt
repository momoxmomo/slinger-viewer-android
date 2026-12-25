package com.example.slingerviewer

import android.graphics.Bitmap
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.view.PixelCopy
import android.view.SurfaceView

/**
 * 映像が真っ黒な状態が続くかを見張る(レコーダーの電源オフの目安)。
 * 数秒おきに画面を小さく写し取り、明るさを調べる。真っ黒が約24秒続いたら「映像なし」、明るさが戻ったら「映像あり」を通知する。
 * 映像をつないでいる間だけ動く(Android 8.0 以上)。
 */
class SignalWatcher(
    private val view: SurfaceView,
    private val onChange: (noSignal: Boolean) -> Unit
) {
    private val handler = Handler(Looper.getMainLooper())
    private var running = false
    private var darkCount = 0
    private var brightCount = 0

    var noSignal = false
        private set

    private val tick = object : Runnable {
        override fun run() {
            if (!running) return
            sample()
            handler.postDelayed(this, INTERVAL_MS)
        }
    }

    fun start() {
        if (running || Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        running = true
        darkCount = 0
        brightCount = 0
        handler.postDelayed(tick, FIRST_DELAY_MS)
    }

    fun stop() {
        running = false
        handler.removeCallbacks(tick)
    }

    private fun sample() {
        if (view.width <= 0 || view.height <= 0 || !view.holder.surface.isValid) return
        val bmp = Bitmap.createBitmap(W, H, Bitmap.Config.ARGB_8888)
        try {
            PixelCopy.request(view, bmp, { result ->
                if (running && result == PixelCopy.SUCCESS) evaluate(bmp)
            }, handler)
        } catch (_: Throwable) {
        }
    }

    private fun evaluate(bmp: Bitmap) {
        val px = IntArray(W * H)
        bmp.getPixels(px, 0, W, 0, 0, W, H)
        var sum = 0L
        var max = 0
        for (p in px) {
            val r = (p shr 16) and 0xff
            val g = (p shr 8) and 0xff
            val b = p and 0xff
            val y = (r * 299 + g * 587 + b * 114) / 1000
            sum += y
            if (y > max) max = y
        }
        val mean = sum / px.size
        val dark = mean < 12 && max < 48
        if (dark) { darkCount++; brightCount = 0 } else { brightCount++; darkCount = 0 }
        if (!noSignal && darkCount >= DARK_LIMIT) {
            noSignal = true
            onChange(true)
        } else if (noSignal && brightCount >= BRIGHT_LIMIT) {
            noSignal = false
            onChange(false)
        }
    }

    private companion object {
        const val W = 48
        const val H = 27
        const val INTERVAL_MS = 3000L
        const val FIRST_DELAY_MS = 5000L
        const val DARK_LIMIT = 8      // 3秒×8 = 約24秒
        const val BRIGHT_LIMIT = 2
    }
}
