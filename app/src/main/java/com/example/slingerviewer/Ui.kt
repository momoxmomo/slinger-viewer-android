package com.example.slingerviewer

import android.content.Context
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.ImageButton
import android.widget.LinearLayout
import androidx.appcompat.widget.AppCompatImageButton
import com.google.android.material.button.MaterialButton
import com.google.android.material.button.MaterialButtonToggleGroup
import com.google.android.material.color.MaterialColors

/** どのパネルでも同じ見た目にするための部品 */
object Ui {
    fun px(ctx: Context, dp: Int) = (dp * ctx.resources.displayMetrics.density).toInt()

    fun color(ctx: Context, attr: Int) = MaterialColors.getColor(ctx, attr, 0)

    /** 矢印の記号が、機種によって色つきの絵文字になるのを防ぐ */
    fun plain(s: String) = s.replace('▶', '►').replace('◀', '◄')

    /** パネルの一番上の行。左右に分けて置き、幅が足りなければ右側を2段目に回す */
    class SplitBar(ctx: Context) : ViewGroup(ctx) {
        private var split = Int.MAX_VALUE
        private var twoRows = false
        private val rowH = px(ctx, 52)

        init { setPadding(px(ctx, 12), 0, px(ctx, 4), 0) }

        /** これより後に足す部品は右に寄せる */
        fun push() { split = childCount }

        private fun shown(right: Boolean) = (0 until childCount).filter { (it >= split) == right }
            .map { getChildAt(it) }.filter { it.visibility != GONE }

        override fun onMeasure(widthSpec: Int, heightSpec: Int) {
            val w = MeasureSpec.getSize(widthSpec)
            for (c in shown(false) + shown(true)) measureChild(c, widthSpec, MeasureSpec.makeMeasureSpec(rowH, MeasureSpec.AT_MOST))
            twoRows = (shown(false) + shown(true)).sumOf { it.measuredWidth } > w - paddingLeft - paddingRight
            setMeasuredDimension(w, if (twoRows) rowH * 2 - px(context, 8) else rowH)
        }

        override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
            fun place(views: List<View>, start: Int, top: Int) {
                var x = start
                for (v in views) {
                    val y = top + (rowH - v.measuredHeight) / 2
                    v.layout(x, y, x + v.measuredWidth, y + v.measuredHeight)
                    x += v.measuredWidth
                }
            }
            place(shown(false), paddingLeft, 0)
            val right = shown(true)
            place(right, width - paddingRight - right.sumOf { it.measuredWidth }, if (twoRows) height - rowH else 0)
        }
    }

    /** 1つだけ選べる切り替え */
    fun <T> segments(ctx: Context, items: List<Pair<String, T>>, selected: T, onSelect: (T) -> Unit): MaterialButtonToggleGroup {
        val group = MaterialButtonToggleGroup(ctx).apply { isSingleSelection = true; isSelectionRequired = true }
        val ids = HashMap<Int, T>()
        for ((label, value) in items) {
            val b = MaterialButton(ctx, null, com.google.android.material.R.attr.materialButtonOutlinedStyle).apply {
                id = View.generateViewId()
                text = label
                textSize = 13f
                minWidth = 0
                minimumWidth = 0
                insetTop = 0
                insetBottom = 0
                minHeight = 0
                minimumHeight = 0
                setPadding(px(ctx, 13), 0, px(ctx, 13), 0)
            }
            group.addView(b, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, px(ctx, 36)))
            ids[b.id] = value
            if (value == selected) group.check(b.id)
        }
        group.addOnButtonCheckedListener { _, id, checked -> if (checked) onSelect(ids.getValue(id)) }
        return group
    }

    fun textButton(ctx: Context, label: String, action: () -> Unit) =
        MaterialButton(ctx, null, com.google.android.material.R.attr.borderlessButtonStyle).apply {
            text = plain(label)
            textSize = 13f
            minWidth = 0
            minimumWidth = 0
            setPadding(px(ctx, 9), 0, px(ctx, 9), 0)
            setOnClickListener { action() }
        }

    fun iconButton(ctx: Context, icon: Int, label: String, action: () -> Unit): ImageButton = AppCompatImageButton(ctx).apply {
        setImageResource(icon)
        contentDescription = label
        val v = TypedValue()
        ctx.theme.resolveAttribute(android.R.attr.selectableItemBackgroundBorderless, v, true)
        setBackgroundResource(v.resourceId)
        setColorFilter(color(ctx, com.google.android.material.R.attr.colorOnSurfaceVariant))
        layoutParams = LinearLayout.LayoutParams(px(ctx, 44), px(ctx, 44))
        setOnClickListener { action() }
    }
}
