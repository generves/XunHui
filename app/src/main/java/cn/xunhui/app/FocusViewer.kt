package cn.xunhui.app

import android.content.Context
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.provider.MediaStore.Images.Media
import android.view.HapticFeedbackConstants
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.*
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.*
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.core.net.toUri
import kotlinx.coroutines.*
import java.io.File
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

data class Focus(val photo:Photo?=null,val online:Version?=null)

@Composable fun Modifier.previewTouch(vm:AppState,item:Focus,click:()->Unit={vm.focus=item}):Modifier {
    val view=LocalView.current
    return combinedClickable(onClick=click,onLongClickLabel="放大查看",hapticFeedbackEnabled=false,onLongClick={
        view.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
        vm.focus=item
    })
}

private fun Context.metadata(p:Photo):List<Pair<String,String>> {
    var name=""
    var path=p.path
    var bytes:Long?=null
    var date=p.added.takeIf {p.generation>0}
    try {
        contentResolver.query(p.uri.toUri(),null,null,null,null)?.use { c->
            if(c.moveToFirst()){
                fun field(key:String)=c.getColumnIndex(key).takeIf { it>=0 }?.let { c.getString(it) }
                name=field(Media.DISPLAY_NAME).orEmpty()
                path=field(Media.RELATIVE_PATH) ?: path
                bytes=field(Media.SIZE)?.toLongOrNull()
                date=field(Media.DATE_ADDED)?.toLongOrNull()?.times(1000) ?: date
            }
        }
    } catch (_:Exception) { /* Some share providers expose only an image stream. */ }
    return listOf("文件名称" to name.ifBlank{"未提供"},"存储位置" to path.ifBlank{"来源未提供路径"},
        "存储时间" to (date?.takeIf {it>0}?.let { Instant.ofEpochMilli(it).atZone(ZoneId.systemDefault())
            .format(DateTimeFormatter.ofPattern("yyyy年M月d日 HH:mm:ss")) } ?: "未提供"),
        "文件大小" to fileSize(bytes ?: p.bytes),"分辨率" to p.size)
}

private data class Preview(val bitmap:Bitmap?,val fields:List<Pair<String,String>>,val hint:String="")

private suspend fun Context.preview(item:Focus):Preview {
    item.photo?.let { return Preview(runCatching{bitmap(it.uri,2880)}.getOrNull(),metadata(it)) }
    val v=requireNotNull(item.online)
    var bytes:Long?=null
    val original=if(v.image.isBlank())null else runCatching {
        val tmp=File.createTempFile("view",".tmp",cacheDir)
        try {
            Net.download(v.image,tmp)
            currentCoroutineContext().ensureActive()
            decode(ImageDecoder.createSource(tmp),2880).also{bytes=tmp.length()}
        } finally { tmp.delete() }
    }.getOrNull()
    currentCoroutineContext().ensureActive()
    val bmp=original ?: cachedCover(v.thumb) ?: v.thumb.takeIf{it.isNotBlank() && it!=v.image}?.let {runCatching{Net.preview(it,1800)}.getOrNull()}
    val fields=listOf("文件名称" to v.image.toUri().lastPathSegment.orEmpty().ifBlank{"未提供"},
        "分辨率" to v.size,"文件大小" to fileSize(bytes ?: v.bytes),
        "来源" to v.site,"画师" to v.artist.ifBlank{"未知"},"作品链接" to v.link)
    return Preview(bmp,fields,if(original==null)"仅显示网站预览图" else "")
}

@Composable fun FocusViewer(vm:AppState,item:Focus,close:()->Unit) {
    val ctx=LocalContext.current
    var details by remember(item){mutableStateOf(false)}
    var correcting by remember(item){mutableStateOf(false)}
    val thumbnail=remember(item){
        cachedCover(item.photo?.uri ?: item.online?.let {it.thumb.ifBlank{it.image}}.orEmpty())
    }
    val loaded by produceState<Preview?>(null,item){
        value=withContext(Dispatchers.IO){ctx.preview(item)}
    }
    Dialog(onDismissRequest=close,properties=DialogProperties(usePlatformDefaultWidth=false,decorFitsSystemWindows=false)){
        Box(Modifier.fillMaxSize().background(Color.Black),contentAlignment=Alignment.Center) {
            val image=loaded?.bitmap ?: thumbnail
            var zoom by remember(item){mutableFloatStateOf(1f)}
            var pan by remember(item){mutableStateOf(Offset.Zero)}
            if(image!=null) {
                Image(image.asImageBitmap(),"放大预览",Modifier.fillMaxSize()
                    .pointerInput(item){detectTapGestures(onDoubleTap={
                        zoom=if(zoom>1f)1f else 2.5f
                        pan=Offset.Zero
                    })}
                    .pointerInput(item,image){
                        detectTransformGestures { center,shift,factor,_ ->
                            val next=(zoom*factor).coerceIn(1f,6f)
                            val relative=center-Offset(size.width/2f,size.height/2f)
                            val offset=(pan-relative)*(next/zoom)+relative+shift
                            val fit=minOf(size.width.toFloat()/image.width,size.height.toFloat()/image.height)
                            val x=maxOf(0f,(image.width*fit*next-size.width)/2)
                            val y=maxOf(0f,(image.height*fit*next-size.height)/2)
                            pan=Offset(offset.x.coerceIn(-x,x),offset.y.coerceIn(-y,y))
                            zoom=next
                        }
                    }.graphicsLayer{scaleX=zoom;scaleY=zoom;translationX=pan.x;translationY=pan.y},contentScale=ContentScale.Fit)
            }else if(loaded==null)CircularProgressIndicator(color=Color.White)
            else Text("图片暂时无法载入",color=Color.White)
            Row(Modifier.align(Alignment.TopCenter).safeDrawingPadding().fillMaxWidth().padding(16.dp),
                horizontalArrangement=Arrangement.SpaceBetween){
                for(label in listOf("关闭","图片详情")){
                    IconButton(onClick={if(label=="关闭")close() else details=true},
                        modifier=Modifier.background(Color(0x80363639),CircleShape).semantics{contentDescription=label}){
                        Text(if(label=="关闭")"×" else "•••",fontSize=if(label=="关闭")26.sp else 15.sp,color=Color.White)
                    }
                }
            }
            if(image!=null)Text(if(loaded==null)"正在载入大图…" else loaded?.hint.orEmpty().ifBlank {item.photo?.size ?: item.online?.size.orEmpty()},
                Modifier.align(Alignment.BottomCenter).navigationBarsPadding().padding(16.dp)
                    .background(Color(0x80363639),CircleShape).padding(horizontal=14.dp,vertical=6.dp),
                fontSize=13.sp,color=Color.White)
        }
        if(details)AlertDialog(onDismissRequest={details=false},title={Text("图片详情")},text={
            SelectionContainer {
                Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(12.dp)){
                    item.photo?.let {p->
                        Column {
                            Hint("画师")
                            Row(verticalAlignment=Alignment.CenterVertically){
                                Text(vm.info(p).name.ifBlank {"未知画师"},Modifier.weight(1f))
                                Action("修改",!vm.busy){correcting=true}
                            }
                        }
                    }
                    if(loaded==null)Text("正在读取…")
                    loaded?.fields?.forEach { (label,value)->Column {Hint(label);Text(value,fontSize=15.sp)} }
                }
            }
        },confirmButton={Action("完成"){details=false}},
            dismissButton={
                item.online?.let {v->Action("打开作品"){ctx.browse(v.link)}}
                item.photo?.takeIf {it.local && vm.screen==0}?.let {p->
                    Action("裁剪与旋转",!vm.busy){close();vm.editing=p}
                }
            })
        if(correcting)item.photo?.let {p->
            var name by remember {mutableStateOf(vm.info(p).name)}
            AlertDialog(onDismissRequest={correcting=false},title={Text("修改画师")},
                text={Column{
                    OutlinedTextField(name,{name=it.take(128)},singleLine=true,label={Text("画师名称")})
                    Hint("手动填写的名称优先用于分类。清空后可重新识别。")
                }},confirmButton={Action("保存"){vm.editArtist(p,name);correcting=false}},
                dismissButton={Action("取消"){correcting=false}})
        }
    }
}
