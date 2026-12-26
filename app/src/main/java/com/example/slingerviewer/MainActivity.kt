package com.example.slingerviewer

import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.res.Configuration
import android.net.Uri
import android.os.Bundle
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import com.google.android.material.bottomnavigation.BottomNavigationView
import com.google.android.material.navigation.NavigationBarView
import com.google.android.material.bottomsheet.BottomSheetDialog
import org.videolan.libvlc.MediaPlayer
import android.view.SurfaceView
import java.util.concurrent.Executors

/**
 * 1画面構成: 映像は常に再生したまま、横(または下)のパネルで
 * 「チャンネル一覧」と「リモコン」を切り替える。パネルは最小化できる。
 */
class MainActivity : AppCompatActivity() {

    private lateinit var prefs: ServerPrefs
    private lateinit var store: ChannelStore
    private lateinit var channels: MutableList<Channel>
    private val io = Executors.newSingleThreadExecutor()

    private lateinit var mainArea: LinearLayout
    private lateinit var videoFrame: FrameLayout
    private lateinit var videoLayout: SurfaceView
    private lateinit var textStatus: TextView
    private lateinit var buttonFullscreen: ImageButton
    private lateinit var buttonRetry: View
    private lateinit var videoControls: View
    private lateinit var sidePanel: LinearLayout
    private lateinit var nav: BottomNavigationView
    private lateinit var buttonCollapse: ImageButton
    private lateinit var panelContent: FrameLayout
    private lateinit var remoteScroll: android.widget.ScrollView
    private lateinit var channelPanel: ChannelPanel
    private lateinit var recorderPanel: RecorderPanel

    private var fullscreen = false
    private var collapsed = false

    private val backCallback = object : OnBackPressedCallback(false) {
        override fun handleOnBackPressed() {
            setFullscreen(false)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)
        window.addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)  // 視聴中は画面を消さない

        prefs = ServerPrefs(this)
        store = ChannelStore(this)
        channels = store.load()

        mainArea = findViewById(R.id.mainArea)
        videoFrame = findViewById(R.id.videoFrame)
        videoLayout = findViewById(R.id.videoLayout)
        textStatus = findViewById(R.id.textStatus)
        buttonFullscreen = findViewById(R.id.buttonFullscreen)
        sidePanel = findViewById(R.id.sidePanel)
        nav = findViewById(R.id.nav)
        buttonCollapse = findViewById(R.id.buttonCollapse)
        buttonRetry = findViewById(R.id.buttonRetry)
        videoControls = findViewById(R.id.videoControls)
        panelContent = findViewById(R.id.panelContent)
        remoteScroll = findViewById(R.id.remoteScroll)
        remoteScroll.addView(RemoteUi(this, ::pressKey).build())
        recorderPanel = RecorderPanel(this, prefs, { channels })
        channelPanel = ChannelPanel(this, store, channels, ::sendChannel)
        for (v in listOf(channelPanel.root, recorderPanel.root)) {
            panelContent.addView(v, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        }

        // 最小化の状態は次回起動でも覚えておく
        collapsed = getSharedPreferences("slinger_ui", MODE_PRIVATE).getBoolean("collapsed", false)

        // 起動したらチャンネル(先頭)。隠しているときは、タブを押すと開く
        nav.setOnItemSelectedListener { item ->
            nav.post { updatePanelContent(); if (collapsed) setCollapsed(false) }
            item.isEnabled
        }
        nav.setOnItemReselectedListener { if (collapsed) setCollapsed(false) }

        videoFrame.setOnClickListener { showControls(videoControls.visibility != View.VISIBLE) }
        findViewById<View>(R.id.buttonMenu).setOnClickListener { showVideoMenu() }
        buttonRetry.setOnClickListener { startPlayback() }
        buttonCollapse.setOnClickListener { setCollapsed(!collapsed) }
        buttonFullscreen.setOnClickListener { setFullscreen(!fullscreen) }
        onBackPressedDispatcher.addCallback(this, backCallback)

        // Android 13以上は、再生中の通知(裏での音声再生に必要)を出すのに許可が要る
        if (android.os.Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) !=
            android.content.pm.PackageManager.PERMISSION_GRANTED
        ) {
            requestPermissions(arrayOf(android.Manifest.permission.POST_NOTIFICATIONS), 100)
        }

        updatePanelContent()
        applyLayout()
    }

    // ---------------------------------------------------------------- レイアウト

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        applyLayout()
    }

    private val hideControls = Runnable { showControls(false) }

    /** 映像の上の操作ボタン。しばらくすると消える */
    private fun showControls(on: Boolean) {
        videoControls.removeCallbacks(hideControls)
        videoControls.visibility = if (on) View.VISIBLE else View.GONE
        if (on) videoControls.postDelayed(hideControls, CONTROLS_MS)
    }

    private fun setCollapsed(value: Boolean) {
        collapsed = value
        getSharedPreferences("slinger_ui", MODE_PRIVATE).edit().putBoolean("collapsed", value).apply()
        applyLayout()
    }

    private fun setFullscreen(on: Boolean) {
        fullscreen = on
        backCallback.isEnabled = on
        requestedOrientation = if (on) {
            ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
        } else {
            ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
        }
        val controller = WindowCompat.getInsetsController(window, window.decorView)
        if (on) {
            controller.hide(WindowInsetsCompat.Type.systemBars())
            controller.systemBarsBehavior =
                WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        } else {
            controller.show(WindowInsetsCompat.Type.systemBars())
        }
        applyLayout()
    }

    /**
     * アプリに使える広さ(分割画面や折りたたみでも変わる)と状態に応じて配置を決める。
     *  - 横長: 映像の右にパネル。映像の余りをパネルに回す。隠すと映像だけになる
     *  - 縦長・正方形に近い: 映像(ソースの比率)の下にパネル。隠すと下のタブだけが残る
     */
    private fun applyLayout() {
        // キーボードを出しても変わらない値を使う(入力中に配置が入れ替わらないように)
        val density = resources.displayMetrics.density
        val w = resources.configuration.screenWidthDp
        val h = resources.configuration.screenHeightDp
        val landscape = w >= 480 && w > h * 1.15f
        val aspect = PlayerHolder.effectiveAspect()

        // 高さの足りない画面では、下のタブを絵だけにして低くする
        val low = h < 400
        nav.labelVisibilityMode = if (low) NavigationBarView.LABEL_VISIBILITY_UNLABELED else NavigationBarView.LABEL_VISIBILITY_LABELED
        nav.minimumHeight = Ui.px(this, if (low) 44 else 64)

        // 縦向きで隠したときは下のタブだけ残し、押すとまた開く
        sidePanel.visibility = if (fullscreen || collapsed && landscape) View.GONE else View.VISIBLE
        panelContent.visibility = if (collapsed) View.GONE else View.VISIBLE
        buttonFullscreen.setImageResource(if (fullscreen) R.drawable.ic_fullscreen_exit else R.drawable.ic_fullscreen)
        buttonFullscreen.contentDescription = if (fullscreen) "全画面を終了" else "全画面"
        buttonCollapse.visibility = if (fullscreen) View.GONE else View.VISIBLE
        buttonCollapse.setImageResource(if (collapsed) R.drawable.ic_up else R.drawable.ic_down)
        buttonCollapse.rotation = if (landscape) -90f else 0f   // 横向きでは、パネルは右にある
        buttonCollapse.contentDescription = if (collapsed) "パネルを出す" else "パネルを隠す"

        mainArea.orientation = if (landscape) LinearLayout.HORIZONTAL else LinearLayout.VERTICAL

        val video = videoFrame.layoutParams as LinearLayout.LayoutParams
        val side = sidePanel.layoutParams as LinearLayout.LayoutParams
        if (landscape) {
            video.width = 0
            video.height = ViewGroup.LayoutParams.MATCH_PARENT
            video.weight = 1f
            side.width = (maxOf(w - h * aspect, (w * 0.38f).coerceIn(280f, 440f))
                .coerceAtMost(w * 0.5f) * density).toInt()
            side.height = ViewGroup.LayoutParams.MATCH_PARENT
            side.weight = 0f
        } else {
            val fill = fullscreen || collapsed
            video.width = ViewGroup.LayoutParams.MATCH_PARENT
            // 映像ソースの比率に合わせた高さにする(ただし画面の45%まで)
            video.height = if (fill) 0 else ((w / aspect).coerceAtMost(h * 0.45f) * density).toInt()
            video.weight = if (fill) 1f else 0f
            side.width = ViewGroup.LayoutParams.MATCH_PARENT
            side.height = if (collapsed) ViewGroup.LayoutParams.WRAP_CONTENT else 0
            side.weight = if (collapsed) 0f else 1f
        }
        videoFrame.layoutParams = video
        sidePanel.layoutParams = side
        videoLayout.post { PlayerHolder.refresh() }
    }

    private fun updatePanelContent() {
        val tab = nav.selectedItemId
        fun show(v: View, id: Int) { v.visibility = if (tab == id) View.VISIBLE else View.GONE }
        show(channelPanel.root, R.id.nav_channels)
        show(remoteScroll, R.id.nav_remote)
        show(recorderPanel.root, R.id.nav_rec)
        if (!inFront) return
        if (tab == R.id.nav_channels) channelPanel.refresh()
        if (routed && tab == R.id.nav_rec) recorderPanel.start()
    }

    // ---------------------------------------------------------------- レコーダーの操作
    private val recorder by lazy { Recorder(prefs) { runOnUiThread { toast("レコーダーを起こしています…(15秒ほど)") } } }

    /** レコーダーへの操作を裏で行う。電源が切れていたら、入れるか尋ねてからやり直す */
    private fun operate(job: () -> String?) {
        io.execute {
            val result = try {
                if (recorder.surelyOn()) job()
                else {
                    runOnUiThread { askPowerOn(job) }
                    null
                }
            } catch (e: Exception) { e.message ?: e.javaClass.simpleName }
            if (result != null) runOnUiThread { toast(result) }
        }
    }

    private fun askPowerOn(job: (() -> String?)?) {
        if (isFinishing || isDestroyed) return
        AlertDialog.Builder(this).setMessage("レコーダーの電源が切れています。入れますか?")
            .setNegativeButton("いいえ", null)
            .setPositiveButton("入れる") { _, _ ->
                toast("電源を入れています…")
                io.execute {
                    val result = try {
                        recorder.powerOn()
                        if (job != null) job() else "電源が入りました"
                    } catch (e: Exception) { e.message ?: e.javaClass.simpleName }
                    if (result != null) runOnUiThread { toast(result) }
                }
            }.show()
    }

    private fun pressKey(key: RemoteKey) {
        when (key.id) {
            "power" -> pressPower()
            else -> operate { recorder.press(key.name); null }
        }
    }

    /** 電源ボタン。録画中か、録画中か確かめられないときは、切る前に尋ねる */
    private fun pressPower() = operate {
        val recording = try { recorder.isRecording() } catch (_: Exception) { null }
        if (recording == false) { recorder.powerOff(); "電源を切りました" }
        else {
            runOnUiThread {
                if (!isFinishing && !isDestroyed) AlertDialog.Builder(this)
                    .setTitle("電源を切りますか?")
                    .setMessage(if (recording == true) "いま録画中です。" else "録画中かどうか確かめられませんでした。")
                    .setNegativeButton("やめる", null)
                    .setPositiveButton("切る") { _, _ -> operate { recorder.powerOff(); "電源を切りました" } }.show()
            }
            null
        }
    }

    // ---------------------------------------------------------------- 映像

    override fun onStart() {
        super.onStart()
        inFront = true
        channels.clear()   // 設定画面で選び直した局を反映する
        channels.addAll(store.load())
        updatePanelContent()
        if (prefs.isConfigured && PlayerHolder.isPlayingUrl(prefs.streamUrl)) {
            // 裏で音声だけ流れていた: 映像をつなぎ直す(再接続しない)
            bindPlayerEvents()
            videoLayout.visibility = View.VISIBLE
            PlayerHolder.attach(videoLayout)
            videoLayout.post { PlayerHolder.refresh() }
            textStatus.visibility = View.GONE
            startWatcher()
        } else {
            startPlayback()
        }
    }

    /** 画面が表に出ているか */
    private var inFront = false

    override fun onStop() {
        super.onStop()
        inFront = false
        stopWatcher()
        // 裏に回っても止めない。映像だけ切って音声を流し続ける(前面サービスが維持する)
        if (!isFinishing && PlayerHolder.isActive) {
            PlayerHolder.onEvent = null
            PlayerHolder.onReconnect = null
            PlayerHolder.detachVideo()
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        recorderPanel.close()
        PlayerHolder.onEvent = null
        PlayerHolder.onReconnect = null
        if (isFinishing) {
            // 戻るボタンなどで画面を閉じた: 再生もサービスも止める
            PlayerHolder.stop()
            PlaybackService.stop(this)
        }
        io.shutdown()
    }

    private fun bindPlayerEvents() {
        PlayerHolder.onReconnect = { attempt, gaveUp ->
            stopWatcher()
            textStatus.visibility = View.VISIBLE
            buttonRetry.visibility = if (gaveUp) View.VISIBLE else View.GONE
            textStatus.text = if (gaveUp)
                "映像が途切れ、つなぎ直せませんでした。\nネットとSlingerの起動を確認してください。"
            else "映像が途切れたため、つなぎ直しています…(${attempt}回目)"
        }
        PlayerHolder.onEvent = { event ->
            runOnUiThread {
                when (event.type) {
                    MediaPlayer.Event.Opening ->
                        if (textStatus.visibility == View.VISIBLE) textStatus.text = "接続中…(サーバーを開いています)"
                    MediaPlayer.Event.Buffering ->
                        if (textStatus.visibility == View.VISIBLE && event.buffering < 100f)
                            textStatus.text = "バッファ中… ${event.buffering.toInt()}%"
                    MediaPlayer.Event.Vout, MediaPlayer.Event.ESAdded -> {
                        applyLayout()
                    }
                    MediaPlayer.Event.Playing -> {
                        textStatus.visibility = View.GONE
                        buttonRetry.visibility = View.GONE
                        if (watcher == null) startWatcher()
                    }
                    MediaPlayer.Event.EncounteredError -> {
                        buttonRetry.visibility = View.VISIBLE
                        textStatus.visibility = View.VISIBLE
                        textStatus.text = "再生できませんでした。\nサーバー設定とSlingerの起動を確認してください。"
                    }
                }
            }
        }
    }

    private fun startPlayback() {
        restartToken++
        buttonRetry.visibility = View.GONE
        stopPlayback()
        showControls(true)
        if (!prefs.isConfigured) {
            videoLayout.visibility = View.INVISIBLE
            textStatus.visibility = View.VISIBLE
            textStatus.text = getString(R.string.not_configured)
            return
        }
        chooseRoute()
    }

    /** つなぎ先(自宅/外出先)が決まったので、再生を始める */
    private fun play() {
        videoLayout.visibility = View.VISIBLE
        textStatus.visibility = View.VISIBLE
        textStatus.text = "接続中…"
        bindPlayerEvents()
        PlayerHolder.start(this, prefs.streamUrl, videoLayout)
        PlaybackService.start(this)   // 裏に回っても音声だけ再生を続けるための前面サービス
    }

    /** 自宅か外出先かを調べ、再生を始める */
    private fun chooseRoute() {
        val token = restartToken
        videoLayout.visibility = View.INVISIBLE
        textStatus.visibility = View.VISIBLE
        textStatus.text = "接続中…"
        Thread {
            Route.prepare(applicationContext) {
                runOnUiThread {
                    if (token == restartToken) textStatus.text = "外出先の接続を試しています…"
                }
            }
            runOnUiThread {
                if (isFinishing || isDestroyed || token != restartToken || !inFront) return@runOnUiThread   // 裏に回っていたら、戻ったときに始める
                play()
                routed = true
                if (nav.selectedItemId == R.id.nav_rec) recorderPanel.start() else recorderPanel.loadReservations(false)
            }
        }.start()
    }

    private var restartToken = 0

    /** つなぎ先(自宅/外出先)が決まったか。レコーダーへはそのあとでつなぐ */
    private var routed = false

    /** 先にいまの接続を切り、少し待ってからつなぎ直す(Slingboxは同時に1本しかつなげないため) */
    private fun restartPlaybackAfterDelay(ms: Long = 5000L) {
        stopPlayback()
        val token = ++restartToken
        textStatus.visibility = View.VISIBLE
        textStatus.text = "切り替え中…(前の接続が切れるまで少し待ちます)"
        videoLayout.postDelayed({
            if (token == restartToken && !isFinishing && !isDestroyed) startPlayback()
        }, ms)
    }

    private var watcher: SignalWatcher? = null

    /** 映像が真っ黒な状態が続くか見張る(レコーダーの電源オフの目安) */
    private fun startWatcher() {
        watcher?.stop()
        watcher = SignalWatcher(videoLayout) { noSignal ->
            runOnUiThread {
                if (noSignal) {
                    textStatus.visibility = View.VISIBLE
                    textStatus.text = "映像が出ていません\n(レコーダーの電源がオフかもしれません)"
                    toast("映像が出ていません(レコーダーの電源がオフかも)")
                } else {
                    textStatus.visibility = View.GONE
                    toast("映像が戻りました(レコーダーの電源がオンになったかも)")
                }
            }
        }.also { it.start() }
    }

    private fun stopWatcher() {
        watcher?.stop()
        watcher = null
    }

    private fun stopPlayback() {
        stopWatcher()
        PlayerHolder.stop()
    }

    // ---------------------------------------------------------------- チャンネル

    private fun sendChannel(channel: Channel) {
        val at = Recorder.channelOf(channel)
        if (at == null) {
            toast("${channel.name} は選局できません。局名を長押しして、放送と番号を確かめてください")
            return
        }
        toast("選局中: ${channel.name}")
        operate {
            if (recorder.tune(at.first, at.second)) "選局しました: ${channel.name}"
            else "${channel.name} に切り替わりませんでした(再生中や、受信できない局かもしれません)"
        }
    }

    private fun toast(message: String) {
        Toast.makeText(this, message, Toast.LENGTH_SHORT).show()
    }

    // ---------------------------------------------------------------- 映像の設定
    private fun showVideoMenu() {
        val sheet = BottomSheetDialog(this)
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(0, Ui.px(context, 12), 0, Ui.px(context, 16)) }
        val background = android.util.TypedValue().also { theme.resolveAttribute(android.R.attr.selectableItemBackground, it, true) }.resourceId
        /** 左に項目名、右に部品。押したら action */
        fun row(label: String, end: View? = null, action: (() -> Unit)? = null) {
            val r = LinearLayout(this).apply {
                gravity = android.view.Gravity.CENTER_VERTICAL
                minimumHeight = Ui.px(context, 56)
                setPadding(Ui.px(context, 24), 0, Ui.px(context, 16), 0)
                if (action != null) { setBackgroundResource(background); setOnClickListener { action() } }
            }
            r.addView(TextView(this).apply { text = label; textSize = 16f; setTextColor(Ui.color(context, com.google.android.material.R.attr.colorOnSurface)) },
                LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            if (end != null) r.addView(end)
            box.addView(r)
        }
        fun value(s: String) = TextView(this).apply { text = s; textSize = 14f; setPadding(Ui.px(context, 8), 0, Ui.px(context, 8), 0) }

        row("映像をつなぎ直す") { sheet.dismiss(); startPlayback() }
        val saver = com.google.android.material.materialswitch.MaterialSwitch(this).apply { isChecked = prefs.dataSaver; isClickable = false }
        row("データ節約(低画質)", saver) {
            prefs.dataSaver = !prefs.dataSaver
            saver.isChecked = prefs.dataSaver
            restartPlaybackAfterDelay()
        }
        val aspect = value(PlayerHolder.aspectLabel())
        row("映像の比率", aspect) { aspect.text = PlayerHolder.cycleAspect(this); applyLayout() }
        val audio = value("")
        fun shift(ms: Int, reset: Boolean = false) { audio.text = "%+dms".format(PlayerHolder.adjustAudioDelay(this, ms, reset)) }
        shift(0)
        audio.setOnClickListener { shift(0, true) }   // 値を押すと0に戻る
        row("音声のずれ", LinearLayout(this).apply {
            gravity = android.view.Gravity.CENTER_VERTICAL
            addView(Ui.textButton(context, "早める") { shift(-100) })
            addView(audio)
            addView(Ui.textButton(context, "遅らせる") { shift(100) })
        })
        row("サーバー設定") { sheet.dismiss(); startActivity(Intent(this, SettingsActivity::class.java)) }
        sheet.setContentView(android.widget.ScrollView(this).apply { addView(box) })
        sheet.behavior.state = com.google.android.material.bottomsheet.BottomSheetBehavior.STATE_EXPANDED   // 横向きでも全部見せる
        sheet.show()
    }

    private companion object {
        /** 映像の上の操作ボタンを出しておく時間 */
        const val CONTROLS_MS = 4000L
    }
}
