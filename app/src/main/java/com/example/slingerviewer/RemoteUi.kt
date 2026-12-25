package com.example.slingerviewer

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.widget.TextViewCompat

/**
 * リモコンの部品。ボタンを押すと onPress(キー定義) が呼ばれる。
 */
class RemoteUi(
    private val ctx: Context,
    private val onPress: (RemoteKey) -> Unit
) {

    private val dp = ctx.resources.displayMetrics.density
    private fun px(v: Int) = (v * dp).toInt()

    private val keyColor = Ui.color(ctx, com.google.android.material.R.attr.colorSurfaceVariant)
    private val textColor = Ui.color(ctx, com.google.android.material.R.attr.colorOnSurface)

    private val colors = mapOf(
        "blue" to "#1E5BD8", "red" to "#D02B2B", "green" to "#1E9A4A", "yellow" to "#B89400",
        "rec" to "#C0392B", "power" to "#B3261E", "ok" to "#1F5FA8",
    )

    private fun btn(id: String, label: String?, height: Int): TextView {
        val key = RemoteKeys.byId.getValue(id)
        val accent = colors[id]?.let { Color.parseColor(it) }
        return TextView(ctx).apply {
            text = Ui.plain(label ?: key.label)
            contentDescription = key.label
            gravity = Gravity.CENTER
            maxLines = 1
            TextViewCompat.setAutoSizeTextTypeUniformWithConfiguration(this, 9, 15, 1, TypedValue.COMPLEX_UNIT_SP)
            setTextColor(if (accent != null) Color.WHITE else textColor)
            setPadding(px(4), 0, px(4), 0)
            minHeight = px(height)
            val shape = GradientDrawable().apply { cornerRadius = 12 * dp; setColor(accent ?: keyColor) }
            background = RippleDrawable(ColorStateList.valueOf(0x40808080), shape, null)
            isClickable = true
            isFocusable = true
            setOnClickListener { onPress(key) }
        }
    }

    private fun line(cells: List<View>, height: Int) = LinearLayout(ctx).apply {
        orientation = LinearLayout.HORIZONTAL
        for (c in cells) addView(c, LinearLayout.LayoutParams(0, px(height), 1f).apply {
            setMargins(px(3), px(3), px(3), px(3))
        })
    }

    /** 横一列。要素は id か (id, 表示名) */
    private fun LinearLayout.row(vararg specs: Any, height: Int = 44) {
        val cells = specs.map { if (it is Pair<*, *>) it.first as String to it.second as String else it as String to null }
        addView(line(cells.map { btn(it.first, it.second, height) }, height))
    }

    /** 決まった列数で並べる。最後の行の余りは空ける */
    private fun LinearLayout.grid(ids: List<String>, columns: Int, height: Int = 44) {
        for (part in ids.chunked(columns)) {
            val cells = part.map<String, View> { btn(it, null, height) } + List(columns - part.size) { View(ctx) }
            addView(line(cells, height))
        }
    }

    /** 丸い十字キー。四隅によく使うボタン */
    private fun dpad() = android.widget.FrameLayout(ctx).apply {
        val size = 204
        fun oval(color: Int) = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(color) }
        addView(View(ctx).apply { background = oval(keyColor) },
            android.widget.FrameLayout.LayoutParams(px(size), px(size), Gravity.CENTER))
        fun put(id: String, w: Int, h: Int, gravity: Int, round: Boolean = false, dx: Int = 0, dy: Int = 0) {
            val b = btn(id, null, h)
            if (round) {
                val fill = colors[id]?.let { Color.parseColor(it) } ?: Color.TRANSPARENT
                b.background = RippleDrawable(ColorStateList.valueOf(0x40808080), oval(fill), oval(Color.WHITE))
            }
            addView(b, android.widget.FrameLayout.LayoutParams(px(w), px(h), gravity)
                .apply { setMargins(px(3 + dx), px(3 + dy), px(3 + dx), px(3 + dy)) })
        }
        put("up", 76, 58, Gravity.TOP or Gravity.CENTER_HORIZONTAL, true, dy = 2)
        put("down", 76, 58, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL, true, dy = 2)
        put("ok", 80, 80, Gravity.CENTER, true)
        // 左右は中心からの距離で置く
        for ((id, side) in listOf("left" to -1, "right" to 1)) {
            val b = btn(id, null, 76)
            b.background = RippleDrawable(ColorStateList.valueOf(0x40808080), oval(Color.TRANSPARENT), oval(Color.WHITE))
            b.translationX = side * 71 * dp
            addView(b, android.widget.FrameLayout.LayoutParams(px(58), px(76), Gravity.CENTER))
        }
        put("guide", 72, 48, Gravity.TOP or Gravity.START)
        put("home", 72, 48, Gravity.TOP or Gravity.END)
        put("back", 72, 48, Gravity.BOTTOM or Gravity.START)
        put("option", 72, 48, Gravity.BOTTOM or Gravity.END)
    }

    private fun gap(dp: Int = 8) = View(ctx).apply { layoutParams = LinearLayout.LayoutParams(1, px(dp)) }

    /** 幅が足りない画面では、中身を同じ比率で縮める */
    private class ShrinkBox(ctx: Context, val child: View, val needW: Int, val childH: Int) : android.view.ViewGroup(ctx) {
        init { addView(child); child.pivotX = 0f; child.pivotY = 0f }
        override fun onMeasure(widthSpec: Int, heightSpec: Int) {
            val w = MeasureSpec.getSize(widthSpec)
            val inner = maxOf(w, needW)
            child.measure(MeasureSpec.makeMeasureSpec(inner, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(childH, MeasureSpec.EXACTLY))
            val scale = w / inner.toFloat()
            child.scaleX = scale
            child.scaleY = scale
            setMeasuredDimension(w, (childH * scale).toInt())
        }
        override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) = child.layout(0, 0, child.measuredWidth, child.measuredHeight)
    }

    /** 広い画面でも、ボタンが間延びしない幅まで */
    private class MaxWidth(ctx: Context, val max: Int) : LinearLayout(ctx) {
        override fun onMeasure(widthSpec: Int, heightSpec: Int) =
            super.onMeasure(MeasureSpec.makeMeasureSpec(minOf(MeasureSpec.getSize(widthSpec), max), MeasureSpec.EXACTLY), heightSpec)
    }

    private fun page() = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }

    /** よく使うものを上に、数字とそのほかは下で切り替える */
    fun build(): LinearLayout = MaxWidth(ctx, px(520)).apply {
        orientation = LinearLayout.VERTICAL
        layoutParams = android.widget.FrameLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT, Gravity.CENTER_HORIZONTAL)
        setPadding(px(10), px(8), px(10), px(12))
        row("power", "tv_terrestrial", "tv_bs", "tv_cs", height = 42)
        addView(gap())
        addView(ShrinkBox(ctx, dpad(), px(328), px(210)))
        addView(gap())
        row("prev" to "|◀◀", "rew" to "◀◀", "play" to "▶", "ff" to "▶▶", "next" to "▶▶|", height = 46)
        row("replay", "pause" to "❚❚", "stop" to "■", "advance", height = 46)
        addView(gap())
        row("blue", "red", "green", "yellow", height = 36)
        addView(gap(12))

        val numbers = page().apply {
            grid((1..12).map { "ch$it" }, 3, 46)
            row("ch_down", "tenkey", "ch_up", height = 46)
        }
        val others = page().apply {
            grid(listOf("info", "display", "menu", "audio", "subtitle", "dbutton", "rec", "write", "delete", "eject"), 3)
            visibility = View.GONE
        }
        addView(Ui.segments(ctx, listOf("数字・CH" to false, "そのほか" to true), false) {
            numbers.visibility = if (it) View.GONE else View.VISIBLE
            others.visibility = if (it) View.VISIBLE else View.GONE
        }, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT)
            .apply { gravity = Gravity.CENTER_HORIZONTAL; bottomMargin = px(6) })
        addView(numbers)
        addView(others)
    }
}
