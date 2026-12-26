package tv.flowlight.android

import android.content.Context
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.StateListDrawable
import android.text.TextUtils
import android.view.*
import android.widget.*
import java.util.concurrent.ExecutorService
import java.util.concurrent.Future

internal class VodShelf(context:Context, private val io:ExecutorService,
    private val launch:(Entry)->Unit, private val favorite:(Entry)->Unit,
    private val resume:(Entry)->Long, private val categories:()->Unit,
    private val completed:(Entry)->Boolean, private val playing:()->String?,
    private val starred:(Entry)->Boolean, private val detailLayout:()->Unit) : LinearLayout(context) {
    private val images = PosterLoader()
    private val mint = TvStyle.accent
    private val muted = TvStyle.secondary
    private val panel = TvStyle.surface
    private var src:Source? = null
    private var category:Entry? = null
    private var series = false
    private var titles = emptyList<Entry>()
    private var detail:Entry? = null
    private var seasons = emptyList<List<Entry>>()
    private var season = 0
    private var pos = 0
    private var ticket = 0
    private var job:Future<*>? = null
    private val grid = GridView(context)
    private val hero = LinearLayout(context)
    private val art = ImageView(context)
    private val heading = label(29,Color.WHITE)
    private val description = label(16,Color.rgb(212,226,239))
    private val status = label(14,mint)
    private val body = GridView(context)
    private val kind=label(14,mint)
    private val metadata=label(15,muted)
    private val seasonBar=label(15,mint)
    private val fallback=label(22,TvStyle.primary)
    val inDetail get()=detail!=null
    fun previewSpace(playing:Boolean) {
        status.setPadding(0,0,if(playing) dp(164) else 0,0)
        heading.setPadding(0,0,if(playing) dp(165) else 0,0)
        kind.setPadding(0,0,if(playing) dp(165) else 0,0)
    }
    private var retry = false
    private var pendingFocus = false
    private fun dp(x:Int) = (x*resources.displayMetrics.density).toInt()
    private fun label(size:Int,tint:Int) = TextView(context).apply {
        tvType(size)
        setTextColor(tint)
        gravity=Gravity.CENTER_VERTICAL
        ellipsize=TextUtils.TruncateAt.END
        maxLines=1
    }
    private fun showPosition() {
        if(detail!=null || pos !in titles.indices)return
        val hint=when {
            !grid.hasFocus() -> "右键浏览"
            series -> "确定选集"
            else -> "确定详情 · 长按收藏"
        }
        status.text = (pos+1).toString()+" / "+titles.size+"     $hint     "+titles[pos].title+"   "+titles[pos].meta
    }
    private fun frame() = StateListDrawable().apply {
        fun box(fill:Int,stroke:Int) = GradientDrawable().apply {
            setColor(fill)
            setStroke(dp(3),stroke)
            cornerRadius=dp(8).toFloat()
        }
        addState(intArrayOf(android.R.attr.state_selected),box(TvStyle.active,mint))
        addState(intArrayOf(),box(panel,Color.TRANSPARENT))
    }
    init {
        orientation=VERTICAL
        visibility=GONE
        addView(status,LayoutParams(-1,dp(44)))
        grid.apply {
            setOnFocusChangeListener { _,_ -> showPosition() }
            numColumns=4
            addOnLayoutChangeListener { _,l,_,r,_,oldL,_,oldR,_ ->
                if(r-l != oldR-oldL && r>l) {
                    val columns=((r-l+dp(10))/dp(138)).coerceIn(3,6)
                    if(numColumns!=columns) numColumns=columns
                }
            }
            horizontalSpacing=dp(10)
            verticalSpacing=dp(9)
            selector=ColorDrawable(Color.TRANSPARENT)
            isVerticalScrollBarEnabled=false
            setOnItemClickListener { _,_,i,_ -> viewTitle(i) }
            setOnItemLongClickListener { _,_,i,_ ->
                if(!series) favorite(titles[i]) else viewTitle(i)
                true
            }
            onItemSelectedListener=object:AdapterView.OnItemSelectedListener {
                override fun onNothingSelected(p:AdapterView<*>?) = Unit
                override fun onItemSelected(p:AdapterView<*>?,v:View?,i:Int,id:Long) {
                    if (detail==null && i in titles.indices) {
                        pos=i
                        showPosition()
                    }
                }
            }
        }
        addView(grid,LayoutParams(-1,0,1f))
        hero.setPadding(dp(22),dp(18),dp(18),dp(14))
        hero.gravity=Gravity.CENTER_VERTICAL
        val poster=FrameLayout(context).apply {
            background=GradientDrawable(GradientDrawable.Orientation.TL_BR,intArrayOf(0xff205261.toInt(),TvStyle.surface)).apply { cornerRadius=dp(14).toFloat() }
            clipToOutline=true
            elevation=dp(7).toFloat()
            addView(fallback.apply {
                maxLines=5
                gravity=Gravity.CENTER
                setPadding(dp(14),0,dp(14),0)
            })
            addView(art.apply { scaleType=ImageView.ScaleType.CENTER_CROP })
        }
        val width=dp(260).coerceAtMost(resources.displayMetrics.heightPixels*49/100)
        hero.addView(poster,LayoutParams(width,width*3/2))
        val about=LinearLayout(context).apply {
            orientation=VERTICAL
            setPadding(dp(34),0,0,0)
        }
        heading.maxLines=2
        heading.includeFontPadding=false
        description.setLineSpacing(dp(4).toFloat(),1f)
        description.gravity=Gravity.TOP
        about.addView(kind,LayoutParams(-1,dp(32)))
        about.addView(heading,LayoutParams(-1,-2).apply {topMargin=dp(8)})
        about.addView(metadata,LayoutParams(-1,dp(32)).apply {topMargin=dp(6)})
        about.addView(description,LayoutParams(-1,-2).apply {topMargin=dp(14)})
        about.addView(seasonBar,LayoutParams(-1,dp(38)).apply {topMargin=dp(10)})
        body.selector=ColorDrawable(Color.TRANSPARENT)
        body.horizontalSpacing=dp(12)
        body.verticalSpacing=dp(6)
        body.isVerticalScrollBarEnabled=false
        body.clipToPadding=true
        body.addOnLayoutChangeListener { _,_,t,_,b,_,_,_,_ ->
            val space=b-t
            val spare=if(series && space>=dp(44)) (space+dp(6))%(dp(44)+dp(6)) else 0
            if(body.paddingBottom!=spare) body.setPadding(0,0,0,spare)
        }
        about.addView(body,LayoutParams(-1,0,1f))
        hero.addView(about,LayoutParams(0,-1,1f))
        addView(hero,LayoutParams(-1,0,1f))
        body.setOnItemClickListener { _,_,i,_ ->
            val item=detail ?: return@setOnItemClickListener
            if (!series) {
                if(i==0) launch(item) else { favorite(item); movieChoices(item,1) }
            } else if (retry) viewTitle(pos)
            else seasons.getOrNull(season)?.getOrNull(i)?.let(launch)
        }
        body.setOnItemLongClickListener { _,_,i,_ ->
            val item=if(series) seasons.getOrNull(season)?.getOrNull(i) else detail
            item?.let(favorite)
            if(!series && item!=null) movieChoices(item,i)
            true
        }

    }
    // Retain only the current playback directory, without reopening the stream.
    class Location(val category:Entry, val titles:List<Entry>, val index:Int,
                   val seasons:List<List<Entry>>, val season:Int, val episode:Int, val plot:String)
    fun location():Location? {
        val group=category ?: return null
        if(detail==null || pos !in titles.indices) return null
        return Location(group,titles,pos,seasons,season,body.selectedItemPosition,description.text.toString())
    }
    fun atTop() = if(detail!=null) !series || body.selectedItemPosition==0
        else grid.selectedItemPosition < grid.numColumns
    fun clear() {
        ticket++
        job?.cancel(true)
        images.cancel()
        grid.adapter=null
        body.adapter=null
        titles=emptyList()
        seasons=emptyList()
        src=null
        category=null
        detail=null
        pendingFocus=false
        visibility=GONE
    }
    fun loading(text:String) {
        clear()
        visibility=VISIBLE
        status.visibility=VISIBLE
        status.text=text
        hero.visibility=GONE
        body.visibility=GONE
        grid.visibility=VISIBLE
    }
    fun browse(source:Source, isSeries:Boolean, group:Entry, focus:Boolean=false, saved:Location?=null) {
        if (src === source && category===group && !retry) {
            if(focus) enter()
            return
        }
        loading("正在加载  ·  "+group.title)
        src=source
        category=group
        series=isSeries
        retry=false
        pendingFocus=focus
        val token=ticket
        fun show(data:List<Entry>?) {
                if (token!=ticket) return
                if (data.isNullOrEmpty()) {
                    retry=true
                    status.text=if(data==null) "读取失败 · 确定重试或切换分类" else "暂无内容 · 请选择其他分类"
                    return
                }
                titles=data
                pos=0
                status.text=group.title+"   ·   "+data.size+" 部     → 浏览"
                grid.adapter=object:BaseAdapter() {
                    override fun getCount()=data.size
                    override fun getItem(i:Int)=data[i]
                    override fun getItemId(i:Int)=i.toLong()
                    override fun getView(i:Int,old:View?,p:ViewGroup):View {
                        val card=old as? LinearLayout ?: card()
                        val picture=card.getChildAt(0) as FrameLayout
                        val item=data[i]
                        (picture.getChildAt(0) as TextView).text=item.title
                        images.bind(picture.getChildAt(1) as ImageView,source,item.poster)
                        (card.getChildAt(1) as TextView).text=item.title
                        (card.getChildAt(2) as TextView).text=item.meta.split("·").joinToString(" · ") { part ->
                            val value=part.trim()
                            if(value.startsWith("★")) value.drop(1).trim().toDoubleOrNull()?.let { "★ %.1f".format(it) } ?: value else value
                        }.ifBlank { if(series) "剧集" else "电影" }
                        return card
                    }
                }
                if(saved!=null) { grid.setSelection(saved.index); viewTitle(saved.index,saved) }
                else if(pendingFocus) enter()
        }
        if(saved!=null) show(saved.titles) else job=io.submit {
            val data=runCatching { source.vodItems(isSeries,group) }.getOrNull()
            post { show(data) }
        }
    }
    private fun card() = LinearLayout(context).apply {
        orientation=VERTICAL
        layoutParams=AbsListView.LayoutParams(-1,-2)
        background=frame()
        setPadding(dp(5),dp(5),dp(5),0)
        val picture=object:FrameLayout(context) {
            override fun onMeasure(widthSpec:Int,heightSpec:Int) {
                val w=MeasureSpec.getSize(widthSpec)
                super.onMeasure(widthSpec,MeasureSpec.makeMeasureSpec((w*3+1)/2,MeasureSpec.EXACTLY))
            }
        }
        picture.background=GradientDrawable(GradientDrawable.Orientation.TL_BR,intArrayOf(0xff214157.toInt(),TvStyle.canvas)).apply { cornerRadius=dp(6).toFloat() }
        picture.clipToOutline=true
        picture.addView(label(14,Color.WHITE).apply {
            maxLines=4
            gravity=Gravity.CENTER
            setPadding(dp(6),0,dp(6),0)
        })
        picture.addView(object:ImageView(context) {
            init { scaleType=ScaleType.FIT_CENTER }
            override fun onDraw(canvas:android.graphics.Canvas) {
                if(drawable!=null) canvas.drawColor(TvStyle.canvas)
                super.onDraw(canvas)
            }
        })
        addView(picture,LayoutParams(-1,-2))
        addView(label(14,TvStyle.primary).apply { typeface=TvStyle.medium;maxLines=2 },LayoutParams(-1,dp(40)))
        addView(label(13,muted),LayoutParams(-1,dp(21)))
    }
    fun enter() {
        if (detail!=null) {
            if(series && seasons.isNotEmpty()) {
                val row=body.selectedItemPosition
                changeSeason(season)
                body.setSelection(row.coerceAtLeast(0))
            }
            body.requestFocus();return
        }
        if (titles.isEmpty()) { pendingFocus=true;return }
        pendingFocus=false
        grid.requestFocus()
        grid.setSelection(pos)
    }
    private fun movieChoices(item:Entry,index:Int=0) {
        val ms=resume(item)
        val play=if(ms>0) "▶    继续播放   "+ms/60000+" 分钟" else "▶    播放电影"
        choices(listOf(play,if(starred(item)) "★    已收藏" else "☆    加入收藏"))
        body.setSelection(index)
    }
    private fun choices(labels:List<String>) {
        body.adapter=object:BaseAdapter() {
            override fun getCount()=labels.size
            override fun getItem(i:Int)=labels[i]
            override fun getItemId(i:Int)=i.toLong()
            override fun getView(i:Int,old:View?,p:ViewGroup):View {
                val v=old as? TextView ?: label(16,TvStyle.primary).apply {
                    layoutParams=AbsListView.LayoutParams(-1,dp(if(series) 44 else 52))
                    gravity=if(series) Gravity.CENTER_VERTICAL else Gravity.CENTER
                    setPadding(dp(12),0,dp(8),0)
                    val selected=intArrayOf(android.R.attr.state_selected)
                    setTextColor(android.content.res.ColorStateList(arrayOf(selected,intArrayOf()),intArrayOf(TvStyle.canvas,TvStyle.primary)))
                    background=StateListDrawable().apply {
                        addState(selected,GradientDrawable().apply { setColor(mint); cornerRadius=dp(10).toFloat() })
                        addState(intArrayOf(),GradientDrawable().apply { setColor(panel); cornerRadius=dp(10).toFloat() })
                    }
                }
                v.text=labels[i]
                return v
            }
        }
        body.requestFocus()
        body.setSelection(0)
    }
    private fun viewTitle(i:Int,saved:Location?=null) {
        val source=src ?: return
        val item=titles[i]
        pos=i
        detail=item
        retry=false
        val token=++ticket
        grid.visibility=GONE
        hero.visibility=VISIBLE
        body.visibility=VISIBLE
        status.visibility=GONE
        detailLayout()
        fallback.text=item.title
        heading.text=item.title
        kind.text=(if(series) "剧集" else "电影")+"    /    "+category?.title.orEmpty().substringAfterLast('|').trim()
        metadata.text=item.meta.split("·").joinToString("     ·     ") { part ->
            val value=part.trim()
            value.removePrefix("★").trim().toDoubleOrNull()?.takeIf { value.startsWith("★") }?.let { "★  %.1f".format(it) } ?: value
        }
        metadata.visibility=if(item.meta.isBlank()) GONE else VISIBLE
        description.maxLines=if(series) 3 else 6
        description.text=saved?.plot ?: "正在获取简介…"
        body.setPadding(0,0,0,0)
        body.numColumns=if(series) 1 else 2
        seasonBar.text=if(series) "正在读取选集…" else ""
        seasonBar.layoutParams.height=dp(if(series) 38 else 18)
        images.bind(art,source,item.poster)
        if(series && saved!=null && saved.seasons.isNotEmpty()) {
            seasons=saved.seasons
            changeSeason(saved.season)
            body.setSelection(saved.episode.coerceAtLeast(0))
            return
        }
        if (series) {
            seasons=emptyList()
            status.text="正在读取选集…"
            choices(listOf("正在加载…"))
        } else {
            movieChoices(item)
        }
        job=io.submit {
            if (series) {
                val result=runCatching { source.episodes(item) }.getOrNull()
                post {
                    if(ticket!=token)return@post
                    description.text=result?.first.orEmpty().ifBlank { "暂无剧集简介" }
                    val episodes=result?.second
                    if(episodes.isNullOrEmpty()){
                        retry=true
                        seasonBar.text=if(episodes==null) "读取失败" else "暂无可用剧集"
                        choices(listOf("重新加载"))
                    } else {
                        seasons=episodes.groupBy { it.season }.values.toList()
                        changeSeason(0)
                    }
                }
            } else {
                val text=runCatching { source.summary(item) }.getOrNull().orEmpty()
                post { if(ticket==token) description.text=text.ifBlank { "暂无电影简介" } }
            }
        }
    }
    private fun changeSeason(i:Int) {
        season=i.coerceIn(seasons.indices)
        val eps=seasons[season]
        val number="第 "+eps.first().season+" 季"
        seasonBar.text=(if(seasons.size>1) "‹   $number   ›" else number)+"     "+eps.size+" 集     "+
            (if(seasons.size>1) "左右换季    " else "")+"上下选集    长按收藏"
        val code=Regex("""(?i)^S[0-9]+E[0-9]+(?:[ ._–-]+|$)""")
        choices(eps.mapIndexed { index,episode ->
            val num=episode.episode.takeIf { it>0 } ?: index+1
            val prefix="第 "+num+" 集"
            val raw=episode.title.substringAfter(" · ").removePrefix(prefix).trim()
            val name=raw.removePrefix(detail?.title.orEmpty()).trimStart(' ','-','–',':')
                .replaceFirst(code,"").trim()
            val progress=resume(episode)
            val suffix=when { playing()==episode.url -> "▶  "; completed(episode) -> "已看完    "; progress>0 -> "续播 "+progress/60000+"分    "; else -> "" }
            suffix+prefix+if(name.isEmpty()) "" else "     "+name
        })
    }
    fun arrow(key:Int):Boolean {
        if(!hasFocus())return false
        val left=key==KeyEvent.KEYCODE_DPAD_LEFT
        if(detail!=null) {
            if(!series) return false
            val next=season+if(left) -1 else 1
            if(next in seasons.indices) changeSeason(next)
            return true
        }
        if(left && grid.selectedItemPosition%grid.numColumns==0) {categories();return true}
        return false
    }
    fun back():Boolean {
        if(detail!=null) {
            ++ticket
            job?.cancel(true)
            detail=null
            retry=false
            hero.visibility=GONE
            body.visibility=GONE
            grid.visibility=VISIBLE
            status.visibility=VISIBLE
            detailLayout()
            showPosition()
            enter()
            return true
        }
        if(grid.hasFocus()){categories();return true}
        pendingFocus=false
        return false
    }
    fun close(){clear();images.close()}
}
