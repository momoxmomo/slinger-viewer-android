package com.example.slingerviewer

import android.content.Context
import android.view.Gravity
import android.view.ViewGroup
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.recyclerview.widget.ItemTouchHelper
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView

/** チャンネルタブ。押すと選局、長押しで編集・削除、長押しのまま動かすと並べ替え。 */
class ChannelPanel(
    private val ctx: Context,
    private val store: ChannelStore,
    private val channels: MutableList<Channel>,
    private val onWatch: (Channel) -> Unit
) {
    private val saved = ctx.getSharedPreferences("slinger_ui", Context.MODE_PRIVATE)
    private var band = Band.values().firstOrNull { it.name == saved.getString("channel_band", "") }
        ?: Band.TERRESTRIAL

    /** 表に出している局 */
    private val shown = ArrayList<Channel>()
    private val adapter = ChannelAdapter(shown, ::note, onWatch) { _, ch -> showChannelMenu(channels.indexOf(ch), ch) }
    private val empty = TextView(ctx).apply {
        gravity = Gravity.CENTER
        setPadding(Ui.px(ctx, 24), 0, Ui.px(ctx, 24), 0)
        text = "この放送の局は一覧にありません。\n「サーバー設定」の「一覧に出す局を選ぶ」か、右上の「＋」で足せます"
    }
    val root = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }

    init {
        val bar = Ui.SplitBar(ctx)
        bar.addView(Ui.segments(ctx, Band.values().map { it.label to it }, band) {
            band = it
            saved.edit().putString("channel_band", it.name).apply()
            refresh()
        })
        bar.push()
        bar.addView(Ui.iconButton(ctx, R.drawable.ic_add, "局を追加") { showChannelDialog(null, -1) })
        root.addView(bar)
        val list = RecyclerView(ctx).apply { layoutManager = LinearLayoutManager(ctx); adapter = this@ChannelPanel.adapter }
        val body = FrameLayout(ctx)
        body.addView(list, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        body.addView(empty, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER))
        root.addView(body, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        ItemTouchHelper(object : ItemTouchHelper.SimpleCallback(ItemTouchHelper.UP or ItemTouchHelper.DOWN, 0) {
            override fun onMove(rv: RecyclerView, from: RecyclerView.ViewHolder, to: RecyclerView.ViewHolder): Boolean {
                val a = from.bindingAdapterPosition
                val b = to.bindingAdapterPosition
                if (a < 0 || b < 0) return false
                // ほかの放送の局も混ざった元の一覧で、動かす先の局の場所へ移す
                val target = channels.indexOf(shown[b])
                channels.add(target, channels.removeAt(channels.indexOf(shown[a])))
                shown.add(b, shown.removeAt(a))
                adapter.notifyItemMoved(a, b)
                return true
            }
            override fun onSwiped(holder: RecyclerView.ViewHolder, direction: Int) {}
            override fun clearView(rv: RecyclerView, holder: RecyclerView.ViewHolder) {
                super.clearView(rv, holder)
                store.save(channels)
            }
        }).attachToRecyclerView(list)
    }

    /** タブを開いたとき、局や放送が変わったとき */
    fun refresh() {
        shown.clear()
        // 放送がわからない局(古い版で足したもの)は、地デジのところに出して直せるようにする
        shown.addAll(channels.filter { (Band.of(it) ?: Band.TERRESTRIAL) == band })
        adapter.notifyDataSetChanged()
        empty.visibility = if (shown.isEmpty()) TextView.VISIBLE else TextView.GONE
    }

    private fun note(ch: Channel): String {
        return if (Band.of(ch) == null) "長押しして、放送と番号を直してください" else ""
    }

    private fun showChannelMenu(index: Int, channel: Channel) {
        AlertDialog.Builder(ctx)
            .setTitle(channel.name)
            .setItems(arrayOf(ctx.getString(R.string.edit), ctx.getString(R.string.delete))) { _, which ->
                if (which == 0) {
                    showChannelDialog(channel, index)
                } else {
                    channels.removeAt(index)
                    store.save(channels)
                    refresh()
                }
            }
            .show()
    }

    private fun showChannelDialog(existing: Channel?, index: Int) {
        val view = android.view.LayoutInflater.from(ctx).inflate(R.layout.dialog_channel, null)
        val editName = view.findViewById<EditText>(R.id.editName)
        val editDigits = view.findViewById<EditText>(R.id.editDigits)
        val bands = Band.values()
        val spinnerBand = view.findViewById<android.widget.Spinner>(R.id.spinnerBand)
        spinnerBand.adapter = android.widget.ArrayAdapter(ctx, android.R.layout.simple_spinner_dropdown_item, bands.map { it.label })
        fun showBand(c: Channel) { Band.of(c)?.let { spinnerBand.setSelection(it.ordinal) } }
        if (existing == null) spinnerBand.setSelection(band.ordinal)
        existing?.let {
            editName.setText(it.name)
            editDigits.setText(it.digits)
            showBand(it)
        }

        // 知っている局名なら、番号と放送を自動で入れる(あとから直せる)
        if (existing == null) editName.addTextChangedListener(object : android.text.TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun afterTextChanged(s: android.text.Editable?) {
                val p = ChannelPresets.find(s.toString()) ?: return
                editDigits.setText(p.digits)
                showBand(p)
            }
        })

        val dialog = AlertDialog.Builder(ctx)
            .setTitle(R.string.dialog_channel_title)
            .setView(view)
            .setPositiveButton(R.string.ok, null)
            .setNegativeButton(R.string.cancel, null)
            .create()
        dialog.show()
        // 入力が不正なときはダイアログを閉じずに知らせる
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            val name = editName.text.toString().trim()
            val digits = editDigits.text.toString().trim()
            val c = Channel(name, digits, bands[spinnerBand.selectedItemPosition].label)
            when {
                name.isEmpty() -> toast("局名を入力してください")
                digits.isEmpty() || !digits.all { it in '0'..'9' } -> toast("番号は数字だけで入力してください")
                Recorder.channelOf(c) == null -> toast("この番号の局はわかりません(地デジは宮城の局だけです)")
                else -> {
                    if (existing == null) channels.add(c) else channels[index] = c
                    store.save(channels)
                    refresh()
                    dialog.dismiss()
                }
            }
        }
    }

    private fun toast(message: String) = Toast.makeText(ctx, message, Toast.LENGTH_SHORT).show()
}
