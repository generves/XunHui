package cn.xunhui.app

import android.content.Context
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.graphics.Matrix
import android.net.Uri
import android.provider.MediaStore.Images.Media
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.geometry.*
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.*
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.core.net.toUri
import kotlinx.coroutines.*
import java.io.File
import java.io.IOException
import kotlin.math.*

internal val fullCrop=Rect(0f,0f,1f,1f)
internal fun Rect.clockwise()=Rect(1-bottom,left,1-top,right)
private fun Bitmap.rotated(turns:Int):Bitmap=if(turns==0)this else
    Bitmap.createBitmap(this,0,0,width,height,Matrix().apply{postRotate(turns*90f)},false)

internal fun Context.editImage(p:Photo,turns:Int,crop:Rect,replace:Boolean):Photo {
    var source=crop
    repeat((4-turns)%4){source=source.clockwise()}
    val file=File.createTempFile("edit",".png",cacheDir)
    try{
        val bmp=ImageDecoder.decodeBitmap(ImageDecoder.createSource(contentResolver,p.uri.toUri())){decoder,info,_->
            if(info.isAnimated)throw IOException("暂不支持编辑动图")
            val w=info.size.width
            val h=info.size.height
            val l=(source.left*w).roundToInt().coerceIn(0,w-1)
            val t=(source.top*h).roundToInt().coerceIn(0,h-1)
            val rect=android.graphics.Rect(l,t,(source.right*w).roundToInt().coerceIn(l+1,w),
                (source.bottom*h).roundToInt().coerceIn(t+1,h))
            if(rect.width().toLong()*rect.height()*8>Runtime.getRuntime().maxMemory()*0.65)
                throw IOException("图片较大，请减小裁剪范围")
            decoder.allocator=ImageDecoder.ALLOCATOR_SOFTWARE
            decoder.crop=rect
        }.rotated(turns)
        if(!file.outputStream().use {bmp.compress(Bitmap.CompressFormat.PNG,100,it)})throw IOException("编辑结果写入失败")
        val info=android.graphics.BitmapFactory.Options().apply {inJustDecodeBounds=true}
        android.graphics.BitmapFactory.decodeFile(file.absolutePath,info)
        if(info.outWidth!=bmp.width || info.outHeight!=bmp.height)throw IOException("图片校验失败")
        val dir=p.path.takeIf {replace && (it.startsWith("Pictures/") || it.startsWith("DCIM/") || it.startsWith("Download/"))} ?: "Pictures/寻绘/编辑/"
        return publish(file,"寻绘_${System.currentTimeMillis()}.png",dir,info).first
    }finally{file.delete()}
}

internal fun Context.currentImage(p:Photo):Boolean {
    if(!p.local)return false
    return contentResolver.query(p.uri.toUri(),arrayOf(Media.GENERATION_ADDED,Media.IS_TRASHED,Media.IS_PENDING),null,null,null)?.use {
        it.moveToFirst() && it.getLong(0)==p.generation && it.getInt(1)==0 && it.getInt(2)==0
    }==true
}

@Composable fun PhotoEditor(vm:AppState,p:Photo,trash:(List<Uri>)->Unit){
    val ctx=LocalContext.current
    var turns by remember {mutableIntStateOf(0)}
    var crop by remember {mutableStateOf(fullCrop)}
    var save by remember {mutableStateOf(false)}
    var failed by remember {mutableStateOf(false)}
    val image by produceState<Bitmap?>(null,p){
        value=withContext(Dispatchers.IO){runCatching {ctx.bitmap(p.uri,1800)}.getOrNull()}
        failed=value==null
    }
    val preview=remember(image,turns){image?.rotated(turns)}
    fun close(){if(!vm.busy)vm.editing=null}
    Dialog(onDismissRequest=::close,properties=DialogProperties(usePlatformDefaultWidth=false,decorFitsSystemWindows=false)){
        Surface(Modifier.fillMaxSize(),color=MaterialTheme.colorScheme.background){
            Column(Modifier.safeDrawingPadding().padding(14.dp),horizontalAlignment=Alignment.CenterHorizontally){
                Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.SpaceBetween){
                    Action("取消",!vm.busy,::close)
                    Text("裁剪与旋转",fontSize=18.sp)
                    Action("保存",preview!=null && !vm.busy && (turns!=0 || crop!=fullCrop)){save=true}
                }
                Box(Modifier.weight(1f).fillMaxWidth().padding(8.dp),contentAlignment=Alignment.Center){
                    if(preview!=null)CropCanvas(preview,crop){crop=it}
                    else if(failed)Text("无法读取图片") else CircularProgressIndicator()
                }
                if(vm.busy)LinearProgressIndicator(Modifier.fillMaxWidth())
                val width=if(turns%2==0)p.width else p.height
                val height=if(turns%2==0)p.height else p.width
                Hint("拖动边角裁剪，拖动框内移动 · "+dimensions((crop.width*width).roundToInt(),(crop.height*height).roundToInt()))
                Row(Modifier.fillMaxWidth().padding(vertical=10.dp),horizontalArrangement=Arrangement.SpaceEvenly){
                    Action("向左旋转",!vm.busy){turns=(turns+3)%4;crop=crop.clockwise().clockwise().clockwise()}
                    Action("重置",!vm.busy){turns=0;crop=fullCrop}
                    Action("向右旋转",!vm.busy){turns=(turns+1)%4;crop=crop.clockwise()}
                }
            }
        }
        if(save)AlertDialog(onDismissRequest={save=false},title={Text("保存编辑结果")},text={Column{
            Hint("以 PNG 保存到原来的寻绘相册。替换时，系统会再询问是否将原图移入回收站。")
            Action("另存为副本"){save=false;vm.saveEdit(p,turns,crop,false,trash)}
            Action("替换原图",p.local){save=false;vm.saveEdit(p,turns,crop,true,trash)}
        }},confirmButton={Action("取消"){save=false}})
    }
}

@Composable private fun CropCanvas(image:Bitmap,crop:Rect,update:(Rect)->Unit){
    val current by rememberUpdatedState(crop)
    val ratio=image.width.toFloat()/image.height
    Box(Modifier.aspectRatio(ratio)){
        Image(image.asImageBitmap(),"裁剪预览",Modifier.fillMaxSize())
        Canvas(Modifier.matchParentSize().pointerInput(image){
            var x=0
            var y=0
            detectDragGestures(onDragStart={p->
                fun edge(v:Float,a:Float,b:Float):Int{
                    if(min(abs(v-a),abs(v-b))>26.dp.toPx())return 0
                    return if(abs(v-a)<abs(v-b))-1 else 1
                }
                x=edge(p.x,current.left*size.width,current.right*size.width)
                y=edge(p.y,current.top*size.height,current.bottom*size.height)
            }){change,delta->
                change.consume()
                val dx=delta.x/size.width
                val dy=delta.y/size.height
                val c=current
                if(x==0 && y==0)update(c.translate(Offset(dx.coerceIn(-c.left,1-c.right),dy.coerceIn(-c.top,1-c.bottom))))
                else update(Rect(
                    if(x<0)(c.left+dx).coerceIn(0f,max(0f,c.right-.05f)) else c.left,
                    if(y<0)(c.top+dy).coerceIn(0f,max(0f,c.bottom-.05f)) else c.top,
                    if(x>0)(c.right+dx).coerceIn(min(1f,c.left+.05f),1f) else c.right,
                    if(y>0)(c.bottom+dy).coerceIn(min(1f,c.top+.05f),1f) else c.bottom))
            }
        }){
            val w=size.width
            val h=size.height
            val c=Rect(crop.left*w,crop.top*h,crop.right*w,crop.bottom*h)
            val shade=Color.Black.copy(.6f)
            drawRect(shade,size=Size(w,c.top))
            drawRect(shade,Offset(0f,c.bottom),Size(w,h-c.bottom))
            drawRect(shade,Offset(0f,c.top),Size(c.left,c.height))
            drawRect(shade,c.topRight,Size(w-c.right,c.height))
            drawRect(Color.White,c.topLeft,c.size,style=Stroke(1.5.dp.toPx()))
            for(i in 1..2){
                val x=c.left+c.width*i/3
                val y=c.top+c.height*i/3
                drawLine(Color.White.copy(.55f),Offset(x,c.top),Offset(x,c.bottom))
                drawLine(Color.White.copy(.55f),Offset(c.left,y),Offset(c.right,y))
            }
            for(pt in listOf(c.topLeft,c.topRight,c.bottomLeft,c.bottomRight)){
                val dx=if(pt.x==c.left)1 else -1
                val dy=if(pt.y==c.top)1 else -1
                drawLine(Color.White,pt,pt+Offset(dx*min(19.dp.toPx(),c.width/3),0f),4.dp.toPx(),StrokeCap.Round)
                drawLine(Color.White,pt,pt+Offset(0f,dy*min(19.dp.toPx(),c.height/3)),4.dp.toPx(),StrokeCap.Round)
            }
        }
    }
}
