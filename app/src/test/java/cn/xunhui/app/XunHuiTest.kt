package cn.xunhui.app

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.time.LocalDate
import java.time.ZoneId
import okhttp3.HttpUrl.Companion.toHttpUrl
import kotlinx.coroutines.*

class XunHuiTest {
    private val old=Photo("content://media/external_primary/images/media/42",0L,540,810,generation=23)
    private val v=Version("Pixiv","https://www.pixiv.net/artworks/1234","绘师","作品",
        "https://i.pximg.net/img-original/1234_p1.png","",1440,2160,"1234",1,.98)
    private val other=v.copy(image="https://i.pximg.net/img-original/1234_p0.png",page=0,score=.45)

    @Test fun dayBreaksRemainAfterColumnChange(){
        val start = LocalDate.of(2026,12,24)
        val photos=(0..7).map{old.copy(added=start.minusDays(if(it<3)0L else 1L).atStartOfDay(ZoneId.systemDefault()).toInstant().toEpochMilli())}
        assertEquals(listOf(0,3),rows(photos,6).filter{it.title.isEmpty()}.map{it.start})
        assertEquals(listOf(0,3,6),rows(photos,3).filter{it.title.isEmpty()}.map{it.start})
    }
    @Test fun selectAllFillsOnlyDaysBetweenTheHorizontalHandles(){
        val start=LocalDate.of(2026,12,24)
        val photos=(0..11).map { old.copy(added=start.minusDays(it/3L).atStartOfDay(ZoneId.systemDefault()).toInstant().toEpochMilli()) }
        assertEquals(Selection(),selectDays(emptyList(),Selection()))
        assertEquals(Selection(0,2),selectDays(photos,Selection()))
        assertEquals(Selection(6,8),selectDays(photos,Selection(7,7)))
        assertEquals(Selection(3,8),selectDays(photos,Selection(4,7).toggle(6).toggle(11)))
        assertEquals(Selection(9,11),selectDays(photos,SelectionDrag(Selection(4,7),true,3,9).move(12,9..11)))
    }
    @Test fun waitingAndSelectAllRevealTheSelectionEvenAfterScrollingAway(){
        val start=LocalDate.of(2026,12,24)
        val photos=(0..100).map { old.copy(added=start.minusDays(if(it<65)0 else 1).atStartOfDay(ZoneId.systemDefault()).toInstant().toEpochMilli()) }
        val lines=rows(photos,4)
        val waiting=Selection.from(listOf(70,74,95))
        val day=selectionRow(lines,waiting,4,6)
        assertEquals(65,lines[day].dayStart)
        assertTrue(lines[day].title.isNotBlank())
        val deep=Selection.from(listOf(95,98))
        val row=lines[selectionRow(lines,deep,4,6)]
        assertTrue(row.title.isBlank() && 95 in row.start..row.end)
        assertEquals(day,selectionRow(lines,selectDays(photos,deep),4,6))
        assertEquals(0,selectionRow(lines,selectDays(photos,Selection()),4,6))
    }
    @Test fun selectFromTodayBThroughYesterdayD(){
        val fromB=SelectionDrag(Selection(0,7),true).move(1,1..1)
        val sel=SelectionDrag(fromB,false).move(7,6..6)
        assertEquals((1..6).toList(),(0..7).filter{it in sel})
        val adjusted=SelectionDrag(sel.toggle(4).toggle(7),true).move(0,0..0)
        assertEquals(listOf(0,1,2,3,5,6,7),(0..7).filter{it in adjusted})
        assertTrue(4 in adjusted.toggle(4))
        assertEquals(7,adjusted.count)
        assertEquals(0,Selection().count)
    }
    @Test fun gripPressureHasAFloorAndScalesLinearly(){
        assertTrue(pressStrength(0f)>0f)
        assertEquals(pressStrength(0f),pressStrength(-.1f),.0001f)
        assertEquals((pressStrength(0f)+pressStrength(1f))/2,pressStrength(.5f),.0001f)
        assertEquals(1f,pressStrength(1.2f),.0001f)
    }
    @Test fun startCanPassTheEnd(){
        val drag=SelectionDrag(Selection(1,6),true)
        assertEquals(Selection(7,8),drag.move(9,8..8))
        assertFalse(drag.isStart(drag.move(9,8..8)))
        assertEquals(Selection(7,10),drag.move(11,10..10))
        assertEquals(Selection(2,6),drag.move(2,2..2))
    }
    @Test fun endCanPassTheStart(){
        val drag=SelectionDrag(Selection(3,6),false)
        assertEquals(Selection(1,2),drag.move(1,1..1))
        assertTrue(drag.isStart(drag.move(1,1..1)))
        assertEquals(Selection(3,5),drag.move(6,5..5))
    }
    @Test fun coincidentGapsKeepThePhotoUnderTheFinger(){
        val drag=SelectionDrag(Selection(1,1),true)
        assertEquals(Selection(1,1),drag.move(2,1..1))
        assertEquals(Selection(2,2),drag.move(2,2..2))
        assertEquals(Selection(1,1),drag.move(2,1..1))
    }
    @Test fun crossDaysAndReturnWithPartialDaysAndOverrides(){
        val initial=Selection(2,8).toggle(4).toggle(13)
        val top=SelectionDrag(initial,true,1,11)
        assertEquals(initial.copy(first=11,last=15),top.move(11,11..15))
        assertEquals(initial.copy(first=11,last=18),top.move(19,16..18))
        assertEquals(initial.copy(first=5),top.move(5,5..10))
        assertEquals(initial,top.move(1,0..0))
        val bottom=SelectionDrag(initial,false,1,11)
        assertEquals(initial.copy(first=0,last=0),bottom.move(1,0..0))
        assertEquals(initial,bottom.move(11,5..10))
        assertEquals(2,bottom.move(1,0..0).count)
    }
    @Test fun returningToTheSameDayRestoresTheExactPhotoRange(){
        val initial=Selection(1,1)
        val top=SelectionDrag(initial,true,0,5)
        assertEquals(Selection(5,10),top.move(5,5..10))
        assertEquals(initial,top.move(0,0..4))
        val bottom=SelectionDrag(initial,false,0,5)
        assertEquals(initial,bottom.move(5,0..4))
    }
    @Test fun skipAlreadyProcessedGaps(){
        val pending=listOf(1,4,5,7)
        assertEquals(pending,(0..8).filter{it in Selection.from(pending)})
        assertFalse(0 in Selection.from(emptyList()))
    }
    @Test fun accountSessionHasStrictOrigins(){
        assertTrue(pixivResource("https://www.pixiv.net/ajax/user/extra".toHttpUrl()))
        assertTrue(pixivResource("https://i.pximg.net/a.jpg".toHttpUrl()))
        for(url in listOf("https://www.pixiv.net.evil.example/a","http://www.pixiv.net/a",
            "https://www.pixiv.net:8443/","https://danbooru.donmai.us/","https://iqdb.org/","https://saucenao.com/")){
            assertFalse(pixivResource(url.toHttpUrl()))
        }
    }
    @Test fun parallelWorkersAreBoundedAndStopTogether()=runBlocking {
        var active=0
        var peak=0
        val done=mutableListOf<Int>()
        searchBatch(10){i->
            active++
            peak=maxOf(peak,active)
            delay(if(i==0)50L else 5L)
            done.add(i)
            active--
        }
        assertEquals(3,peak)
        assertEquals((0..9).toList(),done.sorted())
        var started=0
        val job=launch{searchBatch(30){started++;awaitCancellation()}}
        while(started<3)yield()
        job.cancelAndJoin()
        assertEquals(3,started)
    }

    @Test fun realUrlsOnly(){
        assertEquals("1234",pixivNumber("https://www.pixiv.net/en/artworks/1234?lang=zh"))
        assertEquals("1234",pixivNumber("https://i.pximg.net/img-original/img/2026/12/23/00/00/00/1234_p1.png"))
        assertNull(pixivNumber("https://unrelated.invalid/artworks/1234"))
        assertNull(pixivNumber("https://www.pixiv.net/users/example"))
        assertNull(pixivNumber("https://www.pixiv.net/users/1234"))
    }
    @Test fun rejectUnrelatedResultsOnNoMatchPage(){
        val row="""<table><tr><td><a href="//danbooru.donmai.us/posts/4">match</a></td></tr><tr><td>91% similarity</td></tr></table>"""
        assertEquals(listOf("4"),iqdbIds(row))
        assertTrue(iqdbIds("""<div class="nomatch">No relevant matches</div>"""+row).isEmpty())
        assertTrue(iqdbIds(row.replace("91%","52%")).isEmpty())
    }
    @Test fun sourceLinksAreNotAssumedToHaveSameDimensions(){
        val dan=danVersions(JSONObject("""{"id":42,"source":"https://x.com/demo/status/123","tag_string_artist":"a_b","image_width":960,"image_height":540}"""))
        assertEquals("a b",dan.first().artist)
        assertEquals("尺寸未知",dan.last().size)
        val links=sauceLinks("""{"header":{"status":0},"results":[{"header":{"similarity":"94.1"},"data":{"pixiv_id":456,"member_name":"A"}}]}""")
        assertEquals("456",links.single().pixiv)
    }
    @Test fun onlyOneBestButOtherPagesSelectable(){
        val src=v.copy(site="Danbooru",image="https://cdn.donmai.us/test.jpg",page=-1)
        val matches=Matches(rank(listOf(src,other,v)))
        assertEquals(v,matches.best)
        val row=Found(old,matches,setOf(v.id))
        assertEquals(setOf(src.id),row.toggle(src).selected)
        assertEquals(setOf(v.id,other.id),row.toggle(src).allPages().selected)
        assertTrue(row.allPages().allPages().selected.isEmpty())
        assertEquals(setOf(other.id),row.toggle(other).toggle(v).selected)
    }
    @Test fun defaultSelectionIsOnlyTheBestConfirmedUpgrade(){
        val matches=Matches(rank(listOf(other.copy(width=4800,height=7200),v)))
        assertEquals(setOf(v.id),Found(old,matches).selected)
        assertTrue(Found(old,Matches(listOf(other))).selected.isEmpty())
        for(p in listOf(old.copy(width=1440,height=2160),old.copy(width=2048,height=3072),
            old.copy(width=0),old.copy(width=1600,height=900))){
            assertTrue(Found(p,matches).selected.isEmpty())
        }
    }
    @Test fun resolutionBadgesUseRealDimensionsAndMatchConfidence(){
        val matches=Matches(listOf(v))
        assertEquals(Mark.BETTER,matches.mark(old,Mark.NONE))
        assertEquals(Mark.SEARCHED,Matches(listOf(other)).mark(old,Mark.NONE))
        val small=Saved(old,old.copy(width=270,height=405),"small",true)
        assertEquals(Mark.SMALLER,small.newMark)
        assertEquals(Mark.BETTER,small.originalMark(Mark.BETTER))
        assertEquals(Mark.SAVED,small.copy(new=old).newMark)
        val hd=small.copy(new=old.copy(width=1080,height=1620))
        assertEquals(Mark.SAVED,hd.originalMark(Mark.BETTER))
        assertEquals(Mark.BETTER,hd.copy(same=false).originalMark(Mark.BETTER))
        assertEquals(Mark.SMALLER,matches.mark(old,Mark.SMALLER))
        assertFalse(larger(1,1,0,0))
    }
    @Test fun ambiguousVariantsNotAutoSelected(){
        val matches=Matches(rank(listOf(v,other.copy(score=.97))))
        assertNull(matches.best)
        assertEquals(2,matches.group.size)
    }
    @Test fun compressedCopyAndDifferentPageAreNotTreatedAlike(){
        val data=IntArray(96*96*3){(it*37%220)+10}
        val original=Signature(2.0/3,data)
        val compressed=Signature(2.0/3,IntArray(data.size){data[it]+if(it%2==0)6 else -6})
        val variant=data.copyOf()
        for(y in 24..35)for(x in 24..35)for(c in 0..2)variant[(y*96+x)*3+c]=0
        assertTrue(original.sameArtwork(compressed))
        assertFalse(original.sameArtwork(Signature(2.0/3,variant)))
        assertFalse(original.sameArtwork(Signature(.72,data)))
        assertFalse(original.sameArtwork(Signature(2.0/3,IntArray(data.size){data[it]+16})))
    }
    @Test fun nameAndTrashSafety(){
        assertEquals("1234_p1.png",targetName(v,0,"png"))
        assertEquals("绘师_1234_p1.png",targetName(v,1,"png"))
        val hd=old.copy(uri="content://media/external_primary/images/media/43",width=1080,height=1620)
        val item=Saved(old,hd,"a",true)
        assertTrue(item.eligible)
        assertFalse(item.copy(same=false).eligible)
        assertFalse(item.copy(new=hd.copy(height=800)).eligible)
        assertFalse(item.copy(new=old).eligible)
        assertFalse(item.copy(old=old.copy(uri="content://external/1")).eligible)
    }
    @Test fun replacementChecksEveryCandidateAndConfirmsIndividualOutcomes(){
        val jobs=(1..3).map { i ->
            val p=old.copy(uri=old.uri+i)
            Saved(p,p.copy(uri=p.uri+"9",width=1080,height=1620),"card$i",true)
        }
        val bad=jobs.last().copy(name="unreadable")
        val checked=checkReplacements(listOf(bad)+jobs){ if(it.name=="unreadable")"未完成" else null }
        assertEquals(3,checked.approved.size)
        assertTrue(checked.skipped.isEmpty())
        val states=jobs.associate { it.old.uri to (it!=jobs.last()) }
        val actual=confirmedTrashed(states)
        assertEquals(2,actual.size)
        assertEquals("已移除 2 / 3 张",removalSummary(states.keys,actual))
        val altered=jobs.last().copy(same=false)
        assertEquals(2,checkReplacements(jobs.take(2)+altered){null}.approved.size)
        assertEquals(3,checkReplacements(jobs.take(2)+altered,altered){null}.approved.size)
        val smaller=altered.copy(new=altered.new.copy(width=300))
        assertTrue(checkReplacements(listOf(smaller),smaller){null}.approved.isEmpty())
        assertEquals(listOf(jobs.last()),jobs.filter { it.old.uri !in actual })
        assertTrue(confirmedTrashed(mapOf(old.uri to null)).isEmpty())
    }
    @Test fun cacheArtistAndUpgradeSeparatelyFromTheVisibleMark(){
        val matches=Matches(listOf(v,other.copy(artist="其他人")))
        assertEquals("绘师",matches.artist)
        assertEquals("手动",ArtistInfo("手动",manual=true).merge(matches,old).name)
        val cleared=ArtistInfo(cleared=true).merge(matches,old)
        assertEquals("绘师",cleared.name)
        assertTrue(cleared.better)
        assertFalse(cleared.orange)
        assertTrue(ArtistInfo().merge(matches,old).orange)
        assertEquals("",Matches().artist)
    }
    @Test fun gifIgnoresFlatOpeningFramesAndFalsePositives(){
        val blank=Signature(1.0,IntArray(32*32*3){255})
        val frame=Signature(1.0,IntArray(blank.rgb.size){if(it/3%32<16)60 else 240})
        val noisy=Signature(1.0,IntArray(blank.rgb.size){frame.rgb[it]-5})
        val tiny=Signature(1.0,IntArray(blank.rgb.size){if(it<25)0 else 255})
        assertTrue(blank.similarity(tiny)>MATCH)
        assertEquals(0.0,blank.gifSimilarity(tiny),0.0)
        assertEquals(0.0,tiny.gifSimilarity(blank),0.0)
        assertTrue(frame.detail()>blank.detail())
        assertTrue(listOf(blank,frame).maxOf {it.gifSimilarity(noisy)}>=MATCH)
        assertEquals(0.0,frame.gifSimilarity(blank),0.0)
    }
    @Test fun unverifiedOrConflictingGifHitsDoNotEnterArtistAlbums(){
        val local=old.copy(gif=true)
        val misleading=Matches(listOf(other))
        val bad=misleading.checkedGif()
        assertEquals("",bad.artist)
        assertTrue(bad.items.isEmpty())
        assertEquals(RETRY_ALBUM,artistAlbum(ArtistInfo().merge(bad,local).name))
        assertEquals("本人",ArtistInfo("本人",true).merge(bad,local).name)
        assertEquals("绘师",Matches(listOf(v,other)).checkedGif().artist)
        val conflict=v.copy(site="Danbooru",artist="其他人",image="two",pixiv="5432")
        assertTrue(Matches(listOf(v,conflict)).checkedGif().artist.isBlank())
        assertFalse(Saved(local,old.copy(uri="new",width=1080,height=1620),"still.jpg",true).canReplace)
    }
    @Test fun byteSizesAreForOriginalsAndDoNotOverrideResolution(){
        assertEquals("大小未知",fileSize(0))
        assertEquals("1.02 MB",fileSize(1019440))
        assertEquals("6.87 MB",fileSize(6873954))
        val dan=danVersions(JSONObject("""{"id":42,"file_size":6873954,"image_width":1768,"image_height":2500,"large_file_url":"v.webm","preview_file_url":"sample.jpg"}""")).first()
        assertEquals(6873954L,dan.bytes)
        assertEquals("sample.jpg",dan.thumb)
        assertEquals(6873954L,originalLength(okhttp3.Headers.headersOf("Content-Length","6873954","Content-Type","image/jpeg")))
        assertEquals(0L,originalLength(okhttp3.Headers.headersOf("Content-Length","100","Content-Type","text/html")))
        assertEquals(0L,originalLength(okhttp3.Headers.headersOf("Content-Type","image/jpeg")))
        val local=old.copy(width=1768,height=2500,bytes=1019440)
        assertFalse(dan.higherThan(local))
        assertNull(Matches(listOf(v.copy(width=1768,height=2500,bytes=6873954))).upgrade(local))
    }
    @Test fun matchingDimensionsPreferTheLargestConfirmedOriginalAfterResolution(){
        val local=old.copy(bytes=1019440)
        val same=v.copy(width=old.width,height=old.height,bytes=1019441)
        val bigger=same.copy(site="Danbooru",image="large.jpg",bytes=6873954)
        val matches=Matches(rank(listOf(same,bigger)))
        assertEquals(bigger,Found(local,matches).primary)
        assertEquals(setOf(bigger.id),Found(local,matches).selected)
        val hd=bigger.copy(image="hd.jpg",width=1080,height=1620,bytes=950000)
        assertEquals(setOf(hd.id),Found(local,Matches(rank(matches.items+hd))).selected)
        assertEquals(Mark.SEARCHED,matches.mark(local,Mark.NONE))
        assertFalse(Saved(local,local.copy(uri="new",bytes=bigger.bytes),"large.jpg",true).eligible)
    }
    @Test fun bytePreferenceRequiresKnownSizesExactDimensionsAndConfirmedMatch(){
        val local=old.copy(bytes=100)
        val same=v.copy(width=old.width,height=old.height,bytes=200)
        for(item in listOf(same.copy(bytes=100),same.copy(bytes=99),same.copy(bytes=0),
            same.copy(width=539),same.copy(width=810,height=540),same.copy(score=.91),same.copy(image=""))){
            assertTrue(Found(local,Matches(listOf(item))).selected.isEmpty())
        }
        assertTrue(Found(old,Matches(listOf(same))).selected.isEmpty())
        assertTrue(Found(local.copy(width=0),Matches(listOf(same.copy(width=0)))).selected.isEmpty())
    }
    @Test fun resolveMissingOriginalLengthsBeforeCreatingTheResultRow()=runBlocking {
        val local=old.copy(bytes=100)
        val same=v.copy(width=old.width,height=old.height)
        val known=same.copy(site="Danbooru",image="second.jpg",bytes=130)
        val candidates=Matches(listOf(same,known,other.copy(width=old.width,height=old.height)))
        val requested=mutableListOf<String>()
        val resolved=candidates.withOriginalSizes(local) { requested+=it;150L }
        assertEquals(listOf(same.image),requested)
        val row=Found(local,resolved)
        assertEquals(150L,row.primary?.bytes)
        assertEquals(setOf(same.id),row.selected)
        assertTrue(row.toggle(row.primary!!).selected.isEmpty())
        val missing=Matches(listOf(same)).withOriginalSizes(local){0L}
        assertTrue(Found(local,missing).selected.isEmpty())
        assertEquals("大小未知",fileSize(missing.best!!.bytes))
        val hd=Matches(listOf(v,same))
        assertEquals(hd,hd.withOriginalSizes(local){error("无需查询同尺寸来源")})
    }
    @Test fun repeatedLimitsAskOnceAndOnlyRetryUnfinishedSauceRequests()=runBlocking {
        val q=LookupQueue(5)
        val tries=IntArray(5)
        val progress=mutableListOf<Int>()
        var prompts=0
        q.run(ask={prompts++;assertEquals(3,it);true},wait={remaining,_->progress.add(remaining)}) {i,retry->
            assertEquals(tries[i]>0,retry)
            ++tries[i] <= listOf(0,3,0,1,2)[i]
        }
        assertEquals(1,prompts)
        assertEquals(listOf(3,3,3,2,1,1),progress)
        assertEquals(listOf(1,4,1,2,3),tries.toList())
        assertTrue(q.pending.isEmpty())
    }
    @Test fun cancellationDuringCooldownKeepsOnlyUnfinishedItems()=runBlocking {
        val q=LookupQueue(4)
        val waiting=CompletableDeferred<Unit>()
        val job=launch {
            q.run(ask={true},wait={_,_->waiting.complete(Unit);awaitCancellation()}) {i,_->i%2==0}
        }
        waiting.await()
        job.cancelAndJoin()
        assertEquals(setOf(0,2),q.pending)
        val restored=LookupQueue(2,setOf(0,1),q.approved)
        val done=mutableListOf<Int>()
        restored.run(ask={error("不应重复询问")},wait={_,_->}) {i,retry->assertTrue(retry);done.add(i);false}
        assertEquals(listOf(0,1),done)
        assertTrue(restored.pending.isEmpty())
    }
    @Test fun pauseBeforeAllFirstAttemptsKeepsBothKindsOfWork()=runBlocking {
        val q=LookupQueue(5)
        val started=CompletableDeferred<Unit>()
        val task=launch {
            q.run(ask={error("其他任务还未结束")},wait={_,_->}){i,_->
                if(i>=2){started.complete(Unit);awaitCancellation()}
                i==0
            }
        }
        started.await()
        task.cancelAndJoin()
        assertEquals(setOf(0,2,3,4),q.pending)
        assertEquals(setOf(0),q.limited)
        q.run(ask={false},wait={_,_->error("尚未同意")}){i,retry->assertFalse(retry);assertTrue(i>=2);false}
        assertEquals(setOf(0),q.pending)
    }
    @Test fun sauceCooldownIsDifferentFromInvalidKey(){
        for(body in listOf("""{"header":{"status":-2,"message":"Search Rate Too High."}}""",
            """{"header":{"status":-1,"message":"Short Limit Exceeded"}}""")){
            assertThrows(SauceLimit::class.java){sauceLinks(body)}
        }
        for(message in listOf("Invalid API Key","Daily limit exceeded","Long limit exceeded")){
            assertFalse(assertThrows(java.io.IOException::class.java){
                sauceLinks("""{"header":{"status":-1,"message":"$message","short_remaining":0}}""")
            } is SauceLimit)
        }
        val retry=Matches(listOf(other),listOf("SauceNAO · 暂停","其他来源异常"),true)
            .afterSauce(Matches(listOf(v)))
        assertEquals(v,retry.best)
        assertTrue(retry.items.contains(other))
        assertEquals(listOf("其他来源异常"),retry.warnings)
        assertFalse(retry.sauceLimited)
    }
    @Test fun emptyByDefaultAndOverlappingAlbumsOnlySearchOnce(){
        val a=old.copy(added=100)
        val b=old.copy(uri=old.uri+"1",added=80)
        val c=old.copy(uri=old.uri+"2",added=60)
        val photos=listOf(a,b,c)
        assertTrue(AlbumIndex().groups(photos).isEmpty())
        val index=AlbumIndex(mapOf("a" to "蓝","b" to "绿",RETRY_ALBUM to "重试"),
            mapOf(a.key to setOf("a"),b.key to setOf("a","b"),c.key to setOf("b")))
        val groups=index.groups(photos)
        assertTrue(groups.getValue(RETRY_ALBUM).isEmpty())
        assertEquals(photos,selectedPhotos(groups,setOf("b","a")))
        assertEquals(listOf(b,c),selectedPhotos(groups,setOf("a","b"),mapOf("a" to setOf(b.key))))
        assertEquals(RETRY_ALBUM,artistAlbum(""))
        assertNotEquals(RETRY_ALBUM,artistAlbum("重试"))
    }
    @Test fun cropFollowsTheImageWhenRotating(){
        val rect=androidx.compose.ui.geometry.Rect(.25f,.5f,.75f,1f)
        assertEquals(androidx.compose.ui.geometry.Rect(0f,.25f,.5f,.75f),rect.clockwise())
        assertEquals(rect,rect.clockwise().clockwise().clockwise().clockwise())
    }

    @Test fun pixivPageOrder(){
        val p=pixivVersions("10","""{"body":{"userName":"作者","illustTitle":"标题"}}""",
            """{"body":[{"urls":{"original":"a","small":"b"},"width":1600,"height":900},{"urls":{"original":"c","small":"d"},"width":2100,"height":1200}]}""")
        assertEquals("作者",p[1].artist)
        assertEquals(1,p[1].page)
        assertEquals("2100 × 1200",p[1].size)
    }
}
