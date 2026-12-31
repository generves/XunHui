package cn.xunhui.app

import android.app.Application
import android.net.Uri
import androidx.compose.runtime.*
import androidx.core.content.edit
import androidx.core.net.toUri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.google.gson.Gson
import kotlinx.coroutines.*
import java.io.File
import java.io.IOException
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.ConcurrentHashMap

internal suspend fun searchBatch(size:Int, run:suspend (Int)->Unit) = coroutineScope {
    val next=AtomicInteger()
    repeat(minOf(size,3)){
        launch {
            while(isActive){
                val i=next.getAndIncrement()
                if(i>=size)break
                run(i)
            }
        }
    }
}

class AppState(val app: Application): AndroidViewModel(app) {
    private val db=History(app)
    private val prefs=app.getSharedPreferences("settings",0)
    private val secrets=Secrets(app)
    var theme by mutableIntStateOf(prefs.getInt("theme",0))
    var primary by mutableIntStateOf(prefs.getInt("primary",0))
    var secondary by mutableIntStateOf(prefs.getInt("secondary",1))
    var columns by mutableIntStateOf(prefs.getInt("columns",6))
    var folder by mutableIntStateOf(prefs.getInt("folder",0))
    var naming by mutableIntStateOf(prefs.getInt("naming",0))
    var albums by mutableStateOf(prefs.getStringSet("chosenAlbums",emptySet()).orEmpty().toSet())
    var mode by mutableIntStateOf(if(albums.isEmpty())0 else prefs.getInt("mode",0))
    var settings by mutableStateOf(false)
    var loggingIn by mutableStateOf(false)
    var openedAlbum by mutableStateOf<String?>(null)
    var adding by mutableStateOf(false)
    var fine by mutableStateOf<Map<String,Set<String>>>(emptyMap())
    var classifyIds by mutableStateOf<Set<String>>(emptySet())
    var importing by mutableStateOf(false)
    var editing by mutableStateOf<Photo?>(null)
    var albumIndex by mutableStateOf(AlbumIndex())
        private set
    var artists by mutableStateOf<Map<String,ArtistInfo>>(emptyMap())
        private set
    fun info(p:Photo)=artists[p.key] ?: ArtistInfo()
    private val gson=Gson()
    internal var paused by mutableStateOf(prefs.getString("paused",null)?.let { gson.fromJson(it,PausedLookup::class.java) })
        private set
    init {paused?.let {Net.restoreCooldown(it.retryAt)}}
    private fun savePaused(batch:PausedLookup?){
        paused=batch
        prefs.edit { putString("paused",batch?.let {gson.toJson(it)}) }
    }
    fun dismissPaused(){savePaused(null)}
    fun resumeLookup(){
        val batch=paused ?: return
        if(busy)return
        val keys=batch.keys.toSet()
        val available=(vault.asSequence()+shared.asSequence()).filter {it.key in keys}.associateBy {it.key}
        val photos=batch.keys.mapNotNull {available[it]}
        if(photos.isEmpty()){error="未能读取待处理图片，请检查相册权限或重新分享图片";return}
        if(photos.size<keys.size)notice="有 ${keys.size-photos.size} 张图片已移除或无法访问"
        loading?.cancel()
        if(batch.classify){screen=0;switchMode(2)} else screen=1
        work {lookup(photos,fresh=batch.fresh,classify=batch.classify,resuming=batch)}
    }
    var sauceCount by mutableIntStateOf(0)
    private var retryChoice:CompletableDeferred<Boolean>?=null
    fun decideSauce(retry:Boolean){retryChoice?.complete(retry)}
    var replacementIssues by mutableStateOf<Map<String,String>>(emptyMap())
    var trashBusy by mutableStateOf(false)
    val pixiv=PixivSession(app)
    private val accountCache=ConcurrentHashMap<String,Matches>()
    var replaceAfterDownload by mutableStateOf<Boolean?>(null)
    var screen by mutableIntStateOf(0)
    var notice by mutableStateOf("")
    var error by mutableStateOf("")
    var status by mutableStateOf("")
    val busy get() = status.isNotBlank()
    private var task: Job?=null

    private var vault by mutableStateOf<List<Photo>>(emptyList())
    var shared by mutableStateOf<List<Photo>>(emptyList())
    var shown by mutableStateOf<List<Photo>>(emptyList())
    var selection by mutableStateOf(Selection())
    private var marked by mutableStateOf<Map<String,Mark>>(emptyMap())
    var focus by mutableStateOf<Focus?>(null)
    var trashUris=emptyList<String>()
    var approvedReplacements=emptyList<Saved>()
    private var editedPair:Pair<Photo,Photo>?=null
    fun resetTrash(){
        approvedReplacements=emptyList()
        editedPair=null
        trashBusy=false
        trashUris=emptyList()
    }
    var firstScan by mutableStateOf(false)
    private var initialized=false
    private var checkpoint=0L
    private var latest=0L
    private var origin=0L
    var waiting by mutableStateOf<List<Photo>>(emptyList())
    var found by mutableStateOf<List<Found>>(emptyList())
    var saved by mutableStateOf<List<Saved>>(emptyList())
    var trashed by mutableStateOf<Set<String>>(emptySet())
    private var loading: Job?=null
    var albumGroups by mutableStateOf<Map<String,List<Photo>>>(emptyMap())
        private set
    var folders by mutableStateOf<Map<String,List<Photo>>>(emptyMap())
        private set
    val queue get()=shown.filterIndexed { i,_ -> i in selection }
    fun mark(p:Photo)=marked[p.key] ?: if(p.owned)Mark.SAVED else Mark.NONE

    fun changeMarks(value:Mark) {
        val changes=queue.associate { it.key to value }
        loading?.cancel()
        viewModelScope.launch {
            try {
                val updates=changes.mapValues {(key,_)->(artists[key] ?: ArtistInfo()).copy(cleared=value==Mark.NONE)}
                withContext(Dispatchers.IO){db.setMarks(changes);db.putInfo(updates)}
                artists=artists+updates
                marked=marked+changes
                updateWaiting()
                notice=if(value==Mark.NONE)"已清除 ${changes.size} 张图片的标记" else "已标记 ${changes.size} 张为「${value.label}」"
            } catch (_:Exception){error="标记未能保存"}
        }
    }

    fun trashComplete() {
        val requested=trashUris
        val matches=approvedReplacements.associateBy {it.old.uri}
        val edits=editedPair
        loading?.cancel()
        viewModelScope.launch {
            try {
                val states=withContext(Dispatchers.IO){requested.associateWith {app.isTrashed(it)}}
                val removed=confirmedTrashed(states)
                trashed=trashed+removed
                val failed=states.filterValues {it!=true}.mapValues {(_,v)->
                    if(v==false)"系统未移入回收站，可再次移除" else "无法确认回收站状态，请核对系统相册"
                }
                replacementIssues=(replacementIssues-removed)+failed
                if(matches.isNotEmpty())withContext(Dispatchers.IO){
                    for(uri in removed)matches[uri]?.let {db.copyMembership(it.old,it.new)}
                }
                val replaced=matches.values.filter {it.old.uri in removed}.associate {it.old.key to it.new.key}.toMutableMap()
                if(edits!=null && edits.first.uri in removed)replaced[edits.first.key]=edits.second.key
                fine=fine.mapValues {(_,keys)->keys.mapTo(mutableSetOf()){replaced[it] ?: it}}
                shared=shared.filterNot {it.uri in removed}
                if(mode==3){shown=shared;selection=Selection()}
                val originals=if(matches.isEmpty())requested else saved.map {it.old.uri}
                notice=removalSummary(originals,trashed)+if(matches.isEmpty())"图片" else "旧图"
                if(failed.isNotEmpty())error=notice+"。另有 ${failed.size} 张未确认，请检查后重试。"
            } catch (_:Exception){error="回收站结果未能完整读取，请核对系统相册"}
            finally {resetTrash();scan(true)}
        }
    }

    fun remember() {
        prefs.edit {
            putInt("theme",theme); putInt("columns",columns); putInt("folder",folder); putInt("naming",naming)
            putInt("primary",primary);putInt("secondary",secondary)
            putInt("mode",if(mode==1)1 else 0); putStringSet("chosenAlbums",albums-fine.keys)
        }
    }

    fun accounts()=Accounts(secrets.get("sauce"),prefs.getString("login","").orEmpty(),secrets.get("dan"))
    fun clearAccountResults(){
        accountCache.clear()
        clearPreviews()
        focus=null
        found=emptyList()
        screen=0
    }
    fun saveAccounts(sauce: String, login: String, dan: String) {
        try {
            secrets.set("sauce",sauce.trim());secrets.set("dan",dan.trim())
            prefs.edit { putString("login",login.trim()) }
            notice="搜图设置已保存"
        } catch (_: Exception){error="系统密钥库不可用，无法保存密钥"}
    }

    fun scan(force: Boolean=false) {
        if(busy || trashBusy)return
        loading?.cancel()
        loading=viewModelScope.launch {
            try {
                val version=app.mediaVersion()
                val generation=app.generation()
                val (photos,states,index)=withContext(Dispatchers.IO) {
                    val images=app.photos(db.downloads())
                    db.invalidateOldGifs(images)
                    Triple(images,db.statuses(images) to db.artistInfo(),db.albumIndex())
                }
                if(!prefs.contains("version")){
                    firstScan=true
                    prefs.edit { putString("version",version); putLong("origin",generation); putLong("last",generation) }
                } else if(prefs.getString("version","")!=version){
                    prefs.edit { putString("version",version); putLong("origin",0); putLong("last",0) }
                    notice="系统图库已重建，请核对新增范围"
                }
                latest=generation
                checkpoint=prefs.getLong("last",0)
                origin=prefs.getLong("origin",0)
                marked=states.first
                artists=states.second
                val changed=vault!=photos
                vault=photos
                if(changed)folders=photos.groupBy {it.path}
                val albumsChanged=albumIndex!=index
                albumIndex=index
                if(changed || albumsChanged || force)albumGroups=index.groups(photos)
                albums=albums.intersect(index.names.keys)
                val stale=fine.keys.filter {id->albumGroups[id].orEmpty().none {it.key in fine[id].orEmpty()}}.toSet()
                albums=albums-stale
                fine=fine-stale
                updateWaiting()
                if(mode!=3 && (changed || albumsChanged || !initialized || force)){
                    val id=openedAlbum
                    if(id!=null && id in index.names)openAlbum(id,adding)
                    else if(!importing)switchMode(mode)
                }
                initialized=true
            } catch (e: CancellationException) {throw e}
            catch (_: Exception){error="图库读取失败，请检查照片权限或从系统相册分享图片"}
        }
    }

    private fun updateWaiting() {
        waiting=vault.filter { p -> p.generation>origin && p.generation<=checkpoint && mark(p).pending }
    }

    fun switchMode(m: Int) {
        openedAlbum=null
        importing=false
        adding=false
        mode=m
        shown=when(m){
            0->vault
            3->shared
            else->emptyList()
        }
        selection=when(m){
            0->Selection.from(shown.indices.filter {i->shown[i].generation>checkpoint && mark(shown[i]).pending})
            3->Selection(0,shown.lastIndex)
            else->Selection()
        }
        remember()
    }
    fun openAlbum(id:String,pick:Boolean=false){
        openedAlbum=id
        adding=pick
        val existing=albumIndex.members
        shown=if(pick)vault.filterNot {id in existing[it.key].orEmpty()} else albumGroups[id].orEmpty()
        val keys=fine[id]
        selection=if(mode==1 && id in albums)
            Selection.from(shown.indices.filter {keys==null || shown[it].key in keys}) else Selection()
    }
    fun backAlbum(){
        val id=openedAlbum
        when{
            importing->importing=false
            adding && id!=null->openAlbum(id)
            id!=null->switchMode(mode)
            else->switchMode(0)
        }
    }
    fun applyFine(id:String){
        val keys=queue.mapTo(mutableSetOf()){it.key}
        fine=if(keys.isEmpty())fine-id else fine+(id to keys)
        albums=if(keys.isEmpty())albums-id else albums+id
        switchMode(1)
    }
    private fun changeAlbum(message:String,after:()->Unit={},action:()->Unit){
        loading?.cancel()
        work {
            status="正在更新相册"
            albumIndex=withContext(Dispatchers.IO){action();db.albumIndex()}
            albumGroups=albumIndex.groups(vault)
            albums=albums.intersect(albumGroups.keys)
            classifyIds=classifyIds.intersect(albumGroups.keys)
            fine=fine.filterKeys {it in albumGroups}
            remember()
            after()
            notice=message
        }
    }
    fun newAlbum(name:String,photos:List<Photo> = emptyList()){
        val id="@user:"+java.util.UUID.randomUUID()
        changeAlbum(if(photos.isEmpty())"已新建「$name」" else "已加入「$name」"){
            db.editAlbum(id,name)
            db.members(id,photos,true)
        }
    }
    fun renameAlbum(id:String,name:String)=changeAlbum("已修改相册名称"){db.editAlbum(id,name)}
    fun deleteAlbum(id:String)=changeAlbum("相册已删除，原图已保留",{switchMode(2)}){db.removeAlbum(id)}
    fun importAlbums(folders:Map<String,List<Photo>>)=changeAlbum("已导入 ${folders.size} 个相册",{importing=false}){
        db.importAlbums(folders)
    }
    fun members(id:String,photos:List<Photo>,add:Boolean){
        changeAlbum(if(add)"已加入「${albumIndex.names[id]}」" else "已移出 ${photos.size} 张，原图已保留",{
            if(openedAlbum==id)openAlbum(id)
        }){db.members(id,photos,add)}
    }
    fun editArtist(p:Photo,name:String){
        val value=info(p).copy(name=name.trim(),manual=name.isNotBlank())
        val grouped=albumIndex.members[p.key].orEmpty().any {it==RETRY_ALBUM || it.startsWith("@artist:")}
        changeAlbum("画师信息已更新",{
            artists=artists+(p.key to value)
            if(grouped)openedAlbum?.let {openAlbum(it,adding)}
        }){
            db.putInfo(mapOf(p.key to value))
            if(grouped)db.classify(mapOf(p.key to value.name))
        }
    }
    fun showWaiting(){
        val keys=waiting.mapTo(hashSetOf()) {it.key}
        selection=Selection.from(shown.indices.filter {shown[it].key in keys})
    }
    fun receiveShared(uris: List<Uri>) {
        if(uris.isEmpty())return
        if(busy){notice="请先结束当前任务";return}
        viewModelScope.launch {
            val items=withContext(Dispatchers.IO){uris.distinct().mapNotNull {app.imported(it)}.distinctBy { it.key }.sortedByDescending {it.added}}
            if(items.isEmpty()){error="未能读取这些图片，请从系统相册重新选取";return@launch}
            marked=withContext(Dispatchers.IO){db.invalidateOldGifs(items);db.statuses(items)}
            artists=withContext(Dispatchers.IO){db.artistInfo()}
            focus=null
            screen=0;settings=false;loggingIn=false
            shared=items
            switchMode(3)
        }
    }

    private fun work(action:suspend ()->Unit) {
        if(busy)return
        task=viewModelScope.launch {
            try {action()}
            catch (_: CancellationException) { notice="任务已停止，已完成的结果会保留" }
            catch (e: Exception) {error=e.message ?: "处理失败"}
            finally {status="";updateWaiting()}
        }
    }
    fun cancel(){ task?.cancel() }

    private suspend fun askSauce(count:Int):Boolean{
        val decision=CompletableDeferred<Boolean>()
        retryChoice=decision
        sauceCount=count
        return try {decision.await()} finally {sauceCount=0;retryChoice=null}
    }

    private suspend fun waitSauce(remaining:Int,consecutive:Int){
        if(consecutive>0)Net.extendSauceCooldown(consecutive)
        val label="正在查找 · 剩余 $remaining 张"
        while(true){
            val ms=Net.sauceDelay()
            if(ms==0L)break
            status="$label · 冷却 ${(ms+999)/1000} 秒"
            delay(minOf(1000L,ms))
        }
        status="$label · SauceNAO"
    }

    private suspend fun lookup(photos:List<Photo>,manual:String="",fresh:Boolean=false,
                               classify:Boolean=false,resuming:PausedLookup?=null){
        val waiting=resuming?.limited.orEmpty()
        val list=if(classify)photos.filter {info(it).name.isBlank() || it.key in waiting} else photos
        val queue=LookupQueue(list.size,list.indices.filter {list[it].key in waiting}.toSet(),
            resuming!=null && (resuming.approved || waiting.size==resuming.keys.size))
        val auth=accounts()
        val signedIn=pixiv.enabled
        status="正在查找 · 剩余 ${list.size} 张"
        val ordered=if(classify)emptyList() else (found.map{it.photo}+list).distinctBy {it.key}.sortedByDescending {it.added}
        val hits=if(classify)mutableMapOf() else found.associateBy {it.photo.key}.toMutableMap()
        var completed=0
        suspend fun one(index:Int,sauceOnly:Boolean):Boolean{
            val p=list[index]
            val previous=mark(p)
            val result=withContext(Dispatchers.IO) {
                val cached=when {
                    !sauceOnly && (fresh || manual.isNotBlank() || previous==Mark.RETRY) -> null
                    signedIn -> accountCache[p.key]
                    else -> db.read(p)
                }
                val prior=if(sauceOnly)cached?.takeIf {it.sauceLimited} ?: Matches() else null
                if(!sauceOnly && cached!=null && !cached.sauceLimited)return@withContext cached
                try {
                    val sample=app.searchSample(p)
                    val res=Net.find(sample,auth,manual,sauceOnly,p.gif)
                    val merged=prior?.afterSauce(res) ?: res
                    if(p.gif)merged.checkedGif() else merged
                }catch(e:CancellationException){throw e}
                catch(e:Exception){
                    val fail=Matches(warnings=listOf(if(e.javaClass==IOException::class.java)e.message.orEmpty() else "图片无法读取，请检查权限"))
                    prior?.afterSauce(fail) ?: fail
                }
            }
            if(sauceOnly && result.sauceLimited)return true
            val updated=if(p.gif && result.sauceLimited)info(p) else info(p).merge(result,p)
            val mark=when {
                updated.cleared->Mark.NONE
                result.items.isNotEmpty() || previous.pending->result.mark(p,previous)
                else->previous
            }
            withContext(Dispatchers.IO){
                db.putInfo(mapOf(p.key to updated))
                if(signedIn){
                    if(result.items.isNotEmpty() || result.sauceLimited)accountCache[p.key]=result
                    db.setMarks(mapOf(p.key to mark))
                }else db.record(p,result,mark)
            }
            artists=artists+(p.key to updated)
            marked=marked+(p.key to mark)
            if(!classify){
                val old=hits[p.key]
                if(fresh && !sauceOnly && result.items.isEmpty() && !old?.result?.items.isNullOrEmpty()){
                    if(!result.sauceLimited)error=result.warnings.joinToString("；").ifBlank {"未找到其他来源，保留原结果"}
                }else {
                    val resolved=result.withOriginalSizes(p) { url->
                        withTimeoutOrNull(6000L){Net.originalSize(url)} ?: 0L
                    }
                    hits[p.key]=Found(p,resolved)
                    found=ordered.mapNotNull {hits[it.key]}
                }
            }
            if(!result.sauceLimited)completed++
            status="正在查找 · 剩余 ${list.size-completed} 张"
            return result.sauceLimited
        }
        try {
            if(signedIn && list.isNotEmpty())verifyAccount()
            queue.run(::askSauce,::waitSauce,::one)
        } finally {
            val pending=queue.pending.map {list[it].key}
            if(pending.isNotEmpty() && manual.isBlank()){
                savePaused(PausedLookup(pending,queue.limited.mapTo(mutableSetOf()){list[it].key},queue.approved,classify,fresh,
                    System.currentTimeMillis()+Net.sauceDelay()))
            }else if(resuming!=null)savePaused(null)
            if(classify){
                val unfinished=pending.toSet()
                val names=photos.filterNot {it.key in unfinished}.associate {it.key to info(it).name}
                if(names.isNotEmpty())withContext(NonCancellable){
                    status="正在整理画师相册"
                    albumIndex=withContext(Dispatchers.IO){db.classify(names);db.albumIndex()}
                    albumGroups=albumIndex.groups(vault)
                    classifyIds=emptySet()
                    val missing=names.values.count {it.isBlank()}
                    val count=names.values.filter {it.isNotBlank()}.distinct().size
                    notice="已分类至 $count 个画师相册 · 未找到结果 $missing 张"
                }
            }
        }
    }

    fun classify(photos:List<Photo>){
        if(photos.isEmpty() || busy)return
        loading?.cancel()
        work {lookup(photos,fresh=true,classify=true)}
    }

    fun search(list: List<Photo>,manual: String="",retry: Boolean=false) {
        if(list.isEmpty() || busy)return
        loading?.cancel()
        val replace=screen==1 && (retry || manual.isNotBlank())
        if(!replace){
            found=emptyList()
            saved=emptyList()
            if(mode==0 && initialized && manual.isBlank()){
                checkpoint=latest
                prefs.edit { putLong("last",checkpoint) }
                firstScan=false
                updateWaiting()
            }
        }
        screen=1
        work {lookup(list,manual,replace)}
    }

    fun setFound(f: Found){found=found.map{if(it.photo.key==f.photo.key)f else it}}
    val chosen get()=found.flatMap { f -> f.result.items.filter { it.id in f.selected }.map { f.photo to it } }
    fun download(replace:Boolean=false){
        val jobs=chosen
        if(jobs.isEmpty()||busy)return
        val saveDir=folder
        val saveName=naming
        saved=emptyList()
        replacementIssues=emptyMap()
        replaceAfterDownload=null
        work {
            val failures=mutableListOf<String>()
            status="正在保存 0 / ${jobs.size}"
            if(pixiv.enabled && jobs.any{it.second.site=="Pixiv"})verifyAccount()
            for((n,pair) in jobs.withIndex()) {
                val (old,v)=pair
                status="正在保存 ${n+1} / ${jobs.size}"
                val previous=mark(old)
                try {
                    val priorArtist=info(old)
                    val result=withContext(Dispatchers.IO) {
                        val tmp=File.createTempFile("download",".part",app.cacheDir)
                        try {
                            Net.download(v.image,tmp)
                            ensureActive()
                            val artist=if(priorArtist.manual)priorArtist.name else v.artist.ifBlank{priorArtist.name}
                            app.saveImage(old,v.copy(artist=artist),tmp,saveDir,saveName).also {
                                db.saved(it,previous)
                                db.putInfo(mapOf(it.new.key to ArtistInfo(artist,manual=priorArtist.manual,better=it.newMark==Mark.SMALLER)))
                            }
                        } finally {tmp.delete()}
                    }
                    artists=artists+(result.new.key to ArtistInfo(if(priorArtist.manual)priorArtist.name else v.artist.ifBlank{priorArtist.name},
                        manual=priorArtist.manual,better=result.newMark==Mark.SMALLER))
                    saved=saved+result
                    marked=marked+mapOf(old.key to result.originalMark(previous),result.new.key to result.newMark)
                } catch(e: CancellationException){throw e}
                catch(e:Exception){failures.add(v.site+" · "+(if(e.javaClass==IOException::class.java)e.message else "无法保存，请检查网络或相册权限"))}
            }
            if(saved.isNotEmpty()){
                screen=2
                if(removable().isNotEmpty())replaceAfterDownload=replace
            }
            if(failures.isNotEmpty())error="有 ${failures.size} 张未保存。"+failures.distinct().joinToString("；").take(240)
        }
    }
    private suspend fun verifyAccount(){
        try {pixiv.requireValid()}
        catch (e:CancellationException){throw e}
        catch (_:Exception){
            if(!pixiv.enabled){
                clearAccountResults()
                throw IOException("Pixiv 登录已失效，请在设置中重新登录，或再次搜索公开内容")
            }
            notice="暂时无法验证 Pixiv 登录，将继续使用现有会话查询可访问的内容"
        }
    }
    fun saveEdit(p:Photo,turns:Int,crop:androidx.compose.ui.geometry.Rect,replace:Boolean,trash:(List<Uri>)->Unit){
        loading?.cancel()
        work {
            status="正在保存编辑结果"
            try{
                val replacement=withContext(Dispatchers.IO){
                    val new=app.editImage(p,turns,crop,replace)
                    db.copyMembership(p,new)
                    db.putInfo(mapOf(new.key to info(p).copy(better=false,cleared=false)))
                    db.setMarks(mapOf(new.key to Mark.SAVED))
                    new.takeIf {replace && new.uri!=p.uri && app.currentImage(new) && app.currentImage(p)}
                }
                if(replacement!=null){
                    editedPair=p to replacement
                    trash(listOf(p.uri.toUri()))
                }
                else notice=if(replace)"已保存副本，未能核对原图，已保留两张图片" else "已另存为副本"
            }finally{
                editing=null
                status=""
                scan(true)
            }
        }
    }
    fun toGallery() {
        if(busy)return
        replaceAfterDownload=null
        screen=0;settings=false
        if(mode!=3){ if(openedAlbum==null)switchMode(mode);scan() }
    }
    fun candidates()=saved.filter { it.eligible && it.old.uri !in trashed }
    fun removable()=candidates().distinctBy { it.old.uri }
}
