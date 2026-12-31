package cn.xunhui.app

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import androidx.core.graphics.createBitmap
import androidx.core.net.toUri
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import java.io.IOException
import kotlin.math.abs

// A largely blank frame can look similar to many unrelated thumbnails.
internal fun Signature.detail():Double {
    val sums=IntArray(3)
    for(i in rgb.indices)sums[i%3]+=rgb[i]
    val means=IntArray(3){sums[it]/(rgb.size/3)}
    return rgb.indices.sumOf {abs(rgb[it]-means[it%3])}.toDouble()/rgb.size
}

internal fun Signature.gifSimilarity(other:Signature):Double {
    val score=similarity(other)
    if(score<MATCH)return 0.0
    val contrast=minOf(detail(),other.detail())
    val diff=rgb.indices.sumOf {abs(rgb[it]-other.rgb[it])}.toDouble()/rgb.size
    return if(contrast>=8.0 && diff<=contrast*.25)score else 0.0
}

internal fun Matches.checkedGif():Matches {
    val verified=items.filter {it.score>=MATCH}
    val ids=verified.map {it.pixiv}.filter {it.isNotBlank()}.distinct()
    val artists=verified.map {it.artist.trim()}.filter {it.isNotBlank()}.distinct()
    val conflict=ids.size>1 || (artists.size>1 && verified.any {it.pixiv.isBlank()})
    if(verified.isEmpty() || conflict)return copy(items=emptyList(),
        warnings=if(sauceLimited)warnings else (warnings+"GIF 未找到可靠匹配，未自动指定画师").distinct())
    return copy(items=verified)
}

internal data class SearchSample(val jpeg:ByteArray,val signatures:List<Signature>)
private val gifDecoder=Semaphore(1)

@Suppress("DEPRECATION")
internal suspend fun Context.searchSample(p:Photo):SearchSample {
    if(!p.gif){
        val image=bitmap(p.uri,768)
        return SearchSample(image.previewBytes(),listOf(image.signature()))
    }
    return gifDecoder.withPermit {
        val movie=contentResolver.openInputStream(p.uri.toUri())?.use {android.graphics.Movie.decodeStream(it)}
            ?: throw IOException("无法解码 GIF，未自动指定画师")
        val scale=minOf(1f,768f/maxOf(movie.width(),movie.height()))
        val frame=createBitmap((movie.width()*scale).toInt().coerceAtLeast(1),
            (movie.height()*scale).toInt().coerceAtLeast(1))
        val canvas=Canvas(frame).apply {scale(scale,scale)}
        val signatures=mutableListOf<Signature>()
        var best:ByteArray?=null
        var detail=0.0
        val count=if(movie.duration()>0)8 else 1
        repeat(count){i->
            currentCoroutineContext().ensureActive()
            movie.setTime((movie.duration().toLong()*i/count).toInt())
            frame.eraseColor(Color.WHITE)
            movie.draw(canvas,0f,0f)
            val signature=frame.signature()
            val score=signature.detail()
            if(score>=8.0){
                signatures.add(signature)
                if(score>detail){best=frame.previewBytes();detail=score}
            }
        }
        SearchSample(best ?: throw IOException("GIF 画面信息不足，未自动指定画师"),signatures)
    }
}
