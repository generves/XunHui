package cn.xunhui.app

const val RETRY_ALBUM="@retry"
const val NO_RESULTS_NAME="未找到结果"
fun artistAlbum(name:String)=if(name.isBlank())RETRY_ALBUM else "@artist:"+name.trim()
fun albumName(id:String)=id.trimEnd('/').substringAfterLast('/').ifBlank { "其他图片" }

data class AlbumIndex(val names:Map<String,String> = emptyMap(),
                      val members:Map<String,Set<String>> = emptyMap()){
    fun groups(photos:List<Photo>):Map<String,List<Photo>> {
        val grouped=names.mapValues {mutableListOf<Photo>()}
        for(p in photos)members[p.key]?.forEach {id->grouped[id]?.add(p)}
        return grouped
    }
}

fun selectedPhotos(groups:Map<String,List<Photo>>,ids:Set<String>,fine:Map<String,Set<String>> = emptyMap())=
    ids.flatMap {id->
        val keys=fine[id]
        groups[id].orEmpty().filter {keys==null || it.key in keys}
    }.distinctBy {it.key}.sortedByDescending {it.added}
