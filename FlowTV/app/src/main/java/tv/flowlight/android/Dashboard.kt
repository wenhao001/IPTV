package tv.flowlight.android

import android.content.Context
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.widget.*

internal class Dashboard(ctx:Context):ScrollView(ctx) {
    private var primary:View?=null
    fun enter() { primary?.requestFocus() }
    var hasPreview=false
    private val images=PosterLoader()
    private val stack=LinearLayout(ctx).apply { orientation=LinearLayout.VERTICAL }
    private val mint = TvStyle.accent
    private val ink = TvStyle.primary
    private fun dp(v:Int)=(resources.displayMetrics.density*v).toInt()
    private fun label(t:String,size:Int,color:Int)=TextView(context).apply {
        text=t; tvType(size);setTextColor(color)
        gravity=Gravity.CENTER_VERTICAL
        maxLines=1
        ellipsize=android.text.TextUtils.TruncateAt.END
    }
    private fun tile(v:View, action:()->Unit) {
        v.isFocusable=true
        v.isFocusableInTouchMode=false
        v.setOnClickListener { action() }
        fun paint(on:Boolean) {
            v.background=GradientDrawable().apply {
                cornerRadius=dp(10).toFloat()
                setColor(if(on) TvStyle.active else TvStyle.surface)
                setStroke(dp(if(on) 3 else 1),if(on) mint else Color.rgb(41,66,89))
            }
        }
        paint(false)
        v.setOnFocusChangeListener { _,on ->
            paint(on)
            if(on) v.requestRectangleOnScreen(android.graphics.Rect(0,0,v.width,v.height),true)
        }
    }
    private fun LinearLayout.cell(v:View,w:Int,h:Int,weight:Float=0f) {
        addView(v,LinearLayout.LayoutParams(w,dp(h),weight).apply {setMargins(dp(4),dp(4),dp(4),dp(4))})
    }
    init {
        addView(stack)
        visibility=GONE
        isVerticalScrollBarEnabled=false
    }
    fun render(src:Source?,vod:Source?,vault:Vault,focusContent:Boolean,go:(Int)->Unit,watch:(Source,Entry)->Unit){
        images.cancel()
        stack.removeAllViews()
        visibility=VISIBLE
        val top=LinearLayout(context).apply { if(hasPreview) setPadding(0,dp(10),dp(142),dp(22)) }
        top.cell(label("仪表盘",22,ink),0,37,1f)
        top.cell(label("   "+(src?.label ?: "播放列表")+"   ▾",13,ink).also{tile(it){go(6)}},dp(204),37)
        top.cell(label("   ＋ 添加播放列表",13,mint).also{tile(it){go(8)}},dp(136),37)
        stack.addView(top)
        fun saved(s:Source?,fav:Boolean)=s?.let { runCatching{vault.saved(it.key,fav)}.getOrNull() }.orEmpty()
        val live=saved(src,false).filter{it.live}
        val films=saved(vod,false).filterNot{it.live}
        val featured=films.firstOrNull() ?: live.firstOrNull()
        val owner=if(featured?.live==true)src else vod
        val hero=FrameLayout(context).apply { clipToOutline=true }
        hero.background=GradientDrawable(GradientDrawable.Orientation.LEFT_RIGHT,intArrayOf(0xff102542.toInt(),0xff164558.toInt(),0xff257869.toInt())).apply { cornerRadius=dp(13).toFloat() }
        hero.addView(object:View(context) {
            private val pen=android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
                style=android.graphics.Paint.Style.STROKE
                strokeWidth=dp(2).toFloat()
                color=0x1669edcf
            }
            override fun onDraw(canvas:android.graphics.Canvas) {
                for (i in 1..7) canvas.drawCircle(width-dp(120).toFloat(),height*.5f,height*i*.19f,pen)
            }
        })
        val hasPoster=!featured?.poster.isNullOrBlank()
        if(hasPoster && owner!=null){
            val art=ImageView(context).apply {scaleType=ImageView.ScaleType.FIT_CENTER}
            hero.addView(art,FrameLayout.LayoutParams(dp(220),-1,Gravity.END or Gravity.CENTER_VERTICAL).apply {
                setMargins(0,dp(10),dp(10),dp(10))
            })
            images.bind(art,owner,featured.poster)
        }
        val copy=LinearLayout(context).apply { orientation=LinearLayout.VERTICAL;gravity=Gravity.CENTER_VERTICAL;setPadding(dp(22),0,0,0) }
        val position=if(featured!=null && owner!=null && !featured.live) vault.position(owner.key,featured) else 0L
        copy.cell(label(if(featured==null)"流光 TV" else if(featured.live)"最近直播" else if(position>0) "继续观看    ·    已播 "+position/60000+" 分钟" else "继续观看",13,0xffbcdcff.toInt()),-1,18)
        copy.cell(label(featured?.title ?: "发现直播、电影和剧集",26,Color.WHITE).apply {maxLines=if(hasPoster) 2 else 1},-1,if(hasPoster) 66 else 35)
        val play=label(if(featured==null)"   浏览直播   ›" else "   ▶  继续观看",14,mint)
        primary=play
        play.id=View.generateViewId()
        val sourceButton=top.getChildAt(1)
        sourceButton.id=View.generateViewId()
        play.nextFocusUpId=sourceButton.id
        for(i in 1..2) top.getChildAt(i).nextFocusDownId=play.id
        tile(play){if(owner!=null && featured!=null)watch(owner,featured) else go(1)}
        copy.cell(play,dp(132),35)
        hero.addView(copy,FrameLayout.LayoutParams(-1,-1).apply {rightMargin=dp(if(hasPoster) 240 else 36)})
        stack.cell(hero,-1,if(hasPoster) 182 else 139)
        val tabs=LinearLayout(context)
        listOf("电视直播","电影","剧集").forEachIndexed { i,t ->
            val b=label(t,16,ink).apply {
                val icon=listOf(R.drawable.home_live,R.drawable.home_film,R.drawable.home_series)[i]
                setCompoundDrawablesWithIntrinsicBounds(icon,0,0,0)
                compoundDrawablePadding=dp(12)
                setPadding(dp(18),0,dp(8),0)
                nextFocusUpId=play.id
                if(i==0) {
                    id=View.generateViewId()
                    play.nextFocusDownId=id
                }
            }
            tile(b){go(i+1)}
            tabs.cell(b,0,49,1f)
        }
        stack.addView(tabs)
        fun rail(name:String,s:Source?,items:List<Entry>){
            if(s==null || items.isEmpty())return
            stack.cell(label(name,17,ink),-1,30)
            val row=LinearLayout(context)
            items.take(10).forEach { item ->
                val card=LinearLayout(context).apply {gravity=Gravity.CENTER_VERTICAL;setPadding(dp(8),dp(6),dp(8),dp(6))}
                tile(card){watch(s,item)}
                if(item.poster.isNotBlank()){
                    val image=ImageView(context).apply{scaleType=ImageView.ScaleType.FIT_CENTER}
                    card.addView(image,LinearLayout.LayoutParams(dp(46),dp(if(item.live) 34 else 66)))
                    images.bind(image,s,item.poster)
                }
                val caption=label(item.title,14,ink).apply {maxLines=2;setPadding(dp(8),0,dp(4),0)}
                card.addView(caption)
                row.cell(card,dp(194),if(item.live) 56 else 82)
            }
            stack.addView(HorizontalScrollView(context).apply {isHorizontalScrollBarEnabled=false;addView(row)})
        }
        rail("继续观看",vod,films.drop(1))
        rail("最近直播",src,if(featured?.live==true) live.drop(1) else live)
        rail("收藏频道",src,saved(src,true).filter{it.live})
        rail("收藏影视",vod,saved(vod,true).filterNot{it.live})
        scrollTo(0,0)
        if(focusContent) play.requestFocus()
    }
    fun close()=images.close()
}
