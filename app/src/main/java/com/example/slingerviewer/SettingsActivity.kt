package com.example.slingerviewer

import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.View
import android.widget.Button
import android.widget.EditText
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import java.util.concurrent.Executors

/** 設定画面。よく使う項目を上に置き、残りは「詳細設定」にたたんである。 */
class SettingsActivity : AppCompatActivity() {

    private val io = Executors.newSingleThreadExecutor()
    private val ui = Handler(Looper.getMainLooper())

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_settings)

        val prefs = ServerPrefs(this)

        val editHost = findViewById<EditText>(R.id.editHost)
        val editAwayHost = findViewById<EditText>(R.id.editAwayHost)
        val editPort = findViewById<EditText>(R.id.editPort)
        val editStreamPath = findViewById<EditText>(R.id.editStreamPath)
        val editLowStreamPath = findViewById<EditText>(R.id.editLowStreamPath)
        val editCaching = findViewById<EditText>(R.id.editCaching)

        editHost.setText(prefs.homeHost)
        editAwayHost.setText(prefs.awayHost)
        editPort.setText(prefs.port)
        editStreamPath.setText(prefs.streamPath)
        editLowStreamPath.setText(prefs.lowStreamPath)
        val editRecorderHost = findViewById<EditText>(R.id.editRecorderHost)
        editRecorderHost.setText(prefs.recorderHost)
        editCaching.setText(prefs.cachingMs.toString())

        val store = ChannelStore(this)
        val textChannelCount = findViewById<TextView>(R.id.textChannelCount)
        fun showCount() { textChannelCount.text = "いま一覧にある局: ${store.load().size}局" }
        showCount()
        findViewById<Button>(R.id.buttonPickChannels).setOnClickListener { pickChannels(store) { showCount() } }

        val pageAdvanced = findViewById<View>(R.id.pageAdvanced)
        val buttonAdvanced = findViewById<TextView>(R.id.buttonAdvanced)
        fun showAdvanced(open: Boolean) {
            pageAdvanced.visibility = if (open) View.VISIBLE else View.GONE
            buttonAdvanced.text = if (open) "▼ 詳細設定" else Ui.plain("▶ 詳細設定")
        }
        showAdvanced(false)
        buttonAdvanced.setOnClickListener { showAdvanced(pageAdvanced.visibility != View.VISIBLE) }

        fun test(result: TextView, job: () -> String) {
            result.text = "確認中…"
            io.execute {
                val message = try { job() } catch (e: Exception) { "接続できません: ${e.message ?: e.javaClass.simpleName}" }
                ui.post { result.text = message }
            }
        }
        val recorderResult = findViewById<TextView>(R.id.textRecorderResult)
        findViewById<Button>(R.id.buttonTestRecorder).setOnClickListener {
            prefs.recorderHost = editRecorderHost.text.toString().trim()
            test(recorderResult) { "OK:${Recorder(prefs).check()} に接続できました" }
        }
        findViewById<Button>(R.id.buttonFindRecorder).setOnClickListener {
            test(recorderResult) {
                val found = Recorder.find()
                if (found != null) ui.post { editRecorderHost.setText(found) }
                if (found == null) "見つかりませんでした。家のWi-Fiにつながっているか確かめてください" else "見つかりました: $found(保存を押すと使います)"
            }
        }
        findViewById<Button>(R.id.buttonTestSlinger).setOnClickListener {
            val home = editHost.text.toString().trim()
            val away = editAwayHost.text.toString().trim()
            val port = editPort.text.toString().trim().ifBlank { "8080" }
            val path = ServerPrefs.remotePathFor(editStreamPath.text.toString())
            test(findViewById(R.id.textSlingerResult)) { testSlinger(home, away, port, path) }
        }

        findViewById<Button>(R.id.buttonSave).setOnClickListener {
            prefs.homeHost = editHost.text.toString().trim()
            prefs.awayHost = editAwayHost.text.toString().trim()
            prefs.port = editPort.text.toString().trim().ifBlank { "8080" }
            prefs.streamPath = editStreamPath.text.toString().trim().ifBlank { "/slingbox" }
            prefs.lowStreamPath = editLowStreamPath.text.toString().trim()
            prefs.recorderHost = editRecorderHost.text.toString().trim()
            prefs.cachingMs = (editCaching.text.toString().toIntOrNull() ?: 500).coerceIn(100, 10000)
            finish()
        }
    }

    /** 用意してある局から、一覧に出すものをまとめて選ぶ(自分で足した局はそのまま) */
    private fun pickChannels(store: ChannelStore, onSaved: () -> Unit) {
        val all = ChannelPresets.all
        val channels = store.load()
        val checked = BooleanArray(all.size) { i -> channels.any { ChannelPresets.same(it, all[i]) } }
        val dialog = AlertDialog.Builder(this)
            .setTitle("一覧に出す局")
            .setMultiChoiceItems(all.map { "${it.pre} ${it.digits}  ${it.name}" }.toTypedArray(), checked) { _, i, on -> checked[i] = on }
            .setPositiveButton(R.string.ok) { _, _ ->
                all.forEachIndexed { i, p ->
                    val present = channels.any { ChannelPresets.same(it, p) }
                    if (checked[i] && !present) channels.add(p)
                    if (!checked[i] && present) channels.removeAll { ChannelPresets.same(it, p) }
                }
                store.save(channels)
                onSaved()
            }
            .setNegativeButton(R.string.cancel, null)
            .setNeutralButton("すべて外す", null)
            .show()
        // 閉じずに、全部外す⇔全部選ぶ を切り替える
        val toggle = dialog.getButton(AlertDialog.BUTTON_NEUTRAL)
        toggle.text = if (checked.any { it }) "すべて外す" else "すべて選ぶ"
        toggle.setOnClickListener {
            val on = checked.none { it }
            for (i in checked.indices) { checked[i] = on; dialog.listView.setItemChecked(i, on) }
            toggle.text = if (on) "すべて外す" else "すべて選ぶ"
        }
    }

    /** 自宅、だめなら外出先の順に試し、結果の文を返す */
    private fun testSlinger(home: String, away: String, port: String, path: String): String {
        val homeError = if (home.isBlank()) "IPが未入力です" else Route.check("$home:$port", path)
        if (homeError == null) return "OK:自宅の接続でつながりました"
        if (away.isBlank()) return "接続できません: $homeError"
        val awayError = Route.check("$away:$port", path)
        return if (awayError == null) "OK:外出先の接続でつながりました" else "自宅: $homeError\n外出先: $awayError"
    }
}
