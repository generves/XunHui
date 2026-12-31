package cn.xunhui.app

import android.graphics.ImageDecoder
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resumeWithException
import kotlin.coroutines.resume
import okhttp3.Credentials
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import org.jsoup.Jsoup
import java.io.File
import java.io.IOException
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import java.nio.ByteBuffer
import java.util.concurrent.TimeUnit
import java.util.concurrent.ConcurrentHashMap

data class Accounts(val sauce: String, val login: String, val key: String) {
    val hasDan get() = login.isNotBlank() && key.isNotBlank()
}

private val danId = Regex("""(?:danbooru|safebooru)\.donmai\.us/(?:posts|post/show)/(\d+)""")
private val status = Regex("""https?://(?:www\.)?(?:twitter\.com|x\.com)/[\w]+/status/\d+""")
private const val dan = "https://danbooru.donmai.us"
private const val pix = "https://www.pixiv.net"

fun pixivNumber(text: String): String? {
    val s=text.trim()
    if(s.matches(Regex("""\d{1,12}"""))) return s
    val url=s.toHttpUrlOrNull() ?: return null
    if(url.host=="i.pximg.net")return Regex("""/(\d{1,12})_p\d+""").find(url.encodedPath)?.groupValues?.get(1)
    if(url.host !in listOf("pixiv.net","www.pixiv.net"))return null
    return Regex("""/artworks/(\d{1,12})/?$""").find(url.encodedPath)?.groupValues?.get(1)
        ?: url.queryParameter("illust_id")?.takeIf { it.matches(Regex("""\d{1,12}""")) }
}

private fun JSONObject.text(field: String) = if(isNull(field)) "" else optString(field)
private fun link(site: String,url: String,artist: String="",id: String="") =
    Version(site,url,artist,"作品页",pixiv=id)

fun pixivVersions(id: String, info: String, pages: String): List<Version> {
    val meta = JSONObject(info).optJSONObject("body") ?: throw IOException("作品不可见或需要登录")
    val all = JSONObject(pages).optJSONArray("body") ?: throw IOException("无法取得作品分页")
    return (0 until all.length()).map { n ->
        val obj=all.getJSONObject(n)
        val urls=obj.getJSONObject("urls")
        Version("Pixiv","$pix/artworks/$id",meta.text("userName"),meta.text("illustTitle").ifEmpty { meta.text("title") },
            urls.text("original"),urls.text("small").ifEmpty { urls.text("regular") },
            obj.optInt("width"),obj.optInt("height"),id,n,bytes=obj.optLong("fileSize"))
    }
}

fun danVersions(post: JSONObject): List<Version> = buildList {
    val id=post.text("id")
    if (id.isEmpty()) return@buildList
    val source=post.text("source")
    val artist=post.text("tag_string_artist").replace('_',' ')
    val pid=post.text("pixiv_id").takeIf { it.toLongOrNull()?.let { n -> n>0 }==true } ?: pixivNumber(source).orEmpty()
    val page=Regex("_p(\\d+)").find(source)?.groupValues?.get(1)?.toIntOrNull() ?: -1
    val large=post.text("large_file_url")
    val thumb=if(large.substringBefore('?').substringAfterLast('.').lowercase() in listOf("webm","mp4"))
        post.text("preview_file_url") else large.ifEmpty {post.text("preview_file_url")}
    add(Version("Danbooru","$dan/posts/$id",artist,"作品 $id",post.text("file_url"),
        thumb,post.optInt("image_width"),post.optInt("image_height"),pid,page,
        bytes=post.optLong("file_size")))
    status.find(source)?.let { add(link("X",it.value,artist)) }
    if(pid.isNotEmpty()) add(link("Pixiv","$pix/artworks/$pid",artist,pid))
}

fun iqdbIds(html: String): List<String> {
    val doc=Jsoup.parse(html)
    if (doc.select(".nomatch").isNotEmpty()) return emptyList()
    val result=doc.select("a[href]").mapNotNull {
        val id=danId.find(it.attr("href"))?.groupValues?.get(1) ?: return@mapNotNull null
        val score=Regex("""(\d+)%\s*similarity""").find(it.closest("table")?.text().orEmpty())?.groupValues?.get(1)?.toIntOrNull()
        if (score!=null && score<70) null else id
    }.distinct()
    if(result.isEmpty() && !doc.text().contains("no relevant matches",true) && !doc.text().contains("no matches",true) && !doc.text().contains("% similarity",true))
        throw IOException("服务未返回可读结果，请稍后再试")
    return result.take(3)
}

internal fun originalLength(headers:okhttp3.Headers):Long {
    val type=headers["Content-Type"]?.substringBefore(';')?.lowercase()
    if(type!=null && !type.startsWith("image/") && type!="application/octet-stream")return 0L
    return headers["Content-Length"]?.toLongOrNull()?.coerceAtLeast(0) ?: 0L
}

class SauceLimit(val seconds:Long=10L):IOException("达到请求限制，稍后可重试")

fun sauceLinks(text: String): List<Version> = buildList {
    val obj=JSONObject(text)
    val header=obj.optJSONObject("header")
    if(header!=null && header.optInt("status",0)<0){
        val message=header.optString("message").lowercase()
        if("invalid" in message || "api key" in message)throw IOException("请检查 API 密钥和剩余额度")
        if(header.optInt("long_remaining",1)<=0 || "long limit" in message || "daily limit" in message)
            throw IOException("长期额度已用完，请在额度恢复后重搜")
        if(listOf("search rate","rate limit","short limit","short-term","too many requests","cooldown","too quickly","too fast","short term").any {it in message} ||
            (header.optInt("short_remaining",1)==0 && header.optInt("long_remaining",1)>0))throw SauceLimit()
        throw IOException("请检查 API 密钥和剩余额度")
    }
    val hits=obj.optJSONArray("results") ?: return@buildList
    for(i in 0 until minOf(hits.length(),6)) {
        val item=hits.getJSONObject(i)
        if(item.getJSONObject("header").optDouble("similarity",0.0)<55) continue
        val data=item.getJSONObject("data")
        val artist=data.text("member_name").ifBlank { data.text("author_name") }
        val pid=data.text("pixiv_id")
        if(pid.toLongOrNull()!=null) add(link("Pixiv","$pix/artworks/$pid",artist,pid))
        val urls=data.optJSONArray("ext_urls") ?: continue
        for(j in 0 until urls.length()){
            val src=urls.optString(j)
            pixivNumber(src)?.let {add(link("Pixiv","$pix/artworks/$it",artist,it))}
            danId.find(src)?.let {add(link("Danbooru","$dan/posts/"+it.groupValues[1],artist))}
            status.find(src)?.let {add(link("X",it.value,artist))}
        }
    }
}

object Net {
    @Volatile var usePixiv=false
    private val pausedUntil=ConcurrentHashMap<String,Long>()
    private const val SAUCE="saucenao.com"
    fun sauceDelay()=((pausedUntil[SAUCE] ?: 0L)-System.nanoTime()/1_000_000).coerceAtLeast(0L)
    private fun pauseSauce(seconds:Long){
        pausedUntil.merge(SAUCE,System.nanoTime()/1_000_000+maxOf(10L,seconds)*1000,::maxOf)
    }
    fun extendSauceCooldown(consecutive:Int){
        pauseSauce(minOf(120L,10L shl consecutive.coerceIn(0,4)))
    }
    fun restoreCooldown(retryAt:Long){
        val remaining=retryAt-System.currentTimeMillis()
        if(remaining>0)pausedUntil.merge(SAUCE,System.nanoTime()/1_000_000+remaining,::maxOf)
    }
    private val http=OkHttpClient.Builder().connectTimeout(12,TimeUnit.SECONDS).readTimeout(24,TimeUnit.SECONDS)
        .callTimeout(48,TimeUnit.SECONDS).followSslRedirects(false).build()
    private val pixivClient=http.newBuilder().cookieJar(PixivCookies).followRedirects(false).build()

    private class SessionExpired:IOException()
    suspend fun checkLogin():Boolean = try {
        call(request("$pix/ajax/user/extra"),verify=true){response->
            val reply=JSONObject(response.body?.string() ?: throw IOException("空响应"))
            !reply.optBoolean("error",true) && !reply.isNull("body")
        }
    } catch (_:SessionExpired){false}

    private fun request(url: String): Request.Builder {
        val u=url.toHttpUrlOrNull() ?: throw IOException("没有可用地址")
        if(!u.isHttps || !(u.host in listOf("iqdb.org","saucenao.com","www.pixiv.net","i.pximg.net","pbs.twimg.com") ||
                u.host.endsWith(".donmai.us"))) throw IOException("非受支持的图片来源")
        return Request.Builder().url(u).header("User-Agent","XunHui/0.7 Android").apply {
            if(u.host=="i.pximg.net" || u.host=="www.pixiv.net") header("Referer","$pix/")
        }
    }
    private suspend fun <T> call(req: Request.Builder, verify:Boolean=false, read: (okhttp3.Response)->T): T {
        val query=req.build()
        val host=query.url.host
        if(host==SAUCE && sauceDelay()>0)throw SauceLimit(0)
        if(host!=SAUCE)pausedUntil[host]?.let {delay(it-System.nanoTime()/1_000_000)}
        currentCoroutineContext().ensureActive()
        val client=if((verify || usePixiv) && pixivResource(query.url))pixivClient else http
        return suspendCancellableCoroutine { cont ->
            val request=client.newCall(query)
            if(verify)request.timeout().timeout(12,TimeUnit.SECONDS)
            cont.invokeOnCancellation { request.cancel() }
            request.enqueue(object:okhttp3.Callback {
              override fun onFailure(call:okhttp3.Call,e:IOException){cont.resumeWithException(e)}
              override fun onResponse(call:okhttp3.Call,response:okhttp3.Response) {
                val value=try {
                    response.use { r ->
                        if(verify && (r.code==400 || r.code==401))throw SessionExpired()
                        if(!r.isSuccessful) throw IOException(when(r.code) {
                            401 -> "需登录或密钥无效"
                            403 -> "访问受限 (403)"
                            429 -> {
                                val retry=r.header("Retry-After")?.toLongOrNull() ?:
                                    r.headers.getDate("Retry-After")?.let { (it.time-System.currentTimeMillis()+999)/1000 } ?: 10L
                                if(host==SAUCE)throw SauceLimit(retry.coerceIn(10,Long.MAX_VALUE/2000))
                                val seconds=retry.coerceIn(1,300)
                                pausedUntil[host]=System.nanoTime()/1_000_000+seconds*1000
                                "已达到请求限制，暂停该站点 $seconds 秒"
                            }
                            404 -> "作品不可用"
                            else -> "HTTP ${r.code}"
                        })
                        read(r)
                    }
                }catch(e:Exception){cont.resumeWithException(e);return}
                cont.resume(value)
              }
            })
        }
    }

    private val sizeRequests=Semaphore(3)
    suspend fun originalSize(url:String):Long = sizeRequests.withPermit {
        originalSizes[url]?.let {return@withPermit it}
        try {
            call(request(url).head().header("Accept-Encoding","identity")) { response->
                originalLength(response.headers)
            }.also {if(it>0)originalSizes.put(url,it)}
        }catch(e:CancellationException){throw e}
        catch(_:IOException){0L}
    }
    private suspend fun bytes(req: Request.Builder,maxBytes: Int): ByteArray = call(req) { response ->
        val input=response.body?.byteStream() ?: throw IOException("空响应")
        val out=java.io.ByteArrayOutputStream()
        val buf=ByteArray(16384)
        while(true){
            val n=input.read(buf)
            if(n<0)break
            if(out.size()+n>maxBytes)throw IOException("响应超出大小限制")
            out.write(buf,0,n)
        }
        out.toByteArray()
    }
    suspend fun preview(url: String,side: Int) = decode(ImageDecoder.createSource(ByteBuffer.wrap(bytes(request(url),12_000_000))),side)
    suspend fun download(url: String,file: File) = call(request(url)) { response ->
        val input=response.body?.byteStream() ?: throw IOException("空响应")
        file.outputStream().use { dest ->
            val buf=ByteArray(65536)
            while(true) {
                val n=input.read(buf)
                if(n<0)break
                dest.write(buf,0,n)
                if(dest.channel.position()>150_000_000L)throw IOException("单张图片超过 150 MB")
            }
        }
    }
    private suspend fun text(url: String,auth: Accounts?=null,form: MultipartBody?=null): String {
        val req=request(url)
        if(auth?.hasDan==true && url.startsWith("$dan/"))req.header("Authorization",Credentials.basic(auth.login,auth.key))
        if(form!=null)req.post(form)
        return String(bytes(req,5_000_000),Charsets.UTF_8)
    }

    private fun form(file: ByteArray,field: String="file")=MultipartBody.Builder().setType(MultipartBody.FORM)
        .addFormDataPart(field,"preview.jpg",file.toRequestBody("image/jpeg".toMediaType()))

    internal suspend fun find(sample:SearchSample, accounts: Accounts, manual: String="", sauceOnly:Boolean=false,gif:Boolean=false): Matches {
        val jpeg=sample.jpeg
        var limited=false
        val hits=mutableListOf<Version>()
        val warnings=mutableListOf<String>()
        val postIds=linkedSetOf<String>()
        suspend fun attempt(site: String, action: suspend () -> Unit) {
            currentCoroutineContext().ensureActive()
            try { action() }
            catch (e: CancellationException){ throw e }
            catch (e:SauceLimit){
                if(e.seconds>0)pauseSauce(e.seconds)
                limited=true
                warnings.add("SauceNAO · 达到请求限制")
            }
            catch (e: Exception){ warnings.add("$site · "+if(e.javaClass==IOException::class.java) e.message else "服务未响应或返回异常") }
        }
        if(manual.isNotBlank()){
            val pid=pixivNumber(manual)
            val post=danId.find(manual)?.groupValues?.get(1)
            when {
                pid!=null -> hits.add(link("Pixiv","$pix/artworks/$pid",id=pid))
                post!=null -> postIds.add(post)
                else -> throw IOException("请提供 Pixiv 作品 ID、作品链接或 Danbooru 帖子链接")
            }
        } else {
            if(accounts.sauce.isNotBlank()) attempt("SauceNAO") {
                val body=form(jpeg).addFormDataPart("api_key",accounts.sauce)
                    .addFormDataPart("output_type","2").addFormDataPart("db","999").addFormDataPart("numres","6")
                hits.addAll(sauceLinks(text("https://saucenao.com/search.php",form=body.build())))
                hits.mapNotNullTo(postIds) { danId.find(it.link)?.groupValues?.get(1) }
            }
            if(!sauceOnly)if(accounts.hasDan) attempt("Danbooru"){
                val res=JSONArray(text("$dan/iqdb_queries.json",accounts,form(jpeg,"search[file]").build()))
                for(i in 0 until minOf(res.length(),3)){
                    val row=res.getJSONObject(i)
                    if(row.optDouble("score",0.0)<70.0)continue
                    val post=row.optJSONObject("post")
                    if(post!=null && post.has("file_url")) hits.addAll(danVersions(post))
                    else row.text("post_id").takeIf {it.isNotBlank()}?.let(postIds::add)
                }
            } else attempt("IQDB"){
                val html=text("https://iqdb.org/",form=form(jpeg).addFormDataPart("service[]","1").build())
                postIds.addAll(iqdbIds(html))
            }
        }
        for(id in postIds.take(3)) {
            val page="$dan/posts/$id"
            if(hits.any { it.link==page && it.image.isNotBlank() }) continue
            if(hits.none { it.link==page })hits.add(link("Danbooru",page))
            attempt("Danbooru"){
                val versions=danVersions(JSONObject(text("$page.json",accounts)))
                hits.removeAll { it.link==page }
                hits.addAll(versions)
            }
        }
        val chosen=hits.firstOrNull { it.pixiv.isNotEmpty() }?.pixiv
        if(chosen!=null) attempt("Pixiv"){
            val url="$pix/ajax/illust/$chosen"
            val records=pixivVersions(chosen,text(url),text("$url/pages"))
            if(records.isNotEmpty()){
                hits.removeAll {it.site=="Pixiv" && it.pixiv==chosen}
                hits.addAll(records)
            }
        }
        val scored=mutableListOf<Version>()
        val hint=hits.firstOrNull { it.site=="Danbooru" && it.pixiv==chosen && it.page>=0 }?.page
        var failed=0
        for(v in hits.distinctBy {it.id}){
            currentCoroutineContext().ensureActive()
            if(v.thumb.isEmpty() || (v.site=="Pixiv" && v.page>=24 && v.page!=hint)){
                scored.add(v);continue
            }
            val score=try {
                val remote=preview(v.thumb,256).signature()
                if(gif)sample.signatures.maxOf {it.gifSimilarity(remote)} else sample.signatures.first().similarity(remote)
            }catch(e:CancellationException){throw e}
            catch (_:Exception){failed++;0.0}
            scored.add(v.copy(score=score))
        }
        if(hits.count {it.site=="Pixiv"}>24)warnings.add("仅自动核对前 24 页和已知来源页，其余可手选")
        if(failed>0)warnings.add("有 $failed 张预览未能核对")
        return Matches(rank(scored),warnings.distinct(),limited)
    }
}
