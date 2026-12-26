package com.example.slingerviewer

import android.content.Context
import android.net.Uri
import android.os.SystemClock
import android.util.Log
import org.videolan.libvlc.LibVLC
import org.videolan.libvlc.Media
import org.videolan.libvlc.MediaPlayer
import android.view.SurfaceHolder
import android.view.SurfaceView

/**
 * 再生を画面(Activity)から切り離して持つ。
 * 画面が裏に回っても(ホームに戻る・画面消灯)再生を続け、そのときは映像を切って音声だけを流す。
 */
object PlayerHolder {

    private var libVLC: LibVLC? = null
    private var player: MediaPlayer? = null
    private var playingUrl: String? = null
    private var relay: StreamRelay? = null
    private var attached = false

    /** 音声のずれ補正(マイクロ秒。プラス=音声を遅らせる)。起動をまたいで覚える */
    var audioDelayUs: Long = 0L
        private set

    /** 再生状態の通知(UI用)。Activityが開いている間だけ設定される */
    var onEvent: ((MediaPlayer.Event) -> Unit)? = null

    /** 自動でつなぎ直すときの通知(UI用)。gaveUp=true なら、あきらめて止めた */
    var onReconnect: ((attempt: Int, gaveUp: Boolean) -> Unit)? = null

    /** 再生中、または自動でつなぎ直すのを待っている */
    val isActive: Boolean get() = player != null || retry != null

    private const val TAG = "SlingerTiming"
    private var startedAtMs = 0L

    /** 接続開始から再生開始までの時間(ms)。まだなら -1 */
    var firstPlayMs: Long = -1L
        private set

    /** 映像ソースの実際の表示比率(幅/高さ、SAR込み)。不明なら 0 */
    var sourceAspect: Float = 0f
        private set

    /** 映像の情報(診断用): 例 "720x480 SAR 32:27" */
    var videoInfo: String = ""
        private set

    /** 比率の指定: "auto"(映像の比率どおり) / "16:9" / "4:3"。起動をまたいで覚える */
    var aspectMode: String = "16:9"
        private set

    /** 画面の枠を決めるための比率 */
    fun effectiveAspect(): Float = when (aspectMode) {
        "16:9" -> 16f / 9f
        "4:3" -> 4f / 3f
        else -> if (sourceAspect > 0.5f) sourceAspect else 16f / 9f
    }

    /** 比率の指定を 自動→16:9→4:3 と切り替える。戻り値は表示用の名前 */
    fun cycleAspect(context: Context): String {
        aspectMode = when (aspectMode) {
            "auto" -> "16:9"
            "16:9" -> "4:3"
            else -> "auto"
        }
        context.applicationContext.getSharedPreferences("slinger_ui", Context.MODE_PRIVATE)
            .edit().putString("aspect_mode", aspectMode).apply()
        applyAspect()
        return aspectLabel()
    }

    fun aspectLabel(): String = when (aspectMode) {
        "16:9" -> "16:9"
        "4:3" -> "4:3"
        else -> "自動"
    }

    private fun applyAspect() {
        try {
            player?.setAspectRatio(if (aspectMode == "auto") null else aspectMode)
            player?.setScale(0f)   // 0 = 窓に合わせる(比率は保つ)
        } catch (_: Throwable) {
        }
    }

    private fun readVideoTrack(p: MediaPlayer) {
        try {
            val tr = p.currentVideoTrack ?: return
            if (tr.width > 0 && tr.height > 0) {
                val sar = if (tr.sarNum > 0 && tr.sarDen > 0) tr.sarNum.toFloat() / tr.sarDen else 1f
                sourceAspect = tr.width * sar / tr.height
                videoInfo = "${tr.width}x${tr.height} SAR ${tr.sarNum}:${tr.sarDen}"
            }
        } catch (_: Throwable) {
        }
    }

    fun isPlayingUrl(url: String): Boolean = player != null && playingUrl == url

    private var vlcCaching = -1

    private fun vlc(context: Context): LibVLC {
        val ms = ServerPrefs(context).cachingMs
        if (libVLC == null || vlcCaching != ms) {
            if (player == null) { libVLC?.release(); libVLC = null }   // 再生中でなければ設定変更を反映
            if (libVLC == null) {
                vlcCaching = ms
                libVLC = LibVLC(context.applicationContext, arrayListOf("--network-caching=$ms", "--audio-time-stretch"))
            }
        }
        return libVLC!!
    }

    private var appCtx: Context? = null
    @Volatile private var voutShown = false
    private val mainHandler = android.os.Handler(android.os.Looper.getMainLooper())

    private var surface: SurfaceView? = null
    private var surfaceCallback: SurfaceHolder.Callback? = null

    /** 映像の表示先(SurfaceView)をつなぐ。大きさは、VLC任せにせず、画面の枠のとおりに合わせる */
    private fun attachSurface(p: MediaPlayer, sv: SurfaceView) {
        val vout = p.vlcVout
        vout.setVideoView(sv)
        vout.attachViews()
        val cb = object : SurfaceHolder.Callback {
            override fun surfaceCreated(holder: SurfaceHolder) {}
            override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) {
                try {
                    vout.setWindowSize(width, height)
                    applyAspect()
                } catch (_: Throwable) {
                }
            }
            override fun surfaceDestroyed(holder: SurfaceHolder) {}
        }
        sv.holder.addCallback(cb)
        surface = sv
        surfaceCallback = cb
        if (sv.width > 0 && sv.height > 0) vout.setWindowSize(sv.width, sv.height)
        applyAspect()
        attached = true
    }

    private fun detachSurface(p: MediaPlayer) {
        try {
            surfaceCallback?.let { surface?.holder?.removeCallback(it) }
            p.vlcVout.detachViews()
        } catch (_: Throwable) {
        }
        surface = null
        surfaceCallback = null
        attached = false
    }

    // ---- 受信が止まったときの自動再接続 ----

    /** つなぎ直しの待ち。待っている間だけ入る */
    private var retry: Runnable? = null
    /** つなぎ直したあとの映像の表示先。裏に回ったら null(音声だけ) */
    private var retrySurface: SurfaceView? = null
    private var attempts = 0
    /** 一度でも再生できた接続か(最初からつながらないときは、つなぎ直さずエラーを出す) */
    private var everPlayed = false
    private var lastBytes = -1L
    private var lastDataAtMs = 0L
    private var healthySinceMs = 0L

    private const val CHECK_MS = 2000L
    private const val STALL_MS = 10_000L
    private const val FIRST_STALL_MS = 25_000L
    private const val HEALTHY_MS = 30_000L
    /** つなぎ直す前の待ち時間。前の接続がサーバー側で切れるのを待つ(Slingboxは同時に1本だけ) */
    private val RETRY_DELAYS_MS = longArrayOf(3000L, 5000L, 10_000L, 15_000L, 20_000L)

    private val stallCheck = object : Runnable {
        override fun run() {
            if (player == null) return
            val now = SystemClock.elapsedRealtime()
            val bytes = relay?.received ?: 0L
            if (bytes != lastBytes) {
                lastBytes = bytes
                lastDataAtMs = now
                if (healthySinceMs == 0L) healthySinceMs = now
                if (attempts > 0 && firstPlayMs >= 0 && now - healthySinceMs >= HEALTHY_MS) attempts = 0
            } else {
                if (now - lastDataAtMs >= CHECK_MS * 2) healthySinceMs = 0L
                // つなぎ始めは映像が来るまで時間がかかるので、長めに待つ
                if (now - lastDataAtMs >= if (everPlayed) STALL_MS else FIRST_STALL_MS) {
                    reconnect("受信が${(now - lastDataAtMs) / 1000}秒止まった")
                    return
                }
            }
            mainHandler.postDelayed(this, CHECK_MS)
        }
    }

    private fun reconnect(reason: String) {
        val ctx = appCtx ?: return
        val sv = surface
        val t = SystemClock.elapsedRealtime()
        release()
        Log.i(TAG, "Reconnect: $reason (${attempts + 1}回目、停止に${SystemClock.elapsedRealtime() - t}ms)")
        if (attempts >= RETRY_DELAYS_MS.size) {
            PlaybackService.stop(ctx)
            onReconnect?.invoke(attempts, true)
            return
        }
        val delay = RETRY_DELAYS_MS[attempts++]
        retrySurface = sv
        val r = object : Runnable {
            override fun run() {
                Thread {
                    Route.prepare(ctx)   // 家を出た・帰ったなど、回線が変わっていればつなぎ先も変える
                    val url = ServerPrefs(ctx).streamUrl
                    mainHandler.post {
                        if (retry !== this) return@post   // 待っている間に止められた
                        retry = null
                        val target = retrySurface
                        retrySurface = null
                        open(ctx, url, target)
                    }
                }.start()
            }
        }
        retry = r
        mainHandler.postDelayed(r, delay)
        onReconnect?.invoke(attempts, false)
    }

    /** 新しく再生を始める(すでに再生中なら作り直す) */
    fun start(context: Context, url: String, layout: SurfaceView?) {
        stop()
        open(context, url, layout)
    }

    private fun open(context: Context, url: String, layout: SurfaceView?) {
        appCtx = context.applicationContext
        voutShown = false
        val p = MediaPlayer(vlc(context))
        player = p
        playingUrl = url
        startedAtMs = System.currentTimeMillis()
        firstPlayMs = -1L
        sourceAspect = 0f
        videoInfo = ""
        lastBytes = -1L
        lastDataAtMs = SystemClock.elapsedRealtime()
        healthySinceMs = 0L
        mainHandler.removeCallbacks(stallCheck)
        mainHandler.postDelayed(stallCheck, CHECK_MS)
        aspectMode = context.applicationContext
            .getSharedPreferences("slinger_ui", Context.MODE_PRIVATE).getString("aspect_mode", "16:9") ?: "16:9"
        audioDelayUs = context.applicationContext
            .getSharedPreferences("slinger_ui", Context.MODE_PRIVATE).getLong("audio_delay_us", 0L)
        p.setEventListener { event ->
            val t = System.currentTimeMillis() - startedAtMs
            when (event.type) {
                MediaPlayer.Event.Opening -> Log.i(TAG, "Opening ${t}ms")
                MediaPlayer.Event.Buffering ->
                    if (event.buffering >= 100f || event.buffering == 0f) Log.i(TAG, "Buffering ${event.buffering}% ${t}ms")
                MediaPlayer.Event.Playing -> {
                    if (firstPlayMs < 0) {
                        firstPlayMs = t
                        Log.i(TAG, "Playing ${t}ms")
                    }
                    everPlayed = true
                    p.setAudioDelay(audioDelayUs)
                    if (!attached) p.videoTrack = -1   // 裏でつなぎ直した: 音声だけにする
                }
                MediaPlayer.Event.EndReached, MediaPlayer.Event.EncounteredError ->
                    if (everPlayed) {
                        val type = event.type   // 通知の中身は使い回されるので控えておく
                        // 通知の中では止められないので、抜けてからつなぎ直す
                        mainHandler.post { if (player === p) reconnect(if (type == MediaPlayer.Event.EndReached) "配信が終わった" else "再生エラー") }
                        return@setEventListener
                    }
                MediaPlayer.Event.ESAdded -> {
                    readVideoTrack(p)
                    Log.i(TAG, "ESAdded ${t}ms $videoInfo")
                }
                MediaPlayer.Event.Vout -> {
                    if (event.voutCount > 0) voutShown = true
                    readVideoTrack(p)
                    Log.i(TAG, "Vout ${t}ms $videoInfo")
                }
            }
            onEvent?.invoke(event)
        }
        if (layout != null) attachSurface(p, layout)
        val media = Media(vlc(context), Uri.parse(StreamRelay(url).also { relay = it }.localUrl))
        p.media = media
        media.release()
        p.play()
    }

    /** 画面が表に戻った: 映像の表示先をつなぎ直す */
    fun attach(layout: SurfaceView) {
        val p = player ?: return
        val wasDetached = !attached
        if (!attached) attachSurface(p, layout)
        voutShown = false
        fun reselect() {
            try {
                // 裏にいる間に切ってあった映像トラックを、最初のトラックで戻す
                val track = p.videoTracks?.firstOrNull { it.id >= 0 }
                if (track != null) p.videoTrack = track.id
            } catch (_: Throwable) {
            }
        }
        reselect()
        if (wasDetached) {
            // 映像が戻らないときの保険: 少し待ってもう一度トラックを選び、それでも出なければ再接続する
            mainHandler.postDelayed({ if (player === p && !voutShown) reselect() }, 800)
            mainHandler.postDelayed({
                val url = playingUrl
                val c = appCtx
                if (player === p && !voutShown && url != null && c != null) start(c, url, surface)
            }, 2500)
        }
    }

    /** 画面が裏に回った: 映像の表示先を外し、映像トラックも切って音声だけにする */
    fun detachVideo() {
        retrySurface = null
        val p = player ?: return
        try {
            p.videoTrack = -1
        } catch (_: Throwable) {
        }
        if (attached) detachSurface(p)
    }

    fun stop() {
        retry?.let { mainHandler.removeCallbacks(it) }
        retry = null
        retrySurface = null
        attempts = 0
        everPlayed = false
        release()
    }

    private fun release() {
        mainHandler.removeCallbacks(stallCheck)
        relay?.close()
        relay = null
        player?.let {
            it.setEventListener(null)
            it.stop()
            if (attached) detachSurface(it)
            it.release()
        }
        player = null
        playingUrl = null
        attached = false
    }

    /** 画面サイズが変わったあとに、映像の大きさ・縦横比を合わせ直す */
    fun refresh() {
        try {
            val sv = surface
            if (sv != null && sv.width > 0 && sv.height > 0) player?.vlcVout?.setWindowSize(sv.width, sv.height)
            applyAspect()
        } catch (_: Throwable) {
        }
    }

    /** 音声のずれを deltaMs だけ動かす。reset=true なら 0 に戻す。戻り値は現在の補正(ms) */
    fun adjustAudioDelay(context: Context, deltaMs: Int, reset: Boolean): Int {
        audioDelayUs = if (reset) 0L else audioDelayUs + deltaMs * 1000L
        context.applicationContext.getSharedPreferences("slinger_ui", Context.MODE_PRIVATE)
            .edit().putLong("audio_delay_us", audioDelayUs).apply()
        player?.setAudioDelay(audioDelayUs)
        return (audioDelayUs / 1000).toInt()
    }
}
