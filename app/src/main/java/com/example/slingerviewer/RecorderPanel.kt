package com.example.slingerviewer

import android.app.Activity
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.text.Editable
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.ArrayAdapter
import android.widget.BaseAdapter
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.ScrollView
import android.widget.Spinner
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.concurrent.Executors

/** 録画タブ(予約の一覧と、録画した番組の一覧)。 */
class RecorderPanel(
    private val activity: Activity,
    prefs: ServerPrefs,
    private val channels: () -> List<Channel>
) {
    private enum class Page(val label: String) { RESERVED("予約"), AUTO("おまかせ"), RECORDED("録画") }

    /** 同じシリーズの録画をまとめた行。押すと開く */
    private class Group(val key: String, val title: String, val items: List<Recorder.Recording>)

    private val recorder = Recorder(prefs) { activity.runOnUiThread { toast("レコーダーを起こしています…(15秒ほど)") } }
    private val ui = Handler(Looper.getMainLooper())
    private val io = Executors.newSingleThreadExecutor()
    private val saved = activity.getSharedPreferences("slinger_ui", Context.MODE_PRIVATE)
    private val dp = activity.resources.displayMetrics.density
    private fun px(v: Int) = (v * dp).toInt()

    private var page = Page.RESERVED
    /** 最後に読んだ予約 */
    var reservations: List<Recorder.Reservation> = emptyList()
        private set
    private var reservationsAt = 0L
    private var reservationsTried = 0L
    private var recordings: List<Recorder.Recording>? = null
    private var disks = ""
    private val opened = HashSet<String>()
    /** 絞り込むジャンル。-1 はすべて */
    private var genre = -1

    private val info = TextView(activity).apply { textSize = 12f; alpha = 0.75f; setPadding(px(14), px(2), px(14), px(4)) }
    private val search = EditText(activity).apply {
        hint = "番組名で探す"; isSingleLine = true; textSize = 14f
        addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun afterTextChanged(s: Editable?) = draw()
        })
    }
    private val genreButton = Ui.textButton(activity, "すべて ▾") { pickGenre() }
    private val searchRow = LinearLayout(activity).apply { visibility = View.GONE; gravity = Gravity.CENTER_VERTICAL; setPadding(px(10), 0, px(4), 0) }
    private val message = TextView(activity).apply { gravity = Gravity.CENTER; setPadding(px(24), px(24), px(24), px(24)) }
    private val list = ListView(activity)
    val root = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }

    private var shown: List<Any> = emptyList()
    private var inside: Set<Int> = emptySet()

    private val rows = object : BaseAdapter() {
        override fun getCount() = shown.size
        override fun getItem(i: Int) = shown[i]
        override fun getItemId(i: Int) = i.toLong()
        override fun getView(i: Int, old: View?, parent: ViewGroup): View {
            val v = old ?: activity.layoutInflater.inflate(android.R.layout.simple_list_item_2, parent, false)
            val (title, sub) = when (val r = shown[i]) {
                is Recorder.Reservation -> r.title to describe(r)
                is Recorder.Recording -> r.title to describe(r)
                is Group -> "${if (r.key in opened) "▼" else Ui.plain("▶")} ${r.title}(${r.items.size})" to
                    "${day(r.items.last().start)}〜${day(r.items.first().start)}  ${name(r.items[0].type, r.items[0].service)}" +
                    r.items.count { it.unwatched }.let { if (it > 0) "・未視聴 $it" else "" }
                else -> "" to ""
            }
            // 開いたシリーズの中身は字下げする
            v.setPadding(px(if (i in inside) 34 else 16), px(6), px(16), px(8))
            v.findViewById<TextView>(android.R.id.text1).apply { text = title; textSize = 15f; maxLines = 2 }
            v.findViewById<TextView>(android.R.id.text2).apply { text = sub; textSize = 12f }
            return v
        }
    }

    init {
        val bar = Ui.SplitBar(activity)
        bar.addView(Ui.segments(activity, Page.values().map { it.label to it }, page) { page = it; message.text = ""; draw(); load() })
        bar.push()
        bar.addView(Ui.iconButton(activity, R.drawable.ic_refresh, "更新") { load() })
        root.addView(bar)
        root.addView(info)
        searchRow.addView(search, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        searchRow.addView(genreButton)
        root.addView(searchRow)
        val body = FrameLayout(activity)
        body.addView(list)
        body.addView(message, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER))
        root.addView(body, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        list.adapter = rows
        list.setOnItemClickListener { _, _, i, _ ->
            when (val r = shown[i]) {
                is Recorder.Reservation -> edit(r)
                is Recorder.Recording -> recordingMenu(r)
                is Group -> { if (!opened.remove(r.key)) opened.add(r.key); draw() }
            }
        }
    }

    // ---------------------------------------------------------------- 一覧
    private fun describe(r: Recorder.Reservation) = listOfNotNull(
        when { r.recording -> "● 録画中"; r.conflict -> "⚠ ほかの予約と重複"; else -> null },
        "${span(r.start, r.seconds)}  ${name(r.type, r.service)}",
        listOfNotNull(Recorder.modeName(r.mode), if (r.dest == Recorder.USB) "USB" else null,
            Recorder.repeats(r.start).firstOrNull { it.first == r.repeat && r.repeat != "1" }?.second,
            null).joinToString("・")
    ).joinToString("\n")

    private fun describe(r: Recorder.Recording) = "${span(r.start, r.seconds)}  ${name(r.type, r.service)}\n" +
        listOfNotNull("${r.seconds / 60}分", if (r.dest == Recorder.USB) "USB" else null, if (r.recording) "● 録画中" else null,
            if (r.unwatched) "未視聴" else null, if (r.protected) "保護" else null).joinToString("・")

    private fun name(type: Int, service: Int) = Recorder.channelName(channels(), type, service)
    private fun gb(mb: Long) = "%.1fGB".format(mb / 1000f)

    private fun day(t: Long) = SimpleDateFormat("M/d", Locale.JAPAN).apply { timeZone = TimeZone.getTimeZone("Asia/Tokyo") }.format(Date(t))

    private fun draw() {
        val recorded = page == Page.RECORDED
        searchRow.visibility = if (recorded) View.VISIBLE else View.GONE
        val loaded = if (recorded) recordings != null else reservationsAt > 0
        val rowsNow = ArrayList<Any>()
        val indent = HashSet<Int>()
        if (recorded) {
            val words = search.text.toString().trim().split(Regex("\\s+")).map { fold(it) }
            val hits = recordings.orEmpty().filter { r -> (genre < 0 || r.genre == genre) && words.all { it in fold(r.title) } }
            for ((key, items) in hits.groupBy { "${it.type}-${it.service}-${series(it.title)}" }) {
                if (items.size == 1) { rowsNow.add(items[0]); continue }
                rowsNow.add(Group(key, seriesTitle(items[0].title), items))
                if (key in opened) for (r in items) { indent.add(rowsNow.size); rowsNow.add(r) }
            }
            info.text = if (loaded) "${hits.size}件   $disks" else ""
        } else {
            rowsNow.addAll(reservations.filter { it.auto == (page == Page.AUTO) })
            info.text = when {
                !loaded -> ""
                page == Page.AUTO -> "${rowsNow.size}件   レコーダーが自動で入れた予約"
                else -> "${rowsNow.size}件"
            }
        }
        shown = rowsNow
        inside = indent
        rows.notifyDataSetChanged()
        if (loaded) message.text = if (shown.isEmpty()) "ありません" else ""
    }

    private fun pickGenre() {
        val have = recordings.orEmpty().map { it.genre }.toSet()
        val choices = listOf(-1 to "すべて") + Recorder.GENRES.mapIndexed { i, s -> i to s }.filter { it.first in have }
        AlertDialog.Builder(activity).setTitle("ジャンル").setItems(choices.map { it.second }.toTypedArray()) { _, i ->
            genre = choices[i].first
            genreButton.text = "${choices[i].second} ▾"
            draw()
        }.show()
    }

    /** タブを開いたとき */
    fun start() { draw(); load() }

    private fun load() {
        val p = page
        if (p != Page.RECORDED) { loadReservations(true); return }
        if (recordings == null) message.text = "レコーダーから読み込んでいます…"
        run({
            val list = ArrayList<Recorder.Recording>()
            val space = ArrayList<String>()
            for (dest in listOf(Recorder.HDD, Recorder.USB)) {
                val disk = recorder.disk(dest) ?: continue
                list.addAll(recorder.recordings(dest))
                space.add("${if (dest == Recorder.HDD) "HDD" else "USB"} 残り${gb(disk.freeMb)}")
            }
            list.sortedByDescending { it.start } to space.joinToString(" / ")
        }, { failed(it) }) { (d, text) ->
            disks = text
            recordings = d
            if (page == Page.RECORDED) draw()
        }
    }

    /** show=false なら、失敗しても知らせず、1分以内なら読み直さない */
    fun loadReservations(show: Boolean) {
        val now = System.currentTimeMillis()
        if (!show && now - reservationsTried < 60_000L) return
        reservationsTried = now
        if (show && reservationsAt == 0L) message.text = "レコーダーから読み込んでいます…"
        run({ recorder.reservations() }, { if (show) failed(it) }) { gotReservations(it) }
    }

    private fun gotReservations(d: List<Recorder.Reservation>) {
        reservations = d
        reservationsAt = System.currentTimeMillis()
        if (page != Page.RECORDED) draw()
    }

    private fun failed(error: String) {
        if (shown.isEmpty()) message.text = error else toast(error)
    }

    // ---------------------------------------------------------------- 予約
    /** 予約の変更と取り消しの画面 */
    private fun edit(r: Recorder.Reservation) {
        val box = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL; setPadding(px(24), px(8), px(24), 0) }
        fun note(s: String) = box.addView(TextView(activity).apply { text = s; textSize = 13f; setPadding(0, 0, 0, px(6)) })
        note("${span(r.start, r.seconds)}\n${name(r.type, r.service)}")
        if (r.auto) note("レコーダーが自動で入れた「おまかせ」の予約です。取り消しても、また入ることがあります。")
        if (r.conflict) note("⚠ ほかの予約と重なっていて、録画できないおそれがあります。")
        fun choice(label: String, options: List<Pair<String, String>>, now: String): () -> String {
            // いまの値が選択肢に無ければ、そのまま残せるようにする
            val all = if (options.any { it.first == now }) options else options + (now to "いまのまま($now)")
            box.addView(TextView(activity).apply { text = label; textSize = 12f; alpha = 0.7f; setPadding(0, px(6), 0, 0) })
            val spinner = Spinner(activity)
            spinner.adapter = ArrayAdapter(activity, android.R.layout.simple_spinner_dropdown_item, all.map { it.second })
            spinner.setSelection(all.indexOfFirst { it.first == now })
            box.addView(spinner, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, px(44)))
            return { all[spinner.selectedItemPosition].first }
        }
        val mode = choice("画質", Recorder.MODES, r.mode)
        val dest = choice("録画先", Recorder.DESTS, r.dest)
        val repeat = choice("毎回録画", Recorder.repeats(r.start), r.repeat)
        val b = AlertDialog.Builder(activity).setTitle(r.title).setView(ScrollView(activity).apply { addView(box) })
        if (!r.recording) b.setPositiveButton("変更") { _, _ ->
            save(r.copy(mode = mode(), dest = dest(), repeat = repeat()))
        }
        b.setNegativeButton("予約を取り消す") { _, _ -> confirmCancel(r) }
        b.setNeutralButton("閉じる", null)
        b.show()
    }

    private fun save(r: Recorder.Reservation) {
        val fresh = r.id.isEmpty()
        toast(if (fresh) "予約しています…" else "変更しています…")
        run({
            recorder.save(r)
            recorder.reservations()   // 本当に入ったか、読み直して確かめる
        }, { alert(if (fresh) "予約できませんでした" else "変更できませんでした", it) }) { d ->
            gotReservations(d)
            val made = d.firstOrNull { it.type == r.type && it.service == r.service && kotlin.math.abs(it.start - r.start) < 600_000L }
            when {
                made == null -> alert("予約を確認できません", "レコーダーは受け付けましたが、予約の一覧に見当たりません。レコーダーの予約リストを確かめてください。")
                made.conflict -> alert("予約が重なっています", "予約しましたが、ほかの予約と重なっていて、録画できないおそれがあります。\n\n${made.title}")
                else -> toast(if (fresh) "予約しました: ${made.title}" else "変更しました: ${made.title}")
            }
        }
    }

    private fun confirmCancel(r: Recorder.Reservation) = confirm("予約を取り消しますか?",
        "${r.title}\n${span(r.start, r.seconds)}" + if (r.recording) "\n\nいま録画中です。" else "", "取り消す") {
        run({ recorder.cancel(r); recorder.reservations() }, { alert("取り消せませんでした", it) }) { d ->
            gotReservations(d)
            toast("取り消しました")
        }
    }

    // ---------------------------------------------------------------- 録画した番組
    private fun recordingMenu(t: Recorder.Recording) {
        val actions = listOf<Pair<String, () -> Unit>>(
            "再生する" to { play(t) },
            "番組の説明" to { run({ recorder.detail(t) }, ::toast) { alert(t.title, it.ifEmpty { "説明はありません" }) } },
            (if (t.protected) "保護を外す" else "保護する(消せないようにする)") to {
                changed(if (t.protected) "保護を外しました" else "保護しました") { recorder.protect(t, !t.protected) }
            },
            "名前を変える" to { rename(t) },
            "削除する" to {
                when {
                    t.protected -> alert("削除できません", "保護されています。先に保護を外してください。")
                    t.recording -> alert("削除できません", "録画中です。")
                    else -> confirm("この録画を削除しますか?", "${t.title}\n${span(t.start, t.seconds)}\n\n元に戻せません。", "削除する") {
                        changed("削除しました") { recorder.delete(t) }
                    }
                }
            },
        )
        AlertDialog.Builder(activity).setTitle(t.title)
            .setItems(actions.map { it.first }.toTypedArray()) { _, i -> actions[i].second() }.show()
    }

    private fun play(t: Recorder.Recording) {
        toast("レコーダーで再生を始めます…")
        run({ recorder.play(t) }, { alert("再生できませんでした", it) }) { toast("再生しています。操作は「リモコン」でできます") }
    }

    private fun rename(t: Recorder.Recording) {
        val edit = EditText(activity).apply { setText(t.title) }
        val box = FrameLayout(activity).apply { setPadding(px(20), px(8), px(20), 0); addView(edit) }
        AlertDialog.Builder(activity).setTitle("名前を変える").setView(box).setNegativeButton("やめる", null)
            .setPositiveButton("変える") { _, _ ->
                val name = edit.text.toString().trim()
                if (name.isNotEmpty() && name != t.title) changed("名前を変えました") { recorder.rename(t, name) }
            }.show()
    }

    private fun changed(done: String, job: () -> Unit) =
        run(job, { alert("できませんでした", it) }) { toast(done); load() }

    // ---------------------------------------------------------------- 部品
    /** 裏で job を行い、結果を画面側で受け取る。レコーダーへの依頼は1件ずつ */
    private fun <T> run(job: () -> T, onError: (String) -> Unit, onDone: (T) -> Unit) {
        if (io.isShutdown) return
        io.execute {
            val r = try { Result.success(job()) } catch (e: Exception) { Result.failure(e) }
            ui.post {
                if (activity.isFinishing || activity.isDestroyed) return@post
                r.fold(onDone) { onError(it.message ?: it.javaClass.simpleName) }
            }
        }
    }

    private fun confirm(title: String, text: String, yes: String, job: () -> Unit) {
        AlertDialog.Builder(activity).setTitle(title).setMessage(text)
            .setPositiveButton(yes) { _, _ -> job() }.setNegativeButton("やめる", null).show()
    }

    private fun alert(title: String, text: String) {
        AlertDialog.Builder(activity).setTitle(title).setMessage(text).setPositiveButton("閉じる", null).show()
    }

    private fun toast(s: String) = Toast.makeText(activity, s, Toast.LENGTH_SHORT).show()

    fun close() = io.shutdown()

    companion object {
        private const val DAY = 86_400_000L

        /** 例: 12/25(金) 21:00〜22:00 */
        fun span(start: Long, seconds: Int): String {
            fun f(p: String, t: Long) = SimpleDateFormat(p, Locale.JAPAN)
                .apply { timeZone = TimeZone.getTimeZone("Asia/Tokyo") }.format(Date(t))
            return f("M/d(E) H:mm", start) + "〜" + f("H:mm", start + seconds * 1000L)
        }

        /** シリーズとしてまとめるための、題名の共通部分(話数や副題を除く) */
        fun seriesTitle(title: String): String {
            // 先頭の [字] や 【生】 のような短い印は外す。長い 【…】 は番組名そのもの
            val t = title.replace(Regex("^([\\[【][^\\]】]{1,3}[\\]】]\\s*)+"), "").trim()
            Regex("^【[^】]{4,}】").find(t)?.let { return it.value }
            val head = t.split(Regex("[#＃「『▼▽◆★☆]|[（(]?第?\\s*[0-9０-９]+\\s*[話回夜章)）]|\\s(?i:week)\\s*[0-9]"), 2)[0]
                .replace(Regex("[\\s　]*[-－〜~]?[0-9０-９]{1,3}[\\s　]*$"), "").trim()
            return if (head.length >= 3) head else t
        }

        fun series(title: String): String = fold(seriesTitle(title)).replace(Regex("\\s+"), "")

        /** 全角と半角、大文字と小文字の違いを無視して探すための形 */
        fun fold(s: String): String = java.text.Normalizer.normalize(s, java.text.Normalizer.Form.NFKC).lowercase()
    }
}
