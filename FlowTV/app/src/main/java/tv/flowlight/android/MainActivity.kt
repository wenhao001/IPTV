package tv.flowlight.android

import org.json.JSONObject
import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.text.InputType
import android.text.TextUtils
import android.view.*
import android.widget.*
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.ui.PlayerView
import java.util.concurrent.Executors
import java.util.concurrent.Future

class MainActivity : Activity() {
    private val navy = TvStyle.canvas
    private val panel = TvStyle.surface
    private val mint = TvStyle.accent
    private val muted = TvStyle.secondary
    private lateinit var root: FrameLayout
    private lateinit var layout: LinearLayout
    private lateinit var nav: LinearLayout
    private lateinit var column: LinearLayout
    private lateinit var preview: LinearLayout
    private lateinit var screen: FrameLayout
    private lateinit var video: PlayerView
    private lateinit var caption: TextView
    private lateinit var title: TextView
    private lateinit var hint: TextView
    private lateinit var sourceTitle: TextView
    private lateinit var list: ListView
    private val dates by lazy { SourceDates(applicationContext) {
        reconcileDates()
    } }
    private var menuSources = emptyList<Source>()
    private fun available() = sources.filterNot(dates::expired)
    private fun selectAvailable() {
        if (dates.expired(active) || active == null) activate(available().firstOrNull())
    }
    private fun reconcileDates() {
        if (isDestroyed || isFinishing) return
        // A running stream is left alone. Its catalog is inaccessible until renewal.
        if (!full && (dates.expired(active) || active == null && available().isNotEmpty())) {
            selectAvailable()
            if (page != 6) open(page)
            else sourceTitle.text = active?.label ?: "暂无可用片源"
        }
        if (!full && page in 2..3 && dates.expired(vodSource)) open(page)
        if (page == 6) list.invalidateViews()
        if (full && drawer.visibility == View.VISIBLE) {
            if (level == Level.SOURCES) {
                val focused = menuSources.getOrNull(drawer.focusIndex)?.key
                if (menuSources != available()) sourceMenu(focused)
                else drawer.refreshDates()
            } else if (dates.expired(browsing)) sourceMenu()
        }
    }
    private val expiryTick = object : Runnable {
        override fun run() {
            dates.checkIfDue(active)
            reconcileDates()
            root.postDelayed(this,30000L)
        }
    }
    private fun expiryLine(src: Source?) = src?.takeIf { it.xtream }?.let { dates.line(it) }

    private lateinit var vault: Vault
    private val prefs by lazy { getSharedPreferences("tv_preferences", 0) }
    private val io = Executors.newFixedThreadPool(2)
    private var request: Future<*>? = null
    private var revision = 0
    private var sources = emptyList<Source>()
    private var active: Source? = null
    private var locked = false
    private var page = 0
    private var parentList: List<Entry> = emptyList()
    private var group: String? = null
    private lateinit var shelf: VodShelf
    private var vodSource: Source? = null
    private fun chooseVod() {
        val options = available().filter { it.xtream }
        if (options.isEmpty()) { open(6); return }
        val current = vodSource?.key
        AlertDialog.Builder(this).setTitle("选择点播片源")
            .setSingleChoiceItems(options.map { it.label }.toTypedArray(), options.indexOfFirst { it.key==current }) { dialog,i ->
                dialog.dismiss()
                val chosen = options[i]
                if (!dates.expired(chosen)) {
                    prefs.edit().putString("vodOwner",chosen.key).apply()
                    open(page)
                }
            }.setNegativeButton("取消",null).show()
    }
    private var vodGroups = emptyList<Entry>()
    private val loadGroup = Runnable { if (side.hasFocus()) selectCategory(false) }

    private var vodTree:GroupTree?=null
    private var vodNodes=emptyList<GroupTree.Node>()
    private var byPath=emptyMap<String,Entry>()
    private var vodFocus:GroupTree.Node?=null
    private val switchVod=GroupTree.Node("切换点播片源",null,"")
    private fun renderCategories(node:GroupTree.Node) {
        val tree=vodTree ?: return
        val src=vodSource ?: return
        vodFocus=node
        val nodes=tree.visible().toMutableList().apply { add(1,switchVod) }
        vodNodes=nodes
        fun path(n:GroupTree.Node)=if(n.raw=="") vodGroups.last().title else n.path
        val marked=origin?.takeIf { it.page==page && src.key==currentOwner }?.location
            ?.let { nodes.indexOf(tree.leaf(it.category.meta)) } ?: -1
        side.show(nodes.map {
            when {
                it===switchVod -> "⇄  "+it.name
                it.raw=="" -> path(it)
                else -> tree.label(it)
            }
        },menus[page]+"分组",path(node),"← 上级    → 进入",marked,nodes.indexOf(node),
            onFocus={ index ->
                val focused=nodes[index]
                vodFocus=focused
                side.path(path(focused))
                side.removeCallbacks(loadGroup)
                if(side.hasFocus() && !full && focused.raw!=null) side.postDelayed(loadGroup,260)
            }) { selectCategory(true,index=it) }
    }
    private fun categoryUp():Boolean {
        val node=vodNodes.getOrNull(side.focusIndex) ?: return false
        val parent=vodTree?.up(node) ?: return false
        side.removeCallbacks(loadGroup)
        renderCategories(parent)
        return true
    }
    private fun selectCategory(enter:Boolean,right:Boolean=false,index:Int=side.focusIndex) {
        side.removeCallbacks(loadGroup)
        val src=vodSource ?: return
        val tree=vodTree ?: return
        val node=vodNodes.getOrNull(index) ?: return
        if(full || page !in 2..3 || dates.expired(src)) return
        if(node===switchVod) { if(enter) chooseVod(); return }
        if(node===tree.refresh) { if(enter) open(page); return }
        if(node.raw==null) {
            if(enter) renderCategories(tree.enter(node,right))
            return
        }
        val selected=byPath[node.raw] ?: return
        sourceTitle.text=src.label+"   /   "+pathForCategory(node,selected)
        shelf.browse(src,page==3,selected,enter)
    }
    private fun pathForCategory(node:GroupTree.Node,item:Entry)=if(item.meta.isEmpty()) item.title else node.path
    private fun installCategories(src:Source,groups:List<Entry>,saved:VodShelf.Location?=null) {
        vodSource=src
        vodGroups=groups
        vodLayout(true)
        byPath=groups.associateBy { it.meta }
        val tree=GroupTree(byPath.keys.filter { it.isNotEmpty() }.associateWith { 1 },
            groupDelimiter(src),expansions.getOrPut(src.key+"#"+page){mutableSetOf()},true)
        vodTree=tree
        val selected=saved?.category ?: groups.first()
        val node=tree.reveal(selected.meta)
        val keepMenu=nav.hasFocus() && saved==null
        val keepPreview=screen.hasFocus()
        renderCategories(node)
        if(!keepMenu) nav.visibility=View.GONE
        if(!keepMenu && !keepPreview && saved==null) side.focusList()
        column.visibility=View.GONE
        sourceTitle.text=src.label+"   /   "+pathForCategory(node,selected)
        shelf.browse(src,page==3,selected,saved=saved)
    }

    private fun vodLayout(enabled:Boolean) {
        val small = enabled && !full
        val detail=small && shelf.inDetail
        val pip=small && engine!=null
        if(small && vodTree!=null) {
            side.visibility=if(detail) View.GONE else View.VISIBLE
            sourceTitle.visibility=if(detail) View.GONE else View.VISIBLE
        }
        shelf.previewSpace(pip)
        sourceTitle.setPadding(dp(12),0,dp(if(pip && !detail) 170 else 8),0)
        shelf.layoutParams=if(pip && layout.height>0) LinearLayout.LayoutParams(-1,layout.height-layout.paddingTop-layout.paddingBottom-dp(if(detail) 0 else 52)).apply { topMargin=-dp(if(detail) 90 else 38) }
            else LinearLayout.LayoutParams(-1,0,1f).apply { topMargin=if(pip) -dp(if(detail) 90 else 38) else 0 }
        screen.getChildAt(0).visibility=if(engine==null) View.VISIBLE else View.GONE
        shelf.visibility = if (small) View.VISIBLE else View.GONE
        screen.visibility = if (small && engine == null) View.GONE else View.VISIBLE
        screen.layoutParams = if(pip) LinearLayout.LayoutParams(dp(160),dp(90)).apply { gravity=Gravity.END; if(!detail) topMargin=-dp(52) } else LinearLayout.LayoutParams(-1,if(small) dp(88) else 0,if(small) 0f else 1f)
        column.layoutParams = LinearLayout.LayoutParams(0,-1,if(small) 25f else 31f)
        preview.layoutParams = LinearLayout.LayoutParams(0,-1,if(small) 75f else 69f)
        caption.visibility = if (small || full) View.GONE else View.VISIBLE
        caption.gravity=Gravity.CENTER_VERTICAL
        caption.layoutParams = LinearLayout.LayoutParams(-1,dp(if(small) 28 else 46))
        preview.getChildAt(3).visibility = if (small || full) View.GONE else View.VISIBLE
    }

    private fun vodPage(src:Source, series:Boolean) {
        vodSource=src
        dates.checkIfDue(src)
        sourceTitle.text=(if(series) "剧集" else "电影")+"    /    "+src.label
        shelf.loading("正在加载分类…")
        vodLayout(true)
        fetch({ src.vodGroups(series) }) { groups ->
            installCategories(src,groups)
        }
    }
    private lateinit var drawer: ChannelDrawer
    private var liveRows = emptyList<IndexedValue<Entry>>()
    private var playingRow = -1
    private var full = false
    private var current: Entry? = null
    private var currentOwner = ""
    private var engine: ExoPlayer? = null
    private var session = 0
    private var firstFrame = false
    private lateinit var dashboard: Dashboard
    private val followMenu = Runnable {
        val target = buttons.indexOfFirst { it.hasFocus() }
        if (!full && target >= 0 && target != page && !isDestroyed) open(target, stayOnMenu=true)
    }
    private fun enterSection(index:Int) {
        root.removeCallbacks(followMenu)
        if (index != page) { open(index); return }
        when {
            page == 0 -> dashboard.enter()
            sidePanel != null || vodTree!=null -> { nav.visibility=View.GONE; side.focusList() }
            else -> list.requestFocus()
        }
    }
    private fun returnToMenu() {
        nav.visibility=View.VISIBLE
        buttons[page].requestFocus()
    }
    private fun home(focusContent:Boolean=true) {
        column.visibility=View.GONE
        sourceTitle.visibility=View.GONE
        preview.getChildAt(3).visibility=View.GONE
        caption.visibility=View.GONE
        screen.visibility=if(engine==null) View.GONE else View.VISIBLE
        screen.layoutParams=LinearLayout.LayoutParams(dp(128),dp(72)).apply {gravity=Gravity.END}
        dashboard.layoutParams=LinearLayout.LayoutParams(-1,if(engine==null) 0 else layout.height.coerceAtLeast(resources.displayMetrics.heightPixels)-dp(28),if(engine==null) 1f else 0f).apply {
            topMargin=if(engine==null) 0 else -dp(72)
        }
        dashboard.hasPreview=engine!=null
        val owner=available().firstOrNull { it.xtream && it.key==prefs.getString("vodOwner",null) } ?: active?.takeIf { it.xtream }
        dashboard.render(active,owner,vault,focusContent,{ target ->
            if(target==8) {
                open(6)
                if(!locked) AlertDialog.Builder(this).setTitle("添加播放列表").setItems(arrayOf("局域网网页管理","Xtream","M3U")) { _,i -> if(i==0) webImport() else importDialog(i==2) }.show()
            } else open(target)
        },{ source,item ->
            if (!dates.expired(source)) {
                if(item.live) {
                    open(5)
                    val row=liveRows.firstOrNull { it.value.url==item.url }?.index ?: -1
                    play(item,row,source)
                } else play(item,src=source)
            }
        })
    }
    private val menus = listOf("仪表盘", "直播", "电影", "剧集", "收藏", "历史", "片源", "设置")
    private val buttons = ArrayList<TextView>()
    private val presets = listOf("快速换台", "均衡", "稳定")
    private fun dp(n: Int) = (n * resources.displayMetrics.density).toInt()
    private fun box(color: Int, radius: Int = 10) = GradientDrawable().apply {
        setColor(color)
        cornerRadius = dp(radius).toFloat()
    }
    private fun text(s: String, size: Int, color: Int = Color.WHITE) = TextView(this).apply {
        text = s
        tvType(size)
        setTextColor(color)
        gravity = Gravity.CENTER_VERTICAL
    }
    private fun line(s: String, size: Int) = text(s, size).apply {
        isSingleLine = true
        ellipsize = TextUtils.TruncateAt.END
        setPadding(dp(12), 0, dp(8), 0)
    }
    private fun stack() = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
    private fun LinearLayout.add(v: View, w: Int, h: Int, weight: Float = 0f) {
        addView(v, LinearLayout.LayoutParams(w, h, weight))
    }
    private fun notifyUser(message: String) = Toast.makeText(this, message, Toast.LENGTH_LONG).show()

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        vault = Vault(this)
        sources = try { vault.load() } catch (_: Exception) {
            locked = true
            notifyUser("片源暂时无法解密，已保留原数据")
            emptyList()
        }
        val usable = available()
        active = usable.find { it.key == prefs.getString("active", "") } ?: usable.firstOrNull()
        root = FrameLayout(this)
        root.background = GradientDrawable(GradientDrawable.Orientation.TL_BR, intArrayOf(navy, Color.rgb(13, 31, 48)))
        setContentView(root)
        layout = LinearLayout(this).apply { setPadding(dp(20), dp(14), dp(20), dp(14)) }
        root.addView(layout)
        nav = stack()
        layout.add(nav, dp(116), -1)
        nav.add(line("流光 TV", 19).apply { setTextColor(mint) }, -1, dp(52))
        val icons=intArrayOf(R.drawable.home_dash,R.drawable.home_live,R.drawable.home_film,R.drawable.home_series,
            R.drawable.home_heart,R.drawable.home_history,R.drawable.home_sources,R.drawable.home_settings)
        menus.forEachIndexed { index, name ->
            val item = line(name, 16).apply {
                val icon=getDrawable(icons[index])!!.mutate()
                icon.setBounds(0,0,dp(18),dp(18))
                setCompoundDrawablesRelative(icon,null,null,null)
                compoundDrawablePadding=dp(9)
                isFocusable = true
                isClickable = true
                id = View.generateViewId()
                setOnFocusChangeListener { _, focused ->
                    styleMenu()
                    root.removeCallbacks(followMenu)
                    if(focused && index!=page) root.postDelayed(followMenu,180)
                }
                setOnClickListener { enterSection(index) }
            }
            buttons.add(item)
            nav.addView(item,LinearLayout.LayoutParams(-1,0,1f).apply {setMargins(0,dp(if(index==4 || index==6) 8 else 2),dp(6),dp(2))})
        }
        side = ChannelDrawer(this, true) {}
        layout.add(side, (resources.displayMetrics.widthPixels * .218f).toInt(), -1)
        column = stack().apply { setPadding(dp(10), 0, dp(12), 0) }
        layout.add(column, 0, -1, 31f)
        title = line("", 20)
        column.add(title, -1, dp(52))
        list = ListView(this).apply {
            id = View.generateViewId()
            divider = null
            dividerHeight = dp(4)
            selector = box(mint)
            isVerticalScrollBarEnabled = false
            setOnFocusChangeListener { _, _ -> invalidateViews() }
            setOnItemSelectedListener(object : AdapterView.OnItemSelectedListener {
                override fun onItemSelected(p: AdapterView<*>?, v: View?, i: Int, id: Long) {
                    paintRows()
                    explain(i)
                    showGuide(i)

                }
                override fun onNothingSelected(p: AdapterView<*>?) = Unit
            })
        }
        column.add(list, -1, 0, 1f)
        hint = text("", 13, muted)
        column.add(hint, -1, dp(40))
        preview = stack()
        layout.add(preview, 0, -1, 69f)
        sourceTitle = line("", 14).apply { setTextColor(muted) }
        preview.add(sourceTitle, -1, dp(52))
        screen = FrameLayout(this).apply { background = box(Color.rgb(5, 13, 25)) }
        preview.add(screen, -1, 0, 1f)
        screen.addView(text("▶\n\n选择节目后按确认播放", 17, muted).apply { gravity = Gravity.CENTER })
        video = PlayerView(this).apply {
            useController = false
            isFocusable = false
            visibility = View.GONE
            keepScreenOn = true
        }
        screen.addView(video)
        prompt=line("",14).apply {
            visibility=View.GONE
            background=box(mint,6)
            setTextColor(navy)
        }
        screen.addView(prompt,FrameLayout.LayoutParams(-2,dp(32),Gravity.TOP or Gravity.END).apply {
            setMargins(dp(8),dp(8),dp(8),dp(8))
        })
        screen.setOnFocusChangeListener { _,focused ->
            screen.foreground=if(focused) box(Color.TRANSPARENT,4).apply { setStroke(dp(3),mint) } else null
            prompt.visibility=if(focused) View.VISIBLE else View.GONE
            if(focused) {
                root.removeCallbacks(followMenu)
                side.removeCallbacks(loadGroup)
                prompt.text=if(canExpand() || currentOwner.isEmpty()) "确定全屏" else "确定返回"+menus[origin!!.page]
            }
        }
        screen.setOnClickListener { if(engine!=null && !full) selectPreview() }
        screen.isFocusable=false
        caption = text("", 15, mint).apply { maxLines = 2; ellipsize = TextUtils.TruncateAt.END }
        preview.add(caption, -1, dp(46))
        preview.add(text("方向键浏览    确认播放 / 全屏    返回上一级", 12, muted), -1, dp(38))
        guide = GuideView(this).apply { visibility = View.GONE }
        preview.add(guide, -1, dp(148))
        shelf=VodShelf(this,io,
            { item -> vodSource?.let { play(item,src=it) } },
            { item -> notifyUser(if (vault.toggle(vodSource?.key.orEmpty(),item)) "已收藏" else "已取消收藏") },
            { item -> vault.position(vodSource?.key.orEmpty(),item) },
            { side.focusList() },
            { item -> vault.completed(vodSource?.key.orEmpty(),item) },
            { current?.url },
            { item -> vault.saved(vodSource?.key.orEmpty(),true).any { it.url==item.url } },
            { vodLayout(true) })
        preview.add(shelf,-1,0,1f)
        dashboard = Dashboard(this)
        preview.add(dashboard,-1,0,1f)
        artwork=ImageView(this).apply { scaleType=ImageView.ScaleType.FIT_CENTER; visibility=View.GONE }
        preview.add(artwork,-1,0,1f)
        drawer = ChannelDrawer(this) { browserTicket++; overlayPanel = null; catalogItems = emptyList(); browsing = null }
        root.addView(drawer, FrameLayout.LayoutParams(
            (resources.displayMetrics.widthPixels * 0.31f).toInt(), -1, Gravity.LEFT))
        open(0)
        manager.start()
        if(prefs.getBoolean("lanEnabled",true)) startLan()
        if (!locked && applicationInfo.flags and android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE != 0 &&
            java.io.File(cacheDir, "desktop-sources.pipe").exists()) {
            locked = true
            val prior = sources
            io.execute {
                val merged = importDesktopSources(cacheDir, vault, prior)
                runOnUiThread {
                    if (isDestroyed) return@runOnUiThread
                    locked = false
                    sources = merged
                    if (active == null) selectAvailable()
                    sourceTitle.text = active?.label ?: if (sources.isEmpty()) "尚未添加片源" else "暂无可用片源"
                    if (page == 6 || (active != null && prior.isEmpty() && page in 1..3)) open(page)
                    if (merged.size > prior.size) notifyUser("已从电脑添加 " + (merged.size - prior.size) + " 个片源")
                }
            }
        }
    }

    private var restoreTicket = 0
    private var startedOnce = false
    private var resumeOnReturn = false
    private fun restoreLive() {
        if (locked || !prefs.getBoolean("autoLive",true)) return
        val src = sources.find { it.key == prefs.getString("lastLiveSource",null) }
            ?: if (!prefs.contains("lastLiveSource")) active else null
        if (src == null || dates.expired(src)) return
        dates.checkIfDue(src)
        val ticket = ++restoreTicket
        catalogIo.execute {
            val last = runCatching { vault.lastLive(src.key) }.getOrNull() ?: return@execute
            val snapshot = catalogs.read(src)
            val all = snapshot?.items.orEmpty()
            val stored = prefs.getString("lastLiveGroup",null) ?: prefs.getString(src.key+".group",null)
            val match = all.firstOrNull { it.url == last.url && it.group == stored }
                ?: all.firstOrNull { it.url == last.url }
            val item = match ?: last
            if (!src.http && item.url.startsWith("http:",true)) return@execute
            runOnUiThread {
                if (isDestroyed || isFinishing || ticket != restoreTicket || engine != null || dates.expired(src) || src !in sources) return@runOnUiThread
                activate(src)
                dashboard.visibility=View.GONE
                column.visibility=View.VISIBLE
                sourceTitle.visibility=View.VISIBLE
                vodLayout(false)
                page = 1
                styleMenu()
                val chosen = if (stored == "") "" else item.group
                val available = if (match == null) listOf(item) else all
                val position = if (chosen.isEmpty()) available.indexOf(item)
                    else available.asSequence().filter { it.group == chosen }.indexOf(item)
                installTree(src,available,chosen,position=position)
                play(item,position)
            }
        }
    }

    private lateinit var guide: GuideView
    private var guideItems = emptyList<Entry>()
    private fun showGuide(position:Int = list.selectedItemPosition) {
        val src = active
        if (page != 1 || full || guideItems.isEmpty() || src == null || sidePanel == null) {
            guide.visibility = View.GONE
            guide.clear()
            return
        }
        guide.visibility = View.VISIBLE
        guide.bind(src,guideItems,position)
    }

    private fun styleMenu() {
        buttons.forEachIndexed { index, item ->
            item.isSelected = index == page
            item.background = box(if (item.hasFocus()) mint else if (index == page) TvStyle.active else Color.TRANSPARENT)
            item.setTextColor(if (item.hasFocus()) navy else if (index == page) mint else TvStyle.secondary)
            item.compoundDrawablesRelative[0]?.setTint(item.currentTextColor)
        }
    }
    private fun paintRows() {
        for (i in 0 until list.childCount) {
            val row = list.getChildAt(i) as? TextView ?: continue
            val focused = list.hasFocus() && i + list.firstVisiblePosition == list.selectedItemPosition
            row.background = box(if (focused) mint else panel)
            row.setTextColor(if (focused) navy else Color.WHITE)
        }
    }
    private fun rows(labels: List<String>, position: Int = 0, subtitle: ((Int) -> String?)? = null, action: (Int) -> Unit) {
        liveRows = emptyList()
        val focus = !screen.hasFocus() && !side.hasFocus() && (list.hasFocus() || !nav.hasFocus())
        list.nextFocusLeftId = buttons[page].id
        buttons.forEach { it.nextFocusRightId = list.id }
        list.onItemLongClickListener = null
        list.isLongClickable = false
        list.adapter = object : BaseAdapter() {
            override fun getCount() = labels.size
            override fun getItem(i: Int) = labels[i]
            override fun getItemId(i: Int) = i.toLong()
            override fun getView(i: Int, old: View?, parent: ViewGroup): View {
                val row = old as? TextView ?: line("", 15).apply {
                    layoutParams = AbsListView.LayoutParams(-1, dp(44))
                }
                val extra = subtitle?.invoke(i)
                row.layoutParams.height = dp(if (extra == null) 44 else 54)
                if (extra == null) row.text = labels[i]
                else row.sourceLine(labels[i],extra,parent.width-dp(25))
                val selected = list.hasFocus() && i == list.selectedItemPosition
                row.background = box(if (selected) mint else panel)
                row.setTextColor(if (selected) navy else Color.WHITE)
                return row
            }
        }
        list.setOnItemClickListener { _, _, index, _ -> action(index) }
        if (focus && !full) list.requestFocus()
        list.setSelection(position.coerceIn(0, maxOf(0, labels.lastIndex)))
        list.post { paintRows() }
    }

    private fun open(index: Int, stayOnMenu:Boolean=false, restore:PlaybackMenu?=null) {
        artwork.visibility=View.GONE
        savedItems=emptyList()
        restored=false
        root.removeCallbacks(followMenu)
        selectAvailable()
        dates.checkIfDue(active)
        revision++
        request?.cancel(true)
        side.removeCallbacks(loadGroup)
        vodSource=null
        vodGroups=emptyList()
        vodNodes=emptyList()
        vodFocus=null
        vodTree=null
        byPath=emptyMap()
        shelf.clear()
        vodLayout(false)
        dashboard.visibility=View.GONE
        column.visibility=View.VISIBLE
        sourceTitle.visibility=View.VISIBLE
        page = index
        updateWebPanel()
        guideItems = emptyList()
        showGuide()
        side.hide()
        sidePanel = null
        nav.visibility = View.VISIBLE
        parentList = emptyList()
        group = null
        title.text = menus[index]
        hint.text = ""
        sourceTitle.text = active?.label ?: if (sources.isEmpty()) "尚未添加片源" else "暂无可用片源"
        styleMenu()
        buttons[page].requestFocus()
        if(restore!=null) {
            when(index) {
                1 -> {
                    installTree(active!!,restore.items,restore.group,position=restore.row)
                    nav.visibility=View.GONE
                    playingRow=restore.row
                }
                2,3 -> installCategories(available().first { it.key==currentOwner },restore.items,restore.location)
                else -> {
                    savedList(index==4)
                    val row=vault.saved(currentOwner,index==4).indexOfFirst { it.url==current?.url }
                    if(row>=0) list.setSelection(row)
                }
            }
            utilityLayout()
            return
        }
        when (index) {
            0 -> home(!stayOnMenu)
            in 1..3 -> {
                val src = if (index==1) active else available().firstOrNull {
                    it.xtream && it.key==prefs.getString("vodOwner",null)
                } ?: active?.takeIf { it.xtream }
                if (src == null) {
                    if (index!=1 && available().any { it.xtream }) {
                        hint.text="选择点播账号，不改变直播源"
                        rows(listOf("选择点播片源")) { chooseVod() }
                    } else {
                        hint.text = if (index==1) "请前往片源管理查看账号" else "电影与剧集需要 Xtream 片源"
                        rows(listOf("前往片源管理")) { open(6) }
                    }
                } else if (index == 1) livePage(src) else vodPage(src,index==3)
            }
            4, 5 -> savedList(index == 4)
            6 -> manage()
            7 -> {
                val mode = prefs.getInt("buffer", 1)
                hint.text = "缓冲设置在下次播放时生效"
                val options=listOf("缓冲模式  ·  " + presets[mode], "解码  ·  系统自动选择", "旧版媒体库", "停止当前播放", "流光 TV 0.8.1", "本地换台测试", "启动自动播放上次直播  ·  " + if (prefs.getBoolean("autoLive",true)) "开" else "关","本地播放测试  ·  720p")
                val sections=listOf("播放","播放","播放","启动","兼容","关于","维护","维护")
                rows(settingsOrder.mapIndexed { i,k -> sections[i]+"    /    "+options[k] }) {
                    when (settingsOrder[it]) {
                        0 -> {
                            prefs.edit().putInt("buffer", (mode + 1) % presets.size).apply()
                            open(7)
                        }
                        1 -> notifyUser("由系统和 Media3 根据格式及设备选择解码器")
                        2 -> {
                            stop()
                            startActivity(Intent(this, LegacyActivity::class.java))
                        }
                        3 -> { stop();utilityLayout() }
                        4 -> notifyUser("流光 TV 0.8.1 · Android TV 测试版")
                        7 -> play(Entry("流光 TV  ·  本地测试","asset:///test.webm"))
                        6 -> {
                            prefs.edit().putBoolean("autoLive", !prefs.getBoolean("autoLive",true)).apply()
                            open(7)
                            list.setSelection(settingsOrder.indexOf(6))
                        }
                        5 -> {
                            title.text = "本地换台测试"
                            display(List(15) { n ->
                                Entry("测试频道 " + (n+1), "asset:///test.webm?channel=" + n, live = true)
                            })
                        }
                    }
                }
            }
        }
        utilityLayout()
        if (!stayOnMenu && index!=0 && list.count > 0 && !full) list.requestFocus()
    }

    private fun fetch(load: () -> List<Entry>, done: (List<Entry>) -> Unit) {
        val ticket = ++revision
        request?.cancel(true)
        hint.text = "正在读取目录，可切换栏目"
        rows(listOf("返回")) { back() }
        request = io.submit {
            val result = runCatching { load() }
            runOnUiThread {
                if (ticket != revision || isDestroyed) return@runOnUiThread
                val items = result.getOrNull()
                if (items.isNullOrEmpty()) {
                    hint.text = if (items == null) "读取失败，请检查网络、账号或协议" else "该目录暂无节目"
                    rows(listOf("重新加载", "切换片源")) { if (it == 0) fetch(load, done) else chooseVod() }
                } else {
                    hint.text = ""
                    done(items)
                }
            }
        }
    }

    private enum class Level { SOURCES, GROUPS, CHANNELS }
    private var level = Level.CHANNELS
    private var browsing: Source? = null
    private var catalogItems = emptyList<Entry>()
    private var browsingGroup = ""
    private var browserTicket = 0
    private val catalogs by lazy { LiveCatalog(applicationContext, vault) }
    private val catalogIo = Executors.newSingleThreadExecutor()
    private val summaries = mutableMapOf<String, String>()
    private var catalogJob: Future<*>? = null

    private fun loadLive(src: Source, force: Boolean, valid: () -> Boolean,
                         ready: (List<Entry>?, String) -> Unit) {
        catalogJob?.cancel(true)
        catalogJob = catalogIo.submit {
            fun send(data: LiveCatalog.Snapshot?, note: String) {
                runOnUiThread { if (!isDestroyed && valid()) {
                    summaries[src.key] = if (data == null) "读取失败" else data.items.size.toString() + " 频道"
                    ready(data?.items, note)
                } }
            }
            val cached = catalogs.read(src)
            if (Thread.currentThread().isInterrupted) return@submit
            if (cached != null && !force) {
                send(cached, if (cached.expired) "本地目录 · 后台更新中" else "本地目录")
                if (!cached.expired) return@submit
            }
            val fresh = runCatching { catalogs.refresh(src) }.getOrNull()
            if (Thread.currentThread().isInterrupted) return@submit
            send(fresh ?: cached, when {
                fresh != null -> "已更新"
                cached != null -> "更新失败 · 使用本地目录"
                else -> "读取失败"
            })
        }
    }

    private fun livePage(src: Source, force: Boolean = false) {
        val ticket = ++revision
        val prior = group ?: prefs.getString(src.key+".group","")
        side.hide()
        sidePanel = null
        guideItems = emptyList()
        showGuide()
        group = null
        nav.visibility = View.VISIBLE
        hint.text = "正在读取直播目录"
        rows(listOf("返回")) { open(0) }
        loadLive(src, force, { ticket == revision && page == 1 && !full }) { items, note ->
            hint.text = note
            if (items == null) rows(listOf("重新加载", "切换片源")) { if (it == 0) livePage(src,true) else open(6) }
            else if (sidePanel == null || side.hasFocus() && side.focusIndex == 0) {
                installTree(src,items,prior,note)
            } else hint.text = note + " · 重新进入直播查看"
        }
    }

    private fun sourceMenu(focusKey:String? = browsing?.key) {
        overlayPanel = null
        browserTicket++
        level = Level.SOURCES
        sources.filter(dates::expired).forEach(dates::checkIfDue)
        val choices = available()
        menuSources = choices
        val selected = choices.indexOfFirst { it.key == focusKey }
        val playing = choices.indexOfFirst { it.key == currentOwner }
        if (choices.isEmpty()) {
            drawer.hide()
            notifyUser("暂无可用片源，请前往片源管理")
            return
        }
        drawer.show(choices.map {
            val kind = if (it.xtream) "Xtream" else "M3U"
            val label = if (it.label.startsWith(kind)) it.label else it.label + "  ·  " + kind
            label + (summaries[it.key]?.let { count -> "  ·  " + count } ?: "")
        },
            "播放源", "直播  /  选择账号", "确定或 → 浏览分组     返回关闭", playing, selected,
            subtitle = { expiryLine(choices.getOrNull(it)) }) { i ->
            val src = choices[i]
            if (dates.expired(src)) { sourceMenu(); return@show }
            if (src.key == active?.key && page == 1 && parentList.isNotEmpty()) {
                browsing = src
                catalogItems = parentList
                browsingGroup = group.orEmpty()
                groupMenu()
            } else browse(src)
        }
    }

    private fun browse(src: Source, force: Boolean = false) {
        overlayPanel = null
        val ticket = ++browserTicket
        browsing = src
        level = Level.GROUPS
        browsingGroup = prefs.getString(src.key+".group","").orEmpty()
        drawer.show(listOf("正在读取目录…"), "直播分组", src.label, "← 片源     返回关闭", loading = true) {}
        loadLive(src, force, { ticket == browserTicket && full && level == Level.GROUPS }) { items, note ->
            if (items == null) {
                drawer.show(listOf("读取失败 · 确定重试"), "直播分组", src.label, "← 片源     返回关闭") { browse(src,true) }
            } else {
                catalogItems = items
                groupMenu(note)
            }
        }
    }

    private val expansions = mutableMapOf<String, MutableSet<String>>()
    private lateinit var side: ChannelDrawer
    private var sidePanel: TreePanel? = null
    private var overlayPanel: TreePanel? = null

    private fun groupDelimiter(src: Source) =
        prefs.getString(src.key+".delimiter", if (src.xtream) "auto" else "").orEmpty()

    private inner class TreePanel(val src: Source, val items: List<Entry>, val overlay: Boolean) {
        val tree = GroupTree(items.groupingBy { it.group }.eachCount(), groupDelimiter(src),
            expansions.getOrPut(src.key) { mutableSetOf() })
        val view = if (overlay) drawer else side
        private var nodes = emptyList<GroupTree.Node>()
        private var note = ""
        fun show(raw: String?, status: String = "") {
            note = status
            render(tree.reveal(raw))
        }
        private fun render(node: GroupTree.Node) {
            nodes = tree.visible()
            val playing = if (src.key == currentOwner && current?.live == true)
                nodes.indexOf(tree.leaf(current?.group)) else -1
            fun path(n: GroupTree.Node) = if (n.raw == "" && note.isNotBlank()) note else n.path
            view.show(nodes.map(tree::label), "直播分组", path(node),
                if (overlay) "← 上级    → 进入    确定展开" else "← 上级    → 进入",
                playing, nodes.indexOf(node), onFocus = { index ->
                    val focused = nodes[index]
                    view.path(path(focused))
                    if (!overlay && side.hasFocus() && !full && focused.raw != null && group != focused.raw) {
                        group = focused.raw
                        entries()
                    }
                }) { select(it, false) }
        }
        fun right() = select(view.focusIndex, true)
        fun up(): Boolean {
            val node = nodes.getOrNull(view.focusIndex) ?: return false
            val next = tree.up(node) ?: return false
            render(next)
            return true
        }
        private fun select(index:Int, right:Boolean) {
            val node = nodes.getOrNull(index) ?: return
            val raw = node.raw
            when {
                node === tree.refresh -> if (overlay) browse(src,true) else livePage(src,true)
                raw == null -> render(tree.enter(node,right))
                overlay -> {
                    browsingGroup = raw
                    channelMenu(if (raw.isEmpty()) items else items.filter { it.group == raw },src)
                }
                else -> {
                    if (group != raw) { group = raw; entries() }
                    list.requestFocus()
                }
            }
        }
    }

    private fun installTree(src: Source, items: List<Entry>, raw: String?, note: String = "", position: Int = -1) {
        val panel = TreePanel(src, items, false)
        sidePanel = panel
        parentList = items
        group = panel.tree.leaf(raw).raw
        val keepMenu = nav.hasFocus() && !full
        if (!keepMenu) nav.visibility = View.GONE
        if (!full) panel.show(group, note)
        entries(position)
        if (!full && !keepMenu && !screen.hasFocus()) side.focusList()
    }

    private fun groupMenu(note: String = "") {
        val src = browsing ?: return
        level = Level.GROUPS
        val panel = TreePanel(src,catalogItems,true)
        overlayPanel = panel
        panel.show(browsingGroup,note)
    }

    private fun chooseDelimiter(src: Source) {
        val values = listOf("auto","","|","/","›",">","-","：")
        val labels = arrayOf("自动识别  |  ›  >","保留原名","竖线  |","斜线  /","箭头  ›","大于号  >","短横线  -","冒号  ：")
        AlertDialog.Builder(this).setTitle("分组名称分隔符 · 仅用于平铺分类")
            .setSingleChoiceItems(labels,values.indexOf(groupDelimiter(src))) { dialog,i ->
                prefs.edit().putString(src.key+".delimiter",values[i]).apply()
                expansions.remove(src.key)
                dialog.dismiss()
                notifyUser("下次进入直播时生效")
            }.setNegativeButton("取消",null).show()
    }

    private fun channelMenu(items: List<Entry>, src: Source?) {
        level = Level.CHANNELS
        val marked = if (src == null || src.key == currentOwner) items.indexOfFirst { it.url == current?.url } else -1
        val last = src?.let { prefs.getString(it.key+".last."+digest(browsingGroup),null) }
        val savedIndex = src?.let { prefs.getInt(it.key+".row."+digest(browsingGroup),-1) } ?: -1
        val focus = when {
            marked >= 0 || last == null -> marked
            savedIndex in items.indices && digest(items[savedIndex].url) == last -> savedIndex
            else -> -1
        }
        val all = catalogItems
        val name = browsingGroup
        val node = (overlayPanel ?: sidePanel)?.tree?.leaf(name)
        drawer.show(items.map { it.title }, if (src == null) title.text.toString() else node?.name ?: "全部频道",
            if (src == null) title.text.toString() else src.label + "  /  " + node?.path.orEmpty(),
            "← 分组     确定换台     返回关闭", marked, focus) { i ->
            val item = items[i]
            drawer.hide()
            if (src == null) {
                play(item,liveRows[i].index)
            } else {
                play(item, i, src) { allowed ->
                    activate(allowed)
                    page = 1
                    sourceTitle.text = allowed.label
                    styleMenu()
                    installTree(allowed,all,name,position=i)
                }
            }
        }
    }

    private fun openLiveMenu(key: Int) {
        channelBanner.visibility=View.GONE
        browsing = active
        if (dates.expired(active)) { sourceMenu(); return }
        browsingGroup = group.orEmpty()
        catalogItems = if (page == 1) parentList else emptyList()
        when (key) {
            KeyEvent.KEYCODE_DPAD_RIGHT -> sourceMenu()
            KeyEvent.KEYCODE_DPAD_LEFT -> showGroups()
            else -> channelMenu(liveRows.map { it.value }, if (page == 1) active else null)
        }
    }

    private fun showGroups() {
        val src = browsing
        if (src == null) sourceMenu()
        else if (catalogItems.isEmpty()) browse(src) else groupMenu()
    }

    private fun entries(position: Int = -1) {
        val items = if (group.isNullOrEmpty()) parentList else parentList.filter { it.group == group }
        val node = sidePanel?.tree?.leaf(group)
        title.text = node?.name ?: group?.ifEmpty { menus[page] } ?: menus[page]
        if (node != null) sourceTitle.text = active?.label.orEmpty() + "   /   " + node.path
        val key = active?.key
        val suffix = digest(group.orEmpty())
        val saved = if (page == 1 && position < 0) prefs.getInt(key+".row."+suffix, -1) else -1
        val restore = saved in items.indices && prefs.getString(key+".last."+suffix,null) == digest(items[saved].url)
        val at = if (restore) saved else position.coerceAtLeast(0)
        display(items, at)
        if (page == 1) {
            guideItems = items
            guide.resetTime()
            showGuide(at)
            hint.text = "确定预览 / 再按全屏    → 播放窗"
        }
    }

    private fun display(items: List<Entry>, position: Int = 0) {
        hint.text = if (items.firstOrNull()?.url?.startsWith("asset:") == true)
            "本地演示 · 每台使用同一测试片" else "确认播放    长按确认收藏或取消"
        val owner=active?.key.orEmpty()
        val secondary:((Int)->String?)?=if(page in 4..5) { index ->
            val item=items[index]
            val ms=vault.position(owner,item)
            val time=if(page==5 && item.watchedAt>0) {
                val stamp=java.time.Instant.ofEpochMilli(item.watchedAt).atZone(java.time.ZoneId.systemDefault())
                val day=when(stamp.toLocalDate()) {
                    java.time.LocalDate.now() -> "今天"
                    java.time.LocalDate.now().minusDays(1) -> "昨天"
                    else -> stamp.toLocalDate().toString()
                }
                day+" "+stamp.format(java.time.format.DateTimeFormatter.ofPattern("HH:mm"))+"   ·   "
            } else ""
            time+if(item.live) "直播   ·   "+active?.label.orEmpty() else if(vault.completed(owner,item)) "已看完" else if(ms>0) "续播至 "+ms/60000+" 分钟" else item.meta.ifBlank { "点播" }
        } else null
        rows(items.map { it.title },position,subtitle=secondary) { i ->
            val item = items[i]
            play(item, i, previewOnly = page == 1 && item.live && !full)
        }
        liveRows = items.withIndex().filter { it.value.live }
        if (items.firstOrNull()?.url?.startsWith("asset:") == true) return
        list.setOnItemLongClickListener { _, _, i, _ ->
            val item = items[i]
            if (item.url.isNotEmpty()) {
                val added = vault.toggle(active?.key.orEmpty(), item)
                notifyUser(if (added) "已收藏" else "已取消收藏")
                if (page == 4) savedList(true)
            } else notifyUser("请进入剧集后收藏单集")
            true
        }
    }

    private val savedArt by lazy { PosterLoader() }
    private lateinit var artwork:ImageView
    private var savedItems=emptyList<Entry>()
    private fun savedList(favorites: Boolean) {
        val items = vault.saved(active?.key.orEmpty(), favorites)
        savedItems=items
        if (items.isNotEmpty()) display(items)
        else rows(listOf(if (favorites) "暂无收藏  ·  去浏览" else "暂无历史  ·  去浏览")) { open(0) }
    }

    private fun manage() {
        updateWebPanel()
        val ordered=sources.sortedBy { dates.priority(it) }
        rows(listOf("局域网管理  ·  地址与密码","＋  批量添加 Xtream", "＋  添加 M3U 网址") +
            ordered.map { (if (it.key == active?.key) "✓  " else "") + it.label }, subtitle = { ordered.getOrNull(it-3)?.let { src -> (if(src.xtream) "Xtream" else "M3U") + when(dates.priority(src)) { 2 -> "   ●  已过期"; 1 -> "   ◆  即将到期"; else -> "" } + (expiryLine(src)?.let { line -> "    "+line } ?: "") } }) { i ->
            if (locked) return@rows
            if(i==0) webImport()
            else if (i < 3) importDialog(i == 2)
            else {
                val src = ordered[i-3]
                val actions = mutableListOf(if (dates.expired(src)) "已过期 · 刷新到期日期" else "切换至此片源", "移除片源", "分组层级设置")
                val wasExpired = dates.expired(src)
                if (src.xtream && !wasExpired) actions.add("刷新到期日期")
                actions.add("取消")
                AlertDialog.Builder(this).setTitle(src.label + (expiryLine(src)?.let { "\n" + it } ?: ""))
                    .setItems(actions.toTypedArray()) { _, choice ->
                        if ((choice == 3 && src.xtream && !wasExpired) || (choice == 0 && (wasExpired || dates.expired(src)))) {
                            dates.refresh(src)
                            notifyUser("正在刷新到期日期")
                            return@setItems
                        }
                        if (choice == 2) chooseDelimiter(src)
                        else if (choice == 0) {
                            activate(src)
                            open(1)
                        } else if (choice == 1) {
                            AlertDialog.Builder(this).setTitle("确定移除这个片源和观看记录？")
                                .setNegativeButton("取消", null)
                                .setPositiveButton("移除") { _, _ ->
                                    val next = sources.filterNot { it.key==src.key }
                                    if (save(next)) {
                                        if (currentOwner == src.key) stop()
                                        vault.forget(src.key)
                                        dates.remove(src.key)
                                        expansions.remove(src.key)
                                        prefs.edit().remove(src.key+".delimiter").apply()
                                        catalogIo.execute { runCatching { catalogs.remove(src.key) } }
                                        if (active == src) activate(available().firstOrNull())
                                        open(6)
                                    }
                                }.show()
                        }
                    }.show()
            }
        }
    }

    private fun activate(src: Source?) {
        active = src
        prefs.edit().putString("active", src?.key).apply()
    }

    private var webWriting=false
    private fun save(next: List<Source>): Boolean {
        if(webWriting) { notifyUser("正在保存网页片源，请稍后重试"); return false }
        if (runCatching { vault.save(next) }.isFailure) {
            notifyUser("保存失败，请检查电视存储空间")
            return false
        }
        sources = next
        return true
    }

    private val manager=WebImport(::manageFromPC)
    private var lan:LanManager?=null
    @Volatile private var lanCode=""
    private fun resetCode() {
        val random=java.security.SecureRandom()
        lanCode=(1..10).joinToString("") { random.nextInt(10).toString() }
        prefs.edit().putString("lanCode",lanCode).apply()
    }
    private fun startLan() {
        lanCode=prefs.getString("lanCode","").orEmpty()
        if(lanCode.isBlank()) resetCode()
        lan=runCatching {
            LanManager(assets.open("manager.html").bufferedReader().use { it.readText() },{lanCode},manager::request)
        }.getOrNull()
    }
    private fun lanAddress()=when {
        lan!=null -> LanManager.address()
        prefs.getBoolean("lanEnabled",true) -> "端口 18080 不可用，请点击重试"
        else -> "网页管理已关闭"
    }
    private fun webImport() {
        val dialog=AlertDialog.Builder(this).setTitle("局域网片源管理")
            .setMessage(if(lan==null) lanAddress() else lanAddress()+"\n管理密码    "+lanCode+"\n\n手机或电脑连接同一家庭网络。HTTP 明文传输，仅限可信网络。")
            .setNegativeButton("返回",null)
            .setPositiveButton(if(lan==null) "开启 / 重试" else "关闭服务") { _,_ ->
                val enable=lan==null
                prefs.edit().putBoolean("lanEnabled",enable).apply()
                if(enable) startLan() else { lan?.close(); lan=null }
                if(page==6) updateWebPanel()
                if(enable) webImport()
            }
        if(lan!=null) dialog.setNeutralButton("重置密码") { _,_ -> resetCode(); webImport() }
        dialog.show()
    }
    private fun updateWebPanel() {
        val footer=preview.getChildAt(3) as TextView
        footer.text=if(page==6) "局域网片源管理\n"+lanAddress()+"\n选择第一项查看密码，支持手机和电脑。" else ""

        footer.layoutParams=LinearLayout.LayoutParams(-1,dp(if(page>=4) 124 else 0))
        footer.tvType(15)
        footer.setTextColor(muted)
        if(page==6) hint.text="选择账号可切换、刷新或移除"
    }
    private fun <T> onScreen(action:()->T):T {
        val task=java.util.concurrent.FutureTask<T> { action() }
        root.post(task)
        return task.get()
    }
    private fun manageFromPC(data:JSONObject,incoming:List<Source>):JSONObject {
        val result=JSONObject()
        val action=data.getString("action")
        var removed:Source?=null
        val next=onScreen {
            check(!locked && !webWriting && !isDestroyed && !isFinishing)
            val seen=sources.mapTo(mutableSetOf()){it.key}
            val fresh=incoming.filter { seen.add(it.key) }
            result.put("added",fresh.size).put("duplicates",incoming.size-fresh.size)
            val id=data.optString("id")
            val target=sources.firstOrNull { it.key==id }
            val updated=when(action) {
                "add" -> sources+fresh
                "rename" -> {
                    require(target!=null)
                    val name=data.getString("name").trim()
                    require(name.length in 1..80 && name.none { it.isISOControl() })
                    sources.map { if(it.key==id) Source.fromConfig(it.config().put("alias",name)) else it }
                }
                "remove" -> {
                    require(target!=null && data.optBoolean("confirm"))
                    if(id==currentOwner || id==active?.key || id==vodSource?.key || id==browsing?.key) {
                        result.put("error","此片源正在使用，请先在电视切换片源")
                        sources
                    } else { removed=target; sources-target }
                }
                else -> sources
            }
            if(updated!=sources) { webWriting=true; updated } else null
        }
        if(next!=null) {
            val saved=runCatching { vault.save(next) }.isSuccess
            onScreen {
                webWriting=false
                if(!saved) result.put("error","电视保存失败")
                else {
                    sources=next
                    active=next.firstOrNull { it.key==active?.key }
                    removed?.let { dates.remove(it.key) }
                    if(active==null) selectAvailable()
                    if(page==6 && !full && !isDestroyed) {
                        val pos=list.selectedItemPosition
                        manage()
                        if(pos>=0) list.setSelection(pos.coerceAtMost(list.count-1))
                    }
                }
            }
        }
        return onScreen {
            val rows=org.json.JSONArray()
            for(src in sources) rows.put(JSONObject().put("id",src.key).put("name",src.label)
                .put("type",if(src.xtream) "Xtream" else "M3U").put("active",src.key==active?.key)
                .put("playing",src.key==currentOwner).put("expiry",dates.cachedLine(src)))
            result.put("sources",rows)
        }
    }

    private fun importDialog(m3u: Boolean) {
        val form = stack().apply { setPadding(dp(22), 0, dp(22), 0) }
        val input = EditText(this).apply {
            hint = if (m3u) "输入 M3U 地址，每行一条" else "粘贴 get.php 或 player_api.php 链接，每行一条"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI or InputType.TYPE_TEXT_FLAG_MULTI_LINE or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            setLines(3)
            textSize = 15f
            isSaveEnabled = false
            imeOptions = android.view.inputmethod.EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING or
                android.view.inputmethod.EditorInfo.IME_FLAG_FORCE_ASCII or android.view.inputmethod.EditorInfo.IME_FLAG_NO_EXTRACT_UI
        }
        val allow = CheckBox(this).apply { text = "允许此片源使用 HTTP（账号和内容明文传输）" }
        form.addView(input)
        form.addView(allow)
        val dialog = AlertDialog.Builder(this).setTitle(if (m3u) "添加 M3U" else "批量添加 Xtream")
            .setView(form).setNegativeButton("取消", null).setPositiveButton("导入", null).create()
        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val known = sources.mapTo(mutableSetOf()) { it.key }
                val items = mutableListOf<Source>()
                var invalid = 0
                var dup = 0
                input.text.toString().replace("：／／","://").lineSequence().map { it.trim() }.filter { it.isNotBlank() }.forEach {
                    val src = runCatching { Source.parse(it, allow.isChecked, m3u) }.getOrNull()
                    if (src == null) invalid++ else if (!known.add(src.key)) dup++ else items.add(src)
                }
                val summary = "新增 ${items.size}  ·  重复 $dup  ·  无效 $invalid"
                if (items.isEmpty()) {
                    input.error = summary + "，请检查地址及 HTTP 授权"
                } else if (save(sources + items)) {
                    if (active == null) selectAvailable()
                    dialog.dismiss()
                    open(6)
                    hint.text = summary
                }
            }
        }
        dialog.show()
    }

    private fun play(item: Entry, row: Int = -1, src: Source? = active, previewOnly: Boolean = false, commit: ((Source) -> Unit)? = null) {
        if (!item.url.startsWith("asset:") && dates.expired(src)) {
            reconcileDates()
            if (full) sourceMenu()
            return
        }
        if (src != null && !src.xtream && !src.http && item.url.startsWith("http:", true)) {
            AlertDialog.Builder(this)
                .setTitle("允许此片源播放 HTTP 频道？")
                .setMessage("这些频道使用未加密连接，播放地址和内容可能被网络中的其他人读取或修改。仅在信任此片源和网络时允许。")
                .setNegativeButton("取消", null)
                .setPositiveButton("允许并记住") { _, _ ->
                    val updated = Source.fromConfig(src.config().put("http", true))
                    if (sources.any { it.key == src.key } && save(sources.map { if (it.key == src.key) updated else it })) {
                        if (commit == null) activate(updated)
                        play(item, row, updated, previewOnly, commit)
                    }
                }.show()
            return
        }
        if (src != null) commit?.invoke(src)
        if (item.live && page == 1 && src != null) {
            prefs.edit().putString(src.key+".group", group.orEmpty())
                .putString(src.key+".last."+digest(group.orEmpty()), digest(item.url))
                .putInt(src.key+".row."+digest(group.orEmpty()), row).apply()
        }
        playingRow = row
        if (full && row >= 0) list.setSelection(row)
        val owner = if (item.url.startsWith("asset:")) "" else src?.key.orEmpty()
        if (current?.url == item.url && owner == currentOwner && engine?.playerError == null && engine?.playbackState != Player.STATE_ENDED) {
            rememberMenu(row)
            expand(true)
            return
        }
        stop(keepFull = full && item.live)
        val token = ++session
        current = item
        currentOwner = owner
        rememberMenu(row)
        screen.isFocusable=!full
        val mode = prefs.getInt("buffer", 1)
        val times = arrayOf(intArrayOf(4000,12000,1000,2000,24), intArrayOf(10000,25000,2000,4000,48),
            intArrayOf(20000,50000,2500,5000,80))[mode]
        val load = DefaultLoadControl.Builder().setBufferDurationsMs(times[0],times[1],times[2],times[3])
            .setTargetBufferBytes(times[4] * 1024 * 1024).build()
        val network = DefaultHttpDataSource.Factory().setUserAgent("FlowTV/0.2")
        var retriedEmptyQuery = false
        val allowHttp = src?.http == true
        val upstream = androidx.media3.datasource.ResolvingDataSource.Factory(network) { spec ->
            if (spec.uri.scheme != "https" && !(allowHttp && spec.uri.scheme == "http"))
                throw java.io.IOException("Unsupported media protocol")
            spec
        }
        val factory = DefaultMediaSourceFactory(
            if (owner.isEmpty()) DefaultDataSource.Factory(this) else upstream
        )
        val player = ExoPlayer.Builder(this).setLoadControl(load).setMediaSourceFactory(factory).build()
        engine = player
        screen.visibility=View.VISIBLE
        screen.getChildAt(0).visibility=View.GONE
        video.player = player
        video.visibility = View.VISIBLE
        caption.text = "正在连接  ·  " + item.title
        val playGroup = if (page == 1) group.orEmpty() else item.group
        player.addListener(object : Player.Listener {
            override fun onRenderedFirstFrame() {
                if (session != token || firstFrame) return
                firstFrame = true
                caption.text = "▶  " + item.title
                if(full && item.live && src!=null && owner.isNotBlank() && drawer.visibility!=View.VISIBLE) {
                    channelBanner.text=item.title
                    channelBanner.visibility=View.VISIBLE
                    root.removeCallbacks(hideChannel)
                    root.postDelayed(hideChannel,3500)
                    guide.nowAndNext(src,item){ if(token==session && full && channelBanner.isShown) channelBanner.text=item.title+"\n"+it }
                }
                if (owner.isNotEmpty()) {
                    vault.record(owner, item)
                    if (item.live) {
                        vault.rememberLive(owner,item)
                        prefs.edit().putString("lastLiveSource",owner)
                            .putString("lastLiveGroup",playGroup).apply()
                    }
                }
            }
            override fun onPlayerError(error: PlaybackException) {
                if (session != token) return
                val status = (error.cause as? androidx.media3.datasource.HttpDataSource.InvalidResponseCodeException)?.responseCode
                // Some live gateways require a query delimiter even for an empty query.
                // Retry only the original playlist, never modify signed queries or segments.
                if (!retriedEmptyQuery && !firstFrame && status == 400 && item.live &&
                    src?.xtream == false && item.url.substringAfter('?', "-").isEmpty() &&
                    (error.cause as? androidx.media3.datasource.HttpDataSource.InvalidResponseCodeException)?.dataSpec?.uri.toString() == item.url) {
                    retriedEmptyQuery = true
                    player.setMediaItem(MediaItem.fromUri(item.url + "_flowtv=1"))
                    player.prepare()
                    player.play()
                    return
                }
                if (full) expand(false)
                caption.text = "播放失败  ·  " + (status?.let { "HTTP $it" } ?: error.errorCodeName)
            }
            override fun onPlaybackStateChanged(state: Int) {
                if (session == token && state == Player.STATE_ENDED) {
                    savePosition()
                    expand(false)
                    caption.text = "已播完  ·  " + item.title
                }
            }
        })
        val resume = if (item.live || owner.isEmpty()) 0L else vault.position(owner, item)
        player.setMediaItem(MediaItem.fromUri(item.url), resume)
        if (owner.isEmpty()) player.repeatMode = Player.REPEAT_MODE_ONE
        player.prepare()
        player.play()
        if (!previewOnly) expand(true)
    }

    private val channelBanner by lazy {
        text("",16).apply {
            visibility=View.GONE
            maxLines=2
            ellipsize=TextUtils.TruncateAt.END
            background=box(0xe6091727.toInt())
            setPadding(dp(16),dp(10),dp(16),dp(10))
            screen.addView(this,FrameLayout.LayoutParams(-2,-2,Gravity.START or Gravity.BOTTOM).apply {setMargins(dp(24),0,dp(24),dp(24))})
        }
    }
    private val hideChannel=Runnable { channelBanner.visibility=View.GONE }
    private fun savePosition() {
        val item = current ?: return
        val player = engine ?: return
        if (firstFrame && !item.live && currentOwner.isNotEmpty()) {
            val end = player.playbackState == Player.STATE_ENDED ||
                (player.duration > 0 && player.currentPosition >= player.duration - 3000)
            vault.savePosition(currentOwner, item, if (end) 0L else player.currentPosition,end)
        }
    }

    private data class PlaybackMenu(val page:Int,val items:List<Entry>,val group:String?,
                                    val row:Int,val location:VodShelf.Location?)
    private var origin:PlaybackMenu?=null
    private var restored=false
    private lateinit var prompt:TextView
    private fun rememberMenu(row:Int) {
        origin=when(page) {
            1 -> PlaybackMenu(page,parentList,group,row,null)
            2,3 -> PlaybackMenu(page,vodGroups,null,row,shelf.location())
            else -> PlaybackMenu(if(page==0) 5 else page,emptyList(),null,row,null)
        }
        restored=true
    }
    private fun canExpand():Boolean {
        val menu=origin ?: return true
        if(!restored || page!=menu.page) return false
        if(page==1) return group==menu.group && list.selectedItemPosition==menu.row
        if(page in 2..3) return shelf.location()?.let {
            it.category===menu.location?.category && it.index==menu.location.index &&
                it.season==menu.location.season && it.episode==menu.location.episode
        }==true
        return true
    }
    private fun selectPreview() {
        val menu=origin
        if(menu==null || canExpand() || currentOwner.isEmpty()){ expand(true); return }
        val owner=available().firstOrNull { it.key==currentOwner }
        if(owner==null){ notifyUser("原片源不可用"); return }
        if(menu.page !in 2..3) activate(owner)
        open(menu.page,restore=menu)
        restored=true
        screen.requestFocus()
        prompt.text="确定全屏"
    }
    private fun utilityLayout() {
        if(full || page !in 4..7) return
        column.layoutParams=LinearLayout.LayoutParams(0,-1,55f)
        preview.layoutParams=LinearLayout.LayoutParams(0,-1,45f)
        screen.layoutParams=LinearLayout.LayoutParams(dp(288),dp(162)).apply {gravity=Gravity.END}
        screen.visibility=if(engine==null) View.GONE else View.VISIBLE
        caption.visibility=screen.visibility
        caption.gravity=Gravity.END or Gravity.CENTER_VERTICAL
        updateWebPanel()
        explain(list.selectedItemPosition.coerceAtLeast(0))
    }
    private val settingsOrder=listOf(0,1,3,6,2,4,5,7)
    private fun explain(index:Int) {
        if(full || page !in 4..7 || page==6) return
        val selected=savedItems.getOrNull(index)
        val owner=active
        if(selected!=null && owner!=null && selected.poster.isNotBlank()) {
            artwork.visibility=View.VISIBLE
            savedArt.bind(artwork,owner,selected.poster)
        } else artwork.visibility=View.GONE
        val footer=preview.getChildAt(3) as TextView
        footer.text=when(page) {
            4 -> (selected?.title ?: "我的收藏")+"\n确定播放，长按确定移出收藏。"
            5 -> (selected?.title ?: "最近观看")+"\n选择影片继续播放，长按确定添加收藏。"
            else -> when(settingsOrder.getOrNull(index)) {
                0 -> "播放缓冲\n快速换台优先启动速度，稳定模式适合网络波动。下次播放生效。"
                1 -> "视频解码\n由系统按设备能力与视频格式自动选择解码器。"
                6 -> "启动设置\n开启后，打开应用会全屏播放上次成功观看的直播。"
                3 -> "停止播放\n关闭当前播放窗并保存点播进度。"
                2 -> "兼容模式\n停止当前播放，进入旧版媒体库。"
                4 -> "流光 TV  0.8.1\nAndroid TV 测试版"
                else -> "维护工具\n使用本地测试片检查换台或解码，将替换当前播放。"
            }
        }
    }
    private fun expand(value: Boolean) {
        if (full == value) return
        if (!value) { drawer.hide();channelBanner.visibility=View.GONE }
        full = value
        screen.isFocusable=!value && engine!=null
        if(value) { screen.visibility=View.VISIBLE; screen.layoutParams=LinearLayout.LayoutParams(-1,0,1f) }
        styleMenu()
        if(page==0){ dashboard.visibility=View.GONE; vodLayout(false) }
        if (page in 2..3 && vodGroups.isNotEmpty()) vodLayout(true)
        // Keep the same SurfaceView attached while resizing.
        showGuide()
        if (value) {
            artwork.visibility=View.GONE
            side.hide()
            nav.visibility = View.GONE
            column.visibility = View.GONE
            sourceTitle.visibility = View.GONE
            caption.visibility = View.GONE
            preview.getChildAt(3).visibility = View.GONE
            layout.setPadding(0,0,0,0)
            if(current?.live!=true) notifyUser( "确认 暂停 / 继续    左右 快退 / 快进    返回 小窗")
        } else {
            nav.visibility = if (sidePanel == null && vodTree==null) View.VISIBLE else View.GONE
            sidePanel?.show(group)
            vodFocus?.let { renderCategories(it) }
            column.visibility = if(vodTree==null) View.VISIBLE else View.GONE
            sourceTitle.visibility = View.VISIBLE
            caption.visibility = View.VISIBLE
            preview.getChildAt(3).visibility = View.VISIBLE
            layout.setPadding(dp(20),dp(14),dp(20),dp(14))
            if (page in 2..3 && vodGroups.isNotEmpty()) { vodLayout(true); shelf.enter() } else list.requestFocus()
            utilityLayout()
            if(page==0) home() else if (dates.expired(active)) open(0)
        }
    }
    private fun stop(keepFull: Boolean = false) {
        channelBanner.visibility=View.GONE
        savePosition()
        session++
        firstFrame = false
        if (!keepFull) expand(false)
        video.player = null
        engine?.release()
        engine = null
        current = null
        currentOwner = ""
        screen.isFocusable=false
        origin=null
        video.visibility = View.GONE
        screen.getChildAt(0).visibility=View.VISIBLE
        caption.text = ""
    }

    private fun back() {
        when {
            drawer.visibility == View.VISIBLE -> drawer.hide()
            !full && screen.hasFocus() -> leavePreview()
            full -> expand(false)
            guide.visibility == View.VISIBLE && guide.resetTime() -> Unit
            nav.hasFocus() && page != 0 -> open(0,true)
            sidePanel != null && list.hasFocus() -> { sidePanel?.show(group); side.focusList() }
            sidePanel != null -> if (sidePanel?.up() != true) returnToMenu()
            vodTree!=null && side.hasFocus() -> if(!categoryUp()) returnToMenu()
            page in 2..3 && shelf.back() -> Unit
            list.hasFocus() -> buttons[page].requestFocus()
            page != 0 -> open(0)
            dashboard.hasFocus() -> buttons[0].requestFocus()
            engine != null -> stop()
            else -> finish()
        }
    }
    private fun leavePreview() {
        when {
            page==0 -> dashboard.enter()
            page in 2..3 && shelf.visibility==View.VISIBLE && shelf.location()!=null -> shelf.enter()
            vodTree!=null -> side.focusList()
            else -> list.requestFocus()
        }
    }
    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        val key = event.keyCode
        val down = event.action == KeyEvent.ACTION_DOWN
        if (down) restoreTicket++
        if (!full && screen.isShown && screen.isFocusable) {
            if(screen.hasFocus()) {
                if(key in listOf(KeyEvent.KEYCODE_DPAD_CENTER,KeyEvent.KEYCODE_ENTER,KeyEvent.KEYCODE_NUMPAD_ENTER)) {
                    if(down && event.repeatCount==0) screen.performClick()
                    return true
                }
                if(key==KeyEvent.KEYCODE_DPAD_LEFT || key==KeyEvent.KEYCODE_DPAD_DOWN) {
                    if(down) leavePreview()
                    return true
                }
                if(key==KeyEvent.KEYCODE_DPAD_RIGHT && guide.visibility==View.VISIBLE) {
                    if(down) guide.forward()
                    return true
                }
            } else if(down && event.repeatCount==0 && (
                key==KeyEvent.KEYCODE_DPAD_UP && (buttons.first().hasFocus() ||
                    list.hasFocus() && list.selectedItemPosition==0 ||
                    shelf.hasFocus() && shelf.atTop() || side.hasFocus() && side.focusIndex==0) ||
                key==KeyEvent.KEYCODE_DPAD_RIGHT && list.hasFocus() && vodGroups.isEmpty()
            )) return screen.requestFocus()
        }
        if (!full && nav.hasFocus() && key==KeyEvent.KEYCODE_DPAD_RIGHT) {
            val index=buttons.indexOfFirst { it.hasFocus() }
            if (down && event.repeatCount==0 && index>=0) enterSection(index)
            return true
        }
        if (!full && list.hasFocus() && guide.visibility == View.VISIBLE) {
            if (key == KeyEvent.KEYCODE_DPAD_RIGHT) {
                if (down && event.repeatCount == 0) guide.forward()
                return true
            }
            if (down && key == KeyEvent.KEYCODE_DPAD_LEFT && guide.rewind()) return true
        }
        if (full && drawer.visibility == View.VISIBLE) drawer.resetIdleTimer()
        if (key == KeyEvent.KEYCODE_BACK) {
            if (!down && !event.isCanceled) back()
            return true
        }
        if (full && current?.live == true) {
            val opened = drawer.visibility == View.VISIBLE
            when (key) {
                KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER -> {
                    if (down && event.repeatCount == 0) {
                        if (opened) drawer.confirm()
                        else openLiveMenu(key)
                    }
                    return true
                }
                KeyEvent.KEYCODE_DPAD_RIGHT, KeyEvent.KEYCODE_DPAD_LEFT -> {
                    if (down && event.repeatCount == 0) {
                        when {
                            !opened -> openLiveMenu(key)
                            key == KeyEvent.KEYCODE_DPAD_LEFT -> when (level) {
                                Level.CHANNELS -> showGroups()
                                Level.GROUPS -> if (overlayPanel?.up() != true) sourceMenu()
                                Level.SOURCES -> drawer.hide()
                            }
                            level == Level.CHANNELS -> drawer.hide()
                            level == Level.GROUPS && overlayPanel != null -> overlayPanel?.right()
                            else -> drawer.confirm()
                        }
                    }
                    return true
                }
                KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_DOWN -> {
                    if (opened) return super.dispatchKeyEvent(event)
                    if (dates.expired(active)) { if (down) sourceMenu(); return true }
                    if (down && event.repeatCount == 0 && liveRows.size > 1) {
                        val position = liveRows.indexOfFirst { it.index == playingRow }
                        if (position >= 0) {
                            val step = if (key == KeyEvent.KEYCODE_DPAD_UP) -1 else 1
                            val next = liveRows[(position + step + liveRows.size) % liveRows.size]
                            play(next.value, next.index)
                        }
                    }
                    return true
                }
            }
        }
        if (full && key in listOf(KeyEvent.KEYCODE_DPAD_LEFT,KeyEvent.KEYCODE_DPAD_RIGHT,
                KeyEvent.KEYCODE_DPAD_CENTER,KeyEvent.KEYCODE_ENTER,KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE)) {
            val p = engine ?: return true
            if (down && event.repeatCount == 0) when (key) {
                KeyEvent.KEYCODE_DPAD_LEFT -> if (current?.live == false) p.seekBack()
                KeyEvent.KEYCODE_DPAD_RIGHT -> if (current?.live == false) p.seekForward()
                else -> if (p.playWhenReady) p.pause() else p.play()
            }
            return true
        }
        if (!full && vodTree!=null && down &&
            (key==KeyEvent.KEYCODE_DPAD_LEFT || key==KeyEvent.KEYCODE_DPAD_RIGHT) && shelf.arrow(key)) return true
        if (!full && (sidePanel != null || vodTree!=null)) {

            if (side.hasFocus() && key in listOf(KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_RIGHT,
                    KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER)) {
                if (down && event.repeatCount == 0) when (key) {
                    KeyEvent.KEYCODE_DPAD_LEFT -> if (sidePanel?.up() != true && !categoryUp()) returnToMenu()
                    KeyEvent.KEYCODE_DPAD_RIGHT -> if(vodTree!=null) selectCategory(true,true) else sidePanel?.right()
                    else -> side.confirm()
                }
                return true
            }
            if (list.hasFocus() && key == KeyEvent.KEYCODE_DPAD_LEFT) {
                if (down && event.repeatCount == 0) { sidePanel?.show(group); side.focusList() }
                return true
            }
        }
        if (!full && down && key == KeyEvent.KEYCODE_DPAD_LEFT && list.hasFocus()) {
            buttons[page].requestFocus()
            return true
        }
        return super.dispatchKeyEvent(event)
    }

    override fun onStart() {
        super.onStart()
        root.post(expiryTick)
        if (!startedOnce || resumeOnReturn) restoreLive()
        startedOnce = true
        resumeOnReturn = false
    }
    override fun onStop() {

        restoreTicket++
        root.removeCallbacks(followMenu)
        root.removeCallbacks(hideChannel)
        root.removeCallbacks(expiryTick)
        resumeOnReturn = current?.live == true && firstFrame && currentOwner.isNotEmpty()
        stop()
        guide.clear()
        super.onStop()
    }
    override fun onDestroy() {
        lan?.close()
        manager.close()
        revision++
        request?.cancel(true)
        side.removeCallbacks(loadGroup)
        savedArt.close()
        dashboard.close()
        shelf.close()
        io.shutdownNow()
        guide.release()
        dates.close()
        catalogIo.execute { catalogs.close() }
        catalogIo.shutdown()
        stop()
        super.onDestroy()
    }
}

