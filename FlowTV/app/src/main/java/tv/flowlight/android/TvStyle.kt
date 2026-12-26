package tv.flowlight.android

import android.graphics.Color
import android.graphics.Typeface
import android.widget.TextView

internal object TvStyle {
    val canvas = Color.rgb(8, 18, 33)
    val surface = Color.rgb(22, 41, 61)
    val active = Color.rgb(21, 70, 77)
    val accent = Color.rgb(105, 237, 207)
    val primary = Color.rgb(242, 247, 252)
    val secondary = Color.rgb(182, 202, 222)
    val medium = Typeface.create("sans-serif-medium", Typeface.NORMAL)
}

internal fun TextView.tvType(size:Int) {
    textSize = size.toFloat()
    typeface = if(size >= 16) TvStyle.medium else Typeface.DEFAULT
    if(size >= 18) paint.isFakeBoldText = true
}
