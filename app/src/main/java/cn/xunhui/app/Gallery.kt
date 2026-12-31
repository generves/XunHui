package cn.xunhui.app

import android.content.Intent
import androidx.core.net.toUri
import android.provider.Settings
import android.view.HapticFeedbackConstants
import androidx.compose.animation.core.*
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.shape.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.*
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.*
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.*
import kotlinx.coroutines.launch
import java.time.*
import java.time.format.DateTimeFormatter
import kotlin.math.*

private fun Photo.date():LocalDate=Instant.ofEpochMilli(added).atZone(ZoneId.systemDefault()).toLocalDate()
internal fun selectDays(photos:List<Photo>,selection:Selection):Selection {
    if(photos.isEmpty())return Selection()
    var first=selection.first
    var last=selection.last.coerceAtLeast(0)
    val top=photos[first].date()
    val bottom=photos[last].date()
    while(first>0 && photos[first-1].date()==top)first--
    while(last<photos.lastIndex && photos[last+1].date()==bottom)last++
    return Selection(first,last)
}

private fun LocalDate.label()=when(this){
    LocalDate.now()->"今天"
    LocalDate.now().minusDays(1)->"昨天"
    else->format(DateTimeFormatter.ofPattern(if(year==LocalDate.now().year)"M月d日" else "yyyy年M月d日"))
}

internal data class Strip(val start:Int,val end:Int,val dayStart:Int,val dayEnd:Int,val title:String="")

internal fun rows(photos:List<Photo>,columns:Int):List<Strip> = buildList {
    var i=0
    while(i<photos.size){
        val date=photos[i].date()
        val first=i
        while(i<photos.size && photos[i].date()==date)i++
        add(Strip(first,i-1,first,i-1,date.label()))
        for(j in first until i step columns)add(Strip(j,minOf(i-1,j+columns-1),first,i-1))
    }
}

@Composable fun Tick(checked:Boolean,size:Int=19,inkColor:Color=MaterialTheme.colorScheme.primary) {
    val fill by animateFloatAsState(if(checked)1f else 0f,tween(145))
    Canvas(Modifier.size(size.dp)){
        val r=this.size.minDimension/2
        val w=1.4.dp.toPx()
        drawCircle(inkColor,r*fill)
        drawCircle(inkColor.copy(alpha=.55f+.45f*fill),r-w/2,style=Stroke(w))
        val a=center+Offset(-.40f*r,0f)
        val b=center+Offset(-.09f*r,.30f*r)
        val c=center+Offset(.45f*r,-.32f*r)
        val ink=Color.White.copy(alpha=fill)
        drawLine(ink,a,b,r*.20f,StrokeCap.Round)
        drawLine(ink,b,lerp(b,c,fill),r*.20f,StrokeCap.Round)
    }
}

@Composable private fun BoxScope.PhotoMark(flag:Mark,orange:Boolean) {
    if(flag==Mark.NONE && !orange)return
    Row(Modifier.align(Alignment.BottomStart).padding(5.dp),
        verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(3.dp)){
        if(flag==Mark.RETRY){
            Text(flag.label,Modifier.background(Color(0x99000000),CircleShape).padding(horizontal=4.dp,vertical=1.dp),
                color=Color.White,fontWeight=FontWeight.Medium,fontSize=10.sp,lineHeight=14.sp)
        }else if(flag!=Mark.NONE){
            Box(Modifier.semantics { contentDescription=flag.label }.background(Color.White,CircleShape).padding(1.dp)){
                Tick(true,13,Color(0xff22b956))
            }
        }
        if(orange)Box(Modifier.semantics {
            contentDescription=if(flag==Mark.SMALLER)"保存的图片分辨率更低" else "有高清图待保存"
        }.size(11.dp).background(Color(0xffff921d),CircleShape).border(1.dp,Color.White,CircleShape))
    }
}

private data class Handle(val start:Boolean,val horizontal:Boolean,val center:Offset)
internal fun pressStrength(pressure:Float)=.40f+.60f*pressure.coerceIn(0f,1f)
private class Drag(val horizontal:Boolean,val range:SelectionDrag,origin:Offset,initialPressure:Float) {
    var pressure by mutableFloatStateOf(initialPressure)
    var cursor by mutableStateOf(origin)
    var moved=false
    var released by mutableStateOf(false)
    val lift=Animatable(0f)
    val settle=Animatable(0f)
}

private fun handles(info:LazyListLayoutInfo,lines:List<Strip>,s:Selection,unit:Float,step:Float) = buildList {
    if(s.last<s.first)return@buildList
    val mid=info.viewportSize.width/2f
    for(item in info.visibleItemsInfo) {
        val r=lines.getOrNull(item.index)?:continue
        val y=(item.offset+info.beforeContentPadding).toFloat()
        if(r.title.isNotEmpty()){
            if(s.first in r.dayStart..r.dayEnd)add(Handle(true,true,Offset(mid,y)))
        }else{
            if(s.last in r.dayStart..r.dayEnd && r.end==r.dayEnd)add(Handle(false,true,Offset(mid,y+item.size)))
            val cy=y+(step-6*unit)/2
            if(s.first in r.start..r.end)add(Handle(true,false,Offset(5*unit+(s.first-r.start)*step,cy)))
            if(s.last in r.start..r.end)add(Handle(false,false,Offset(5*unit+(s.last-r.start+1)*step,cy)))
        }
    }
}

private fun DrawScope.grip(horizontal:Boolean,center:Offset,ink:Color,step:Float,strength:Float) {
    val thickness=(2.9f+4f*strength).dp.toPx()
    val span=if(horizontal)Size(size.width-20.dp.toPx(),thickness)
        else Size(thickness,(step-6.dp.toPx())*.87f)
    drawOval(ink.copy(alpha=.38f+.62f*strength),center-Offset(span.width/2,span.height/2),span)
}

@Composable private fun BoxScope.SelectionOverlay(list:LazyListState,lines:List<Strip>,vm:AppState,
                                                 step:Float,unit:Float,drag:Drag?) {
    val colors=MaterialTheme.colorScheme
    val grips by remember(list,lines,step,unit){
        derivedStateOf { handles(list.layoutInfo,lines,vm.selection,unit,step) }
    }
    val s=vm.selection
    if(s.last<s.first)return
    val movingStart=drag?.range?.isStart(s)
    val target=grips.firstOrNull {it.horizontal==drag?.horizontal && it.start==movingStart}
    val fixed=grips.filter { it!=target }.map { h->
        key(h.horizontal,if(h.horizontal==drag?.horizontal)null else h.start) {
            h to animateOffsetAsState(h.center,if(drag==null)snap() else spring(.92f,660f))
        }
    }
    fun position(d:Drag)=lerp(d.cursor,target?.center ?: d.cursor,d.settle.value)
    Canvas(Modifier.matchParentSize().zIndex(-1f)){
        val items=list.layoutInfo.visibleItemsInfo
        val first=items.firstOrNull()?.let {lines.getOrNull(it.index)} ?: return@Canvas
        val last=items.lastOrNull()?.let {lines.getOrNull(it.index)} ?: return@Canvas
        fun boundary(start:Boolean):Float {
            if(drag!=null && drag.horizontal && start==movingStart)return position(drag).y
            fixed.firstOrNull {it.first.horizontal && it.first.start==start}?.let{return it.second.value.y}
            return if(if(start)s.first>last.dayEnd else s.last>=first.dayStart)size.height else 0f
        }
        val a=boundary(true)
        val b=boundary(false)
        drawRoundRect(colors.secondary.copy(alpha=.105f),Offset(0f,min(a,b)),Size(size.width,abs(b-a)),CornerRadius(16*unit))
    }
    Canvas(Modifier.matchParentSize()){
        for((h,center) in fixed)grip(h.horizontal,center.value,colors.primary,step,0f)
        if(drag!=null){
            val strength=drag.lift.value*(1f-drag.settle.value).coerceAtLeast(0f)*pressStrength(drag.pressure)
            grip(drag.horizontal,position(drag),colors.primary,step,strength)
        }
    }
}

internal fun selectionRow(lines:List<Strip>,selection:Selection,columns:Int,visibleRows:Int):Int {
    if(selection.last<0)return 0
    val header=lines.indexOfFirst { selection.first in it.start..it.end }
    if(header<0)return 0
    val row=(selection.first-lines[header].dayStart)/columns+1
    return if(row<=visibleRows)header else header+row
}

@Composable private fun ColumnScope.Grid(vm:AppState,locateSelection:Int){
    val view=LocalView.current
    val data=vm.shown
    val cols=vm.columns
    val lines=remember(data,cols){rows(data,cols)}
    val list=rememberLazyListState()
    var drag by remember(data,cols,vm.mode){mutableStateOf<Drag?>(null)}
    BoxWithConstraints(Modifier.weight(1f).fillMaxWidth()){
        val unit=androidx.compose.ui.platform.LocalDensity.current.density
        val step=(constraints.maxWidth-10*unit)/cols
        val height=constraints.maxHeight.toFloat()
        var headerHeight by remember {mutableIntStateOf(0)}
        LaunchedEffect(vm.mode,data,cols,locateSelection) {
            val visibleRows=((height-headerHeight-30*unit)/step).toInt()
            list.scrollToItem(selectionRow(lines,vm.selection,cols,visibleRows))
        }
        fun update(d:Drag){
            val info=list.layoutInfo
            val y=d.cursor.y-info.beforeContentPadding
            val item=info.visibleItemsInfo.minByOrNull {
                val r=lines.getOrNull(it.index)
                if(d.horizontal) max(0f,max(it.offset-y,y-it.offset-it.size))
                else if(r==null || r.title.isNotBlank())Float.MAX_VALUE
                else abs(y-it.offset-(step-6*unit)/2)
            }?:return
            val row=lines.getOrNull(item.index)?:return
            vm.selection=if(d.horizontal){
                val day=row.dayStart..row.dayEnd
                val dayRows=(day.last-day.first)/cols+1
                val rowOffset=if(row.title.isEmpty())(row.start-day.first)/cols*step else -item.size.toFloat()
                // Use the whole day even when the header or last row is outside the viewport.
                val split=item.offset-rowOffset+(dayRows*step+10*unit-headerHeight)/2
                d.range.move(if(y<=split)day.first else day.last+1,day)
            }else{
                if(row.title.isNotEmpty())return
                val x=(d.cursor.x-5*unit)/step
                val gap=row.start+x.roundToInt().coerceIn(0,row.end-row.start+1)
                val photo=(row.start+floor(x).toInt()).coerceIn(row.start,row.end)
                d.range.move(gap,photo..photo)
            }
        }
        val active=drag
        LaunchedEffect(active) {
            if(active==null)return@LaunchedEffect
            launch { active.lift.animateTo(1f,tween(110)) }
            var time=withFrameNanos{it}
            while(!active.released){
                val now=withFrameNanos{it}
                val edge=40*unit
                val y=active.cursor.y
                val speed=((y-height+edge).coerceAtLeast(0f)-(edge-y).coerceAtLeast(0f))/edge
                val dy=speed*460*unit*minOf(.045f,(now-time)/1e9f)
                if(active.moved && !active.released && dy!=0f && list.scrollBy(dy)!=0f)update(active)
                time=now
            }
            active.settle.animateTo(1f,spring(dampingRatio=.84f,stiffness=410f,visibilityThreshold=.001f))
            drag=null
        }
        Box(Modifier.fillMaxSize().clip(RectangleShape).pointerInput(lines,step,vm.mode) {
            awaitEachGesture {
                val down=awaitFirstDown(false,PointerEventPass.Initial)
                val p=down.position
                val initial=vm.selection
                val h=handles(list.layoutInfo,lines,initial,unit,step).firstOrNull {
                    val dist=p-it.center
                    if(it.horizontal)abs(dist.y)<15*unit
                    else abs(dist.x)<12*unit && abs(dist.y)<step*.45f
                }?:return@awaitEachGesture
                val range=if(h.horizontal){
                    val first=lines.first { initial.first in it.start..it.end }.dayStart
                    val last=lines.first { initial.last in it.start..it.end }.dayEnd
                    SelectionDrag(initial,h.start,first,last+1)
                }else SelectionDrag(initial,h.start)
                val motion=Drag(h.horizontal,range,h.center,down.pressure)
                down.consume()
                drag=motion
                try {
                    while(true) {
                        val move=awaitPointerEvent(PointerEventPass.Initial).changes.firstOrNull{it.id==down.id}?:break
                        if(move.pressed)motion.pressure=move.pressure
                        val delta=move.position-p
                        val distance=if(h.horizontal)abs(delta.y) else delta.getDistance()
                        if(!motion.moved && distance<viewConfiguration.touchSlop){
                            if(!move.pressed)break
                            continue
                        }
                        if(!motion.moved)view.performHapticFeedback(HapticFeedbackConstants.GESTURE_START)
                        motion.moved=true
                        move.consume()
                        val x=if(h.horizontal)h.center.x else (h.center.x+delta.x).coerceIn(5*unit,size.width-5*unit)
                        motion.cursor=Offset(x,(h.center.y+delta.y).coerceIn(0f,size.height.toFloat()))
                        update(motion)
                        if(!move.pressed)break
                    }
                } finally {motion.released=true}
            }
        }){
            LazyColumn(state=list,modifier=Modifier.fillMaxSize(),contentPadding=PaddingValues(vertical=15.dp)) {
                itemsIndexed(lines){_,r->
                    val selection=vm.selection
                    if(r.title.isNotEmpty()){
                        Row(Modifier.fillMaxWidth().onSizeChanged { headerHeight=it.height }
                            .padding(start=8.dp,end=8.dp,top=13.dp,bottom=10.dp),
                            horizontalArrangement=Arrangement.SpaceBetween,verticalAlignment=Alignment.CenterVertically){
                            Text(r.title,fontWeight=FontWeight.Bold,fontSize=18.sp,color=MaterialTheme.colorScheme.onBackground)
                            val n=(r.dayStart..r.dayEnd).count { it in selection }
                            Hint("$n / ${r.dayEnd-r.dayStart+1} 张")
                        }
                    }else{
                        Row(Modifier.fillMaxWidth().padding(start=8.dp,end=8.dp,bottom=if(r.end==r.dayEnd)16.dp else 6.dp),
                            horizontalArrangement=Arrangement.spacedBy(6.dp)){
                            for(i in r.start..r.end)key(data[i].uri) {
                                val photo=data[i]
                                val chosen=i in selection
                                val flag=if(vm.mode==2)Mark.NONE else vm.mark(photo)
                                Box(Modifier.weight(1f).aspectRatio(1f).selectionFrame(chosen,cols)
                                    .previewTouch(vm,Focus(photo=photo)){
                                        val next=if(vm.selection.last<0)Selection(i,i) else vm.selection.toggle(i)
                                        vm.selection=if(next.count==0)Selection() else next
                                    }){
                                    Cover(photo.uri,Modifier.fillMaxSize())
                                    PhotoMark(flag,if(vm.mode==2)vm.info(photo).orange else flag.orange)
                                }
                            }
                            repeat(cols-(r.end-r.start+1)){Spacer(Modifier.weight(1f))}
                        }
                    }
                }
            }
            SelectionOverlay(list,lines,vm,step,unit,active)
        }
    }
}

@Composable fun Modifier.selectionFrame(chosen:Boolean,cols:Int=4):Modifier {
    val shape=RoundedCornerShape(if(cols>=5)10.dp else 14.dp)
    val scale by animateFloatAsState(if(chosen)1.015f else .935f,spring(.76f,490f))
    val rim=if(chosen)border(2.4.dp,MaterialTheme.colorScheme.secondary,shape) else this
    return rim.graphicsLayer{scaleX=scale;scaleY=scale}.clip(shape)
}

@Composable fun ColumnScope.Gallery(vm:AppState,access:Int,request:()->Unit,google:(Photo)->Unit,
                                   trash:(List<android.net.Uri>)->Unit){
    var manual by remember {mutableStateOf(false)}
    var actions by remember {mutableStateOf(false)}
    var addToAlbum by remember {mutableStateOf(false)}
    var marking by remember {mutableStateOf(false)}
    var locateSelection by remember {mutableIntStateOf(0)}
    var deleting by remember {mutableStateOf<List<Photo>?>(null)}
    var menu by remember {mutableStateOf(false)}
    val context=LocalContext.current
    val colors=MaterialTheme.colorScheme
    val modes=listOf("自由选择","指定相册","相册管理")
    val tab=if(vm.mode==3)0 else vm.mode
    val album=vm.openedAlbum
    if(album==null && !vm.importing){
        Row(Modifier.fillMaxWidth().padding(horizontal=3.dp,vertical=10.dp),verticalAlignment=Alignment.CenterVertically,
            horizontalArrangement=Arrangement.spacedBy(10.dp)){
            BoxWithConstraints(Modifier.weight(1f).background(colors.surfaceVariant,CircleShape).padding(3.dp)){
                val segment=maxWidth/modes.size
                val x by animateDpAsState(segment*tab,spring(.85f,480f))
                val tint=if(colors.surface.luminance()<.5f)Color(0xff545458) else colors.surface
                Box(Modifier.matchParentSize().wrapContentWidth(Alignment.Start).offset{IntOffset(x.roundToPx(),0)}
                    .width(segment).fillMaxHeight().shadow(2.dp,CircleShape).background(tint))
                Row {
                    modes.forEachIndexed { index,label->
                        Box(Modifier.weight(1f).clip(CircleShape).clickable {
                            when {
                                index==0->{vm.switchMode(0);locateSelection++}
                                access==0->request()
                                else->vm.switchMode(index)
                            }
                        }.padding(vertical=10.dp),contentAlignment=Alignment.Center){
                            Text(label,fontSize=14.sp,letterSpacing=0.sp,fontWeight=if(tab==index)FontWeight.SemiBold else FontWeight.Normal,
                                color=if(tab==index)colors.onSurface else colors.onSurfaceVariant)
                        }
                    }
                }
            }
            Surface(onClick={vm.settings=true},modifier=Modifier.size(42.dp),shape=CircleShape,color=colors.surface,shadowElevation=2.dp){
                Icon(androidx.compose.ui.res.painterResource(R.drawable.ic_settings),"设置",Modifier.padding(10.dp),tint=colors.onSurface)
            }
        }
    }
    if(vm.mode in 1..2 && access>0){
        if(album==null){
            AlbumList(vm,access,request)
            return
        }
        Row(Modifier.fillMaxWidth().padding(top=6.dp),verticalAlignment=Alignment.CenterVertically){
            Action("‹ 返回"){vm.backAlbum()}
            Text(if(vm.adding)"添加图片" else vm.albumIndex.names[album].orEmpty(),Modifier.weight(1f),
                fontWeight=FontWeight.Bold,fontSize=19.sp,maxLines=1,overflow=androidx.compose.ui.text.style.TextOverflow.Ellipsis)
            if(vm.mode==2 && !vm.adding)AlbumTools(vm,album)
        }
    }
    val count=vm.selection.count
    Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically){
        Box(Modifier.weight(1f)){
            when{
                vm.mode==0 && vm.waiting.isNotEmpty()->Action("上次未处理 · ${vm.waiting.size} 张"){
                    vm.showWaiting()
                    locateSelection++
                }
                vm.adding->Hint("仅显示尚未加入的图片")
                vm.mode==1->Hint("细选图片")
                vm.mode==2->Hint("共 ${vm.shown.size} 张")
                vm.mode==3->Hint("通过系统分享导入")
                else->Hint("按保存时间 · 最新在前",Modifier.padding(start=8.dp))
            }
        }
        if(count>0)Action("取消选择"){vm.selection=Selection()}
        Action("全选",vm.shown.isNotEmpty()){
            vm.selection=selectDays(vm.shown,vm.selection)
            locateSelection++
        }
        Box {
            TextButton(onClick={menu=true},contentPadding=PaddingValues(horizontal=7.dp)){
                Icon(androidx.compose.ui.res.painterResource(R.drawable.ic_grid),null,Modifier.size(16.dp))
                Text("${vm.columns} 列",Modifier.padding(start=5.dp),fontSize=14.sp)
            }
            DropdownMenu(menu,{menu=false},shape=RoundedCornerShape(22.dp),containerColor=colors.surface){
                (3..6).forEach{n->
                    DropdownMenuItem(text={Text("每行 $n 张")},trailingIcon={if(n==vm.columns)Tick(true,17)},
                        onClick={vm.columns=n;vm.remember();menu=false})
                }
            }
        }
    }
    if(access==1 && vm.mode!=3) Action("当前只显示已授权的图片 · 调整范围",click=request)
    if(vm.firstScan && access>0 && vm.mode==0){
        Panel {
            Hint("已将当前图库设为起点。之后新增的图片会默认选中，旧图仍可点选。")
            Action("知道了"){vm.firstScan=false}
        }
    }
    if(vm.shown.isEmpty() || (access==0 && vm.mode!=3)){
        Column(Modifier.weight(1f).fillMaxWidth().padding(horizontal=18.dp),verticalArrangement=Arrangement.Center,horizontalAlignment=Alignment.CenterHorizontally){
            Image(androidx.compose.ui.res.painterResource(R.drawable.ic_launcher),null,Modifier.size(84.dp))
            Spacer(Modifier.height(16.dp))
            Text(when{vm.mode==3->"从其他应用分享";access==0->"从相册开始";else->"这里还没有图片"},fontSize=22.sp,fontWeight=FontWeight.Bold,color=MaterialTheme.colorScheme.onBackground)
            Spacer(Modifier.height(10.dp))
            Hint(when{
                vm.mode==3->"在相册或其他应用选中图片，点「分享」，再选择「寻绘」。"
                access==0->"允许照片访问后，寻绘会在本机记录新增图片。点「开始搜索」会将所选缩略图发给搜图服务。"
                vm.adding->"所有可见图片都已加入相册。"
                vm.mode==2->"点下方的「添加图片」，从图库中选择。"
                else->"先在相册管理里添加图片。"
            })
            Spacer(Modifier.height(22.dp))
            if(access==0 && vm.mode!=3){
                Primary("允许访问照片",click=request)
                Action("打开系统设置"){context.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,"package:${context.packageName}".toUri()))}
            }
        }
    }else Grid(vm,locateSelection)
    Footer("已选 $count 张",if(count==0)"长按图片可放大" else "横条选日期，竖条选图片"){
        if(count>0 && !vm.adding && vm.mode!=1)Box {
            Action("更多"){actions=true}
            DropdownMenu(actions,{actions=false},shape=RoundedCornerShape(21.dp),containerColor=colors.surface){
                if(vm.mode==0 || vm.mode==2)DropdownMenuItem({Text("加入相册")},{actions=false;addToAlbum=true})
                if(count==1 && vm.mode!=3)DropdownMenuItem({Text("裁剪与旋转")},{actions=false;vm.editing=vm.queue.first()})
                if(vm.mode==2 && album!=null)DropdownMenuItem({Text("从相册移出")},{actions=false;vm.members(album,vm.queue,false)})
                if(count==1 && vm.mode!=2)DropdownMenuItem({Text("作品链接")},{actions=false;manual=true})
                DropdownMenuItem({Text("更改标记")},{actions=false;marking=true})
                DropdownMenuItem({Text("清除标记")},{actions=false;vm.changeMarks(Mark.NONE)})
                DropdownMenuItem({Text("删除图片",color=colors.error)},{actions=false;deleting=vm.queue})
            }
        }
        when{
            album!=null && vm.mode==1->Primary("完成细选"){vm.applyFine(album)}
            album!=null && vm.adding->Primary("添加 $count 张",count>0){vm.members(album,vm.queue,true)}
            album!=null && vm.mode==2->Primary("添加图片"){vm.openAlbum(album,true)}
            else->Button(onClick={vm.search(vm.queue)},enabled=count>0,contentPadding=PaddingValues(horizontal=17.dp,vertical=12.dp)){
                Icon(androidx.compose.ui.res.painterResource(R.drawable.ic_search),null,Modifier.size(18.dp))
                Text("开始搜索",Modifier.padding(start=6.dp),fontSize=15.sp,fontWeight=FontWeight.SemiBold)
            }
        }
    }
    if(addToAlbum)AddToAlbum(vm,vm.queue){addToAlbum=false}
    if(marking)AlertDialog(onDismissRequest={marking=false},title={Text("标记 $count 张图片")},text={
        Column {
            for(mark in listOf(Mark.SEARCHED,Mark.SAVED,Mark.RETRY,Mark.NONE)){
                Text(mark.label.ifEmpty{"清除标记"},Modifier.fillMaxWidth().clickable{
                    vm.changeMarks(mark);marking=false
                }.padding(vertical=14.dp),color=colors.primary)
            }
            Hint("小绿勾表示已搜或已存。旁边的橙点表示有高清图待保存，或保存的图片分辨率更低。清除标记会保留搜索缓存。")
        }
    },confirmButton={Action("取消"){marking=false}})
    deleting?.let {photos->
        val local=photos.filter {it.local}.map { it.uri.toUri() }.distinct()
        val skipped=photos.size-local.size
        AlertDialog(onDismissRequest={deleting=null},title={Text(if(local.isEmpty())"无法删除" else "移入回收站？")},
            text={Text(if(local.isEmpty())"请在原相册中删除这些图片。"
                else "将请求系统把 ${local.size} 张本地图片移入回收站。"+if(skipped>0)"其余 $skipped 张来自无法管理的位置，会保留。" else "")},
            confirmButton={if(local.isNotEmpty())TextButton(onClick={deleting=null;trash(local)}){Text("移入回收站",color=colors.error)}},
            dismissButton={Action(if(local.isEmpty())"知道了" else "取消"){deleting=null}})
    }
    if(manual && count==1) {
        var url by remember {mutableStateOf("")}
        AlertDialog(onDismissRequest={manual=false},title={Text("按作品链接查找")},
            text={Column{
                Hint("仅读取作品信息，在本机与选中的图片比对。支持 Pixiv ID、作品链接和 Danbooru 帖子。")
                OutlinedTextField(url,{url=it},label={Text("作品链接或 ID")},singleLine=true)
                Action("分享至 Google 识图"){google(vm.queue.first())}
            }},
            confirmButton={Action("查找作品",url.isNotBlank()){manual=false;vm.search(vm.queue,url.trim())}},
            dismissButton={Action("取消"){manual=false}})
    }
}
