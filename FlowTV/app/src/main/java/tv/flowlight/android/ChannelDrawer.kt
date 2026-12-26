package tv.flowlight.android

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.StateListDrawable
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.*

/** A separate focus surface over the player. Moving focus never changes the stream. */
internal class ChannelDrawer(context: Context, private val docked: Boolean = false, private val closed: () -> Unit) : LinearLayout(context) {
    private val mint = TvStyle.accent
    private val ink = TvStyle.canvas
    private val selected = intArrayOf(android.R.attr.state_selected)
    private var detail: ((Int) -> String?)? = null
    fun refreshDates() { if (detail != null) rows.invalidateViews() }
    private var channels = emptyList<String>()
    private var action: ((Int) -> Unit)? = null
    private val footer = label(13, TvStyle.secondary)
    private val sub = label(12, mint)
    private var waiting = false
    private var onFocusRow: ((Int) -> Unit)? = null
    fun focusList() { rows.requestFocus() }
    fun path(text: String) { sub.text = text }
    private var playing = -1
    private val heading = label(18, Color.WHITE)
    private val count = label(12, mint)
    private val rows = ListView(context)
    private val autoHide = Runnable { hide() }

    fun resetIdleTimer() {
        removeCallbacks(autoHide)
        if (!docked && !waiting && visibility == VISIBLE) postDelayed(autoHide, 5_000L)
    }
    private fun dp(n: Int) = (n * resources.displayMetrics.density).toInt()
    private fun label(size: Int, tint: Int) = TextView(context).apply {
        tvType(size)
        setTextColor(tint)
        gravity = Gravity.CENTER_VERTICAL
        isSingleLine = true
        ellipsize = TextUtils.TruncateAt.END
    }
    private fun colors(default: Int) = ColorStateList(
        arrayOf(selected, intArrayOf()), intArrayOf(ink, default)
    )

    init {
        visibility = GONE
        orientation = VERTICAL
        if (docked) setPadding(dp(5),0,dp(5),0) else setPadding(dp(20), dp(14), dp(14), dp(10))
        sub.ellipsize = TextUtils.TruncateAt.START
        setBackgroundColor(Color.argb(237, 8, 21, 37))
        elevation = dp(6).toFloat()
        val header = LinearLayout(context)
        header.addView(heading, LayoutParams(0, -1, 1f))
        header.addView(count, LayoutParams(-2, -1))
        addView(sub, LayoutParams(-1, dp(22)))
        addView(header, LayoutParams(-1, dp(39)))
        rows.selector = ColorDrawable(Color.TRANSPARENT)
        rows.divider = null
        rows.dividerHeight = dp(3)
        rows.isVerticalScrollBarEnabled = false
        rows.adapter = object : BaseAdapter() {
            override fun getCount() = channels.size
            override fun getItem(i: Int) = channels[i]
            override fun getItemId(i: Int) = i.toLong()
            override fun getView(i: Int, old: View?, parent: ViewGroup): View {
                val row = old as? LinearLayout ?: makeRow()
                (row.getChildAt(0) as TextView).apply {
                    text = if (i == playing) "▶" else if (docked) "" else (i + 1).toString()
                    setTextColor(colors(if (i == playing) mint else TvStyle.secondary))
                }
                (row.getChildAt(1) as TextView).apply {
                    val extra = detail?.invoke(i)
                    row.layoutParams.height = dp(if (extra == null) 44 else 56)
                    if (extra != null) sourceLine(channels[i],extra,parent.width-dp(61))
                    else {
                        isSingleLine = true
                        ellipsize = TextUtils.TruncateAt.MARQUEE
                        text = channels[i]
                    }
                    setTextColor(colors(if (i == playing) mint else Color.WHITE))
                }
                return row
            }
        }
        rows.setOnItemClickListener { _, _, i, _ -> choose(i) }
        rows.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onNothingSelected(parent: AdapterView<*>?) = Unit
            override fun onItemSelected(parent: AdapterView<*>?, child: View?, i: Int, id: Long) {
                count.text = "  " + (i + 1) + " / " + channels.size
                if (i in channels.indices) onFocusRow?.invoke(i)
            }
        }
        addView(rows, LayoutParams(-1, 0, 1f))
        addView(footer, LayoutParams(-1, dp(34)))
    }

    private fun makeRow() = LinearLayout(context).apply {
        layoutParams = AbsListView.LayoutParams(-1, dp(39))
        setPadding(dp(9), 0, dp(9), 0)
        background = StateListDrawable().apply {
            addState(selected, GradientDrawable().apply {
                cornerRadius = dp(8).toFloat()
                setColor(mint)
            })
            addState(intArrayOf(), ColorDrawable(Color.TRANSPARENT))
        }
        addView(label(12, mint), LayoutParams(dp(if (docked) 13 else 38), -1))
        addView(label(if (docked) 15 else 16, Color.WHITE).apply {
            ellipsize = TextUtils.TruncateAt.MARQUEE
            marqueeRepeatLimit = -1
        }, LayoutParams(0, -1, 1f))
    }

    fun show(labels: List<String>, name: String, path: String, help: String,
             marked: Int = -1, focus: Int = marked, loading: Boolean = false, onFocus: ((Int) -> Unit)? = null, subtitle: ((Int) -> String?)? = null, select: (Int) -> Unit) {
        if (labels.isEmpty()) return
        detail = subtitle
        channels = labels
        action = select
        onFocusRow = onFocus
        waiting = loading
        playing = marked
        val pos = focus.coerceIn(0, labels.lastIndex)
        heading.text = name
        sub.text = path
        footer.text = help
        count.text = "  " + (pos + 1) + " / " + labels.size
        (rows.adapter as BaseAdapter).notifyDataSetChanged()
        if (visibility != VISIBLE) {
            visibility = VISIBLE
            if (!docked) translationX = -resources.displayMetrics.widthPixels * .31f
            animate().translationX(0f).setDuration(155).start()
        }
        if (!docked) rows.requestFocus()
        rows.setSelectionFromTop(pos, minOf(pos, 4) * dp(42))
        resetIdleTimer()
    }
    val focusIndex get() = rows.selectedItemPosition
    fun confirm() = choose(rows.selectedItemPosition)
    private fun choose(i: Int) {
        if (i in channels.indices) action?.invoke(i)
    }
    fun hide() {
        if (visibility != VISIBLE) return
        closed()
        action = null
        detail = null
        onFocusRow = null
        removeCallbacks(autoHide)
        animate().cancel()
        visibility = GONE
        channels = emptyList()
        (rows.adapter as BaseAdapter).notifyDataSetChanged()
    }
}
