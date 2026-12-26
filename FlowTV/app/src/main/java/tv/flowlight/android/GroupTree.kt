package tv.flowlight.android

// Store the provider hierarchy in the existing encrypted group field. Old flat rows still work.
internal object GroupPath {
    const val SEP = '\u001f'
    const val ID = '\u001e'
    fun clean(s: String) = s.replace(SEP, ' ').replace(ID, ' ').trim()
    fun encode(names: Map<String,String>, parents: Map<String,String>): Map<String,String> {
        val duplicates = names.values.groupingBy { it }.eachCount()
        return names.mapValues { (id, name) ->
            val chain = mutableListOf<String>()
            val seen = mutableSetOf<String>()
            var at = id
            while (at in names) {
                if (!seen.add(at) || seen.size > 64) {
                    chain.clear()
                    break
                }
                val label = clean(names.getValue(at)).ifEmpty { "其他" }
                chain.add(label + if ((duplicates[names[at]] ?: 0) > 1) ID + clean(at) else "")
                val next = parents[at].orEmpty()
                if (next.isBlank() || next == "0") break
                at = next
            }
            if (chain.isEmpty()) clean(name).ifEmpty { "其他" } + ID + clean(id)
            else chain.asReversed().joinToString(SEP.toString())
        }
    }
    fun parts(raw: String, delimiter: String): List<String> {
        if (SEP in raw) return raw.split(SEP)
        val label = raw.substringBefore(ID)
        val split = when (delimiter) {
            "auto" -> label.split('|','›','＞','>')
            "" -> listOf(label)
            else -> label.split(delimiter)
        }.map { it.trim() }.filter { it.isNotEmpty() }
        if (split.size !in 2..64) return listOf(raw)
        return split.dropLast(1) + (split.last() + raw.removePrefix(label))
    }
}

internal class GroupTree(counts: Map<String,Int>, delimiter: String, private val expanded: MutableSet<String>, private val vod:Boolean=false) {
    class Node(val name: String, val parent: Node?, val key: String) {
        val children = linkedMapOf<String, Node>()
        var raw: String? = null
        var count = 0
        val depth: Int = (parent?.depth ?: -1) + 1
        val path: String get() = if (parent == null || parent.parent == null) name else parent.path + "  ›  " + name
    }
    private val root = Node("", null, "")
    private val leaves = mutableMapOf<String,Node>()
    private val all = Node("全部频道",root,"").apply { raw = ""; count = counts.values.sum() }
    val refresh = Node("刷新目录",root,"")
    init {
        leaves[""] = all
        for ((raw,count) in counts) {
            var node = root
            for (part in GroupPath.parts(raw,delimiter)) {
                val parent = node
                node = parent.children.getOrPut(part) {
                    Node(part.substringBefore(GroupPath.ID),parent,parent.key + GroupPath.SEP + part)
                }
                node.count += count
            }
            // A provider may place channels both on a parent and in its children.
            val direct = Node(if(vod) "本组内容" else "本组频道",node,raw).apply { this.raw = raw; this.count = count }
            node.children[GroupPath.ID + raw] = direct
            leaves[raw] = direct
        }
        for ((raw,leaf) in leaves.toMap()) {
            if (leaf === all) continue
            val parent = leaf.parent!!
            if (parent.children.size == 1) {
                parent.children.clear()
                parent.raw = raw
                leaves[raw] = parent
            }
        }
    }
    fun leaf(raw:String?) = leaves[raw] ?: all
    fun reveal(raw:String?):Node {
        val leaf = leaf(raw)
        var p = leaf.parent
        while (p != null && p !== root) { expanded.add(p.key); p = p.parent }
        return leaf
    }
    fun visible():List<Node> = buildList {
        add(all)
        fun visit(parent:Node) {
            for (n in parent.children.values) {
                add(n)
                if (n.key in expanded) visit(n)
            }
        }
        visit(root)
        add(refresh)
    }
    fun label(n:Node):String {
        if (n === refresh) return "↻  刷新目录"
        val icon = if (n.children.isEmpty()) "" else if (n.key in expanded) "▾ " else "▸ "
        return "  ".repeat((n.depth-1).coerceIn(0,5)) + icon + n.name + if(vod) "" else "  ·  " + n.count
    }
    fun enter(n:Node, right:Boolean):Node {
        if (!right && expanded.remove(n.key)) return n
        expanded.add(n.key)
        return if (right) n.children.values.first() else n
    }
    fun up(n:Node):Node? {
        if (n.children.isNotEmpty() && expanded.remove(n.key)) return n
        val parent = n.parent?.takeUnless { it === root } ?: return null
        expanded.remove(parent.key)
        return parent
    }
}
