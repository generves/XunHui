package cn.xunhui.app

import kotlin.math.abs

data class Photo(
    val uri: String, val added: Long, val width: Int, val height: Int,
    val path: String = "", val generation: Long = 0, val owned: Boolean = false,
    val bytes:Long=0, val gif:Boolean=false
) {
    val key get() = "$uri@$generation"
    val album get() = path.trimEnd('/').substringAfterLast('/').ifBlank { "其他图片" }
    val size get() = dimensions(width, height)
    val local get() = uri.startsWith("content://media/external_primary/images/media/") && generation > 0
}

fun dimensions(w: Int, h: Int) = if (w > 0 && h > 0) "$w × $h" else "尺寸未知"

fun fileSize(bytes:Long):String = when {
    bytes<=0 -> "大小未知"
    bytes<1000 -> "$bytes B"
    bytes<1_000_000 -> "%.1f KB".format(java.util.Locale.ROOT,bytes/1000.0)
    else -> "%.2f MB".format(java.util.Locale.ROOT,bytes/1_000_000.0)
}

fun larger(w: Int, h: Int, refW: Int, refH: Int) = refW > 0 && refH > 0 &&
    w >= refW && h >= refH && (w > refW || h > refH)

enum class Mark(val label: String, val orange: Boolean = false) {
    NONE(""), RETRY("重试"), SEARCHED("已搜"), BETTER("已搜",true), SAVED("已存"), SMALLER("已存",true);
    val pending get() = this == NONE || this == RETRY
}

data class Version(
    val site: String, val link: String, val artist: String, val title: String,
    val image: String = "", val thumb: String = "", val width: Int = 0, val height: Int = 0,
    val pixiv: String = "", val page: Int = -1, val score: Double = 0.0, val bytes:Long=0
) {
    val size get() = dimensions(width, height)
    val pixels get() = width.toLong() * height
    val id get() = image.ifEmpty { link }
    fun higherThan(photo: Photo) = larger(width,height,photo.width,photo.height)
    fun comparableSize(photo:Photo) = score>=MATCH && image.isNotBlank() && photo.bytes>0 &&
        width>0 && height>0 && width==photo.width && height==photo.height
}

data class ArtistInfo(val name:String="",val manual:Boolean=false,val better:Boolean=false,val cleared:Boolean=false) {
    val orange get()=better && !cleared
    fun merge(result:Matches,p:Photo) = copy(
        name=if(manual)name else result.artist.ifBlank { name },
        better=result.upgrade(p)!=null || (better && result.best==null))
}

data class Matches(val items: List<Version> = emptyList(), val warnings: List<String> = emptyList(),
                   val sauceLimited:Boolean=false) {
    val artist:String get(){
        val confirmed=items.filter { it.score>=MATCH && it.artist.isNotBlank() }
        return (confirmed.firstOrNull {it.site=="Pixiv"} ?: confirmed.firstOrNull())?.artist?.trim()
            ?: items.map { it.artist.trim() }.filter {it.isNotBlank()}.distinct().singleOrNull().orEmpty()
    }
    fun afterSauce(extra:Matches)=Matches(rank((items+extra.items).sortedByDescending { it.score }),
        (warnings.filterNot {it.startsWith("SauceNAO ·")} + extra.warnings).distinct(), extra.sauceLimited)
    val best get() = items.firstOrNull { it.score >= MATCH && it.image.isNotBlank() }
    val group get() = items.filter { it.site == "Pixiv" && it.page >= 0 }.sortedBy { it.page }
    fun upgrade(photo: Photo) = items.firstOrNull { it.score >= MATCH && it.image.isNotBlank() && it.higherThan(photo) }
    fun recommended(photo:Photo) = upgrade(photo) ?: items.filter { it.comparableSize(photo) && it.bytes>photo.bytes }
        .maxByOrNull { it.bytes }
    suspend fun withOriginalSizes(photo:Photo,readSize:suspend (String)->Long):Matches {
        if(upgrade(photo)!=null)return this
        return copy(items=items.map { v->
            // Zero means unchecked. A failed lookup stays unknown without another request when the row appears.
            if(v.bytes!=0L || !v.comparableSize(photo))v
            else v.copy(bytes=readSize(v.image).takeIf { it>0 } ?: -1L)
        })
    }
    fun mark(photo: Photo, previous: Mark) = when {
        previous == Mark.SAVED || previous == Mark.SMALLER -> previous
        upgrade(photo) != null -> Mark.BETTER
        items.isNotEmpty() -> Mark.SEARCHED
        else -> Mark.RETRY
    }
}

data class Found(val photo: Photo, val result: Matches, val selected: Set<String> = setOfNotNull(result.recommended(photo)?.id)) {
    val primary get()=result.recommended(photo) ?: result.best
    fun toggle(v: Version): Found {
        val ids = selected.toMutableSet()
        if (!ids.remove(v.id)) {
            if (v.score >= MATCH) ids.removeAll(result.items.filter { it.score >= MATCH }.map { it.id }.toSet())
            ids.add(v.id)
        }
        return copy(selected = ids)
    }
    fun allPages(): Found {
        val ids = result.group.map { it.id }.toSet()
        val equivalents = result.items.filter { it.score >= MATCH }.map { it.id }.toSet()
        return copy(selected = if (selected.containsAll(ids)) selected - ids else (selected - equivalents) + ids)
    }
}

data class Saved(val old: Photo, val new: Photo, val name: String, val same: Boolean) {
    val higher get() = larger(new.width,new.height,old.width,old.height)
    val improved get() = same && higher
    val canReplace get() = !old.gif && higher && old.local && old.uri != new.uri
    val eligible get() = same && canReplace
    val newMark get() = if(larger(old.width,old.height,new.width,new.height)) Mark.SMALLER else Mark.SAVED
    fun originalMark(previous: Mark) = when {
        !same || (previous == Mark.BETTER && !improved) -> previous
        else -> Mark.SAVED
    }
}

data class ReplacementCheck(val approved:List<Saved>,val skipped:Map<String,String>)

fun checkReplacements(items:List<Saved>,reviewed:Saved?=null,reason:(Saved)->String?):ReplacementCheck {
    val approved=mutableListOf<Saved>()
    val skipped=mutableMapOf<String,String>()
    for((uri,choices) in items.filter { it.eligible || (it==reviewed && it.canReplace) }.groupBy {it.old.uri}){
        for(choice in choices){
            val problem=reason(choice)
            if(problem==null){
                approved.add(choice)
                skipped.remove(uri)
                break
            }
            skipped[uri]=problem
        }
    }
    return ReplacementCheck(approved,skipped)
}

fun confirmedTrashed(states:Map<String,Boolean?>)=states.filterValues {it==true}.keys

fun removalSummary(originals:Collection<String>,trashed:Set<String>):String {
    val uris=originals.toSet()
    return "已移除 ${uris.count {it in trashed}} / ${uris.size} 张"
}

data class Selection(val first: Int = 0, val last: Int = -1, val manual: Map<Int, Boolean> = emptyMap()) {
    operator fun contains(i: Int) = manual[i] ?: (i in first..last)
    fun toggle(i: Int): Selection {
        val next = i !in this
        return copy(manual = if (next == (i in first..last)) manual-i else manual+(i to next))
    }
    val count get() = last - first + 1 + manual.entries.sumOf { (i, checked) ->
        checked.compareTo(i in first..last)
    }
    companion object {
        fun from(indices: List<Int>): Selection {
            if (indices.isEmpty()) return Selection()
            val range = indices.first()..indices.last()
            val included = indices.toSet()
            return Selection(range.first, range.last, range.filterNot { it in included }.associateWith { false })
        }
    }
}

// Keep the opposite gap fixed throughout a gesture, including return crossings.
internal class SelectionDrag(
    private val initial: Selection, private val start: Boolean,
    firstGap: Int = initial.first, endGap: Int = initial.last + 1
) {
    private val anchor = if (start) endGap else firstGap
    private val origin = if (start) firstGap else endGap
    fun isStart(range: Selection) = range.last < anchor

    fun move(gap: Int, touched: IntRange): Selection {
        val edge = when {
            gap != anchor -> gap
            touched.first < anchor -> touched.first
            else -> touched.last + 1
        }
        if (edge == origin) return initial
        return if (edge < anchor) initial.copy(first = edge, last = if (start) initial.last else anchor - 1)
        else initial.copy(first = if (start) anchor else initial.first, last = edge - 1)
    }
}

const val MATCH = 0.92
const val VERIFY_SIDE = 96
data class Signature(val ratio: Double, val rgb: IntArray) {
    // Compare the actual files. A small changed area can disappear in a whole-image average.
    fun sameArtwork(other:Signature):Boolean {
        if(rgb.size!=VERIFY_SIDE*VERIFY_SIDE*3 || rgb.size!=other.rgb.size || abs(ratio/other.ratio-1)>.012)return false
        var total=0
        val tile=8
        for(y in 0 until VERIFY_SIDE step tile)for(x in 0 until VERIFY_SIDE step tile){
            var diff=0
            for(row in y until y+tile){
                val offset=(row*VERIFY_SIDE+x)*3
                for(i in offset until offset+tile*3)diff+=abs(rgb[i]-other.rgb[i])
            }
            if(diff>tile*tile*3*30)return false
            total+=diff
        }
        return total<=rgb.size*8
    }
    fun similarity(other: Signature): Double {
        val ratioDiff = abs(ratio / other.ratio - 1)
        if (ratioDiff > .05 || rgb.size != other.rgb.size || rgb.isEmpty()) return 0.0
        val diff = rgb.indices.sumOf { abs(rgb[it]-other.rgb[it]).toDouble() }
        return (1 - diff / rgb.size / 150 - ratioDiff).coerceIn(0.0,1.0)
    }
}

// Only auto-select an unambiguous page. Similar variants always remain available.
fun rank(items: List<Version>): List<Version> {
    val distinct = items.distinctBy { it.id }
    val pages = distinct.filter { it.site == "Pixiv" && it.image.isNotEmpty() }.sortedByDescending { it.score }
    val top = pages.firstOrNull()
    val ambiguous = pages.size > 1 && pages[0].score - pages[1].score < .022
    return distinct.map { v ->
        if (v.site == "Pixiv" && (v != top || ambiguous)) v.copy(score = minOf(v.score, .899)) else v
    }.sortedWith(compareByDescending<Version> { it.score >= MATCH }
        .thenByDescending { if(it.score >= MATCH) it.pixels else 0 }
        .thenByDescending { it.site=="Pixiv" && it.score>=MATCH }.thenByDescending { it.score })
}

val folderOptions = listOf("统一相册","按画师分相册","原图所在相册")
val namingOptions = listOf("网站原始文件名","画师名_作品ID_页码","作品ID_页码")
val themeOptions = listOf("跟随系统","浅色","深色")

fun cleanName(name: String) = name.replace(Regex("""[\\/:*?"<>|\p{Cntrl}]"""), "_").trim().trim('.').take(96)
fun targetName(v: Version, mode: Int, extension: String): String {
    val original = cleanName(v.image.substringBefore('?').substringAfterLast('/'))
    if (mode == 0 && original.contains('.') && original.substringAfterLast('.').lowercase() in listOf("jpg","png","jpeg","gif","webp","avif")) return original
    val id = v.pixiv.ifBlank { cleanName(v.link.substringBefore('?').trimEnd('/').substringAfterLast('/')) }
    val artist = if (mode == 1) cleanName(v.artist.ifEmpty { "未知画师" }) + "_" else ""
    return "$artist${id}_p${maxOf(v.page,0)}.$extension"
}
