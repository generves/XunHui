package cn.xunhui.app

import android.Manifest.permission.*
import android.app.Activity
import android.content.*
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.MediaStore
import android.util.LruCache
import androidx.activity.ComponentActivity
import androidx.activity.compose.*
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts.*
import androidx.activity.viewModels
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.*
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.*
import androidx.core.content.FileProvider
import androidx.core.net.toUri
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.*
import java.io.File

class MainActivity: ComponentActivity(){
    private val vm by viewModels<AppState>()
    private var access by mutableIntStateOf(0)
    private val perms=registerForActivityResult(RequestMultiplePermissions()) {
        updateAccess()
        if(access==0) vm.notice="可在系统设置中允许照片访问"
    }
    private val trash=registerForActivityResult(StartIntentSenderForResult()) {
        if(it.resultCode==Activity.RESULT_OK)vm.trashComplete()
        else {vm.resetTrash();vm.notice="已取消移除，图片均已保留";vm.scan(true)}
        vm.trashUris=emptyList()
    }
    private fun allowed(permission: String)=checkSelfPermission(permission)==PackageManager.PERMISSION_GRANTED
    private fun updateAccess(){
        access=when{
            allowed(if(Build.VERSION.SDK_INT>=33)READ_MEDIA_IMAGES else READ_EXTERNAL_STORAGE)->2
            Build.VERSION.SDK_INT>=34 && allowed(READ_MEDIA_VISUAL_USER_SELECTED)->1
            else->0
        }
        if(access>0)vm.scan()
    }
    private fun requestPhotos(){
        perms.launch(when{
            Build.VERSION.SDK_INT>=34->arrayOf(READ_MEDIA_IMAGES,READ_MEDIA_VISUAL_USER_SELECTED)
            Build.VERSION.SDK_INT>=33->arrayOf(READ_MEDIA_IMAGES)
            else->arrayOf(READ_EXTERNAL_STORAGE)
        })
    }
    override fun onResume(){super.onResume();updateAccess()}
    override fun onStop(){
        if(!isChangingConfigurations && vm.busy && vm.status.startsWith("正在查找"))vm.cancel()
        super.onStop()
    }
    override fun onNewIntent(intent: Intent){super.onNewIntent(intent);receive(intent)}
    @Suppress("DEPRECATION")
    private fun receive(intent: Intent){
        val list=when(intent.action){
            Intent.ACTION_SEND -> listOfNotNull(intent.getParcelableExtra<Uri>(Intent.EXTRA_STREAM))
            Intent.ACTION_SEND_MULTIPLE -> intent.getParcelableArrayListExtra<Uri>(Intent.EXTRA_STREAM).orEmpty()
            else -> emptyList()
        }
        vm.receiveShared(list.filter {it.scheme=="content"})
    }

    private var googlePhoto by mutableStateOf<Photo?>(null)
    private fun google(p: Photo){googlePhoto=p}
    private fun sharePreview(p: Photo){
        lifecycleScope.launch {
            try{
                val uri=withContext(Dispatchers.IO){
                    val dir=File(cacheDir,"share").apply {mkdirs()}
                    val f=File(dir,"search.jpg")
                    f.writeBytes(bitmap(p.uri,960).previewBytes())
                    FileProvider.getUriForFile(this@MainActivity,"$packageName.share",f)
                }
                val send=Intent(Intent.ACTION_SEND).setType("image/jpeg").putExtra(Intent.EXTRA_STREAM,uri)
                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                startActivity(Intent.createChooser(send,"选择 Google 智能镜头或其他搜图应用"))
            }catch(_:Exception){vm.error="无法分享图片，可从 Google 应用手动选择"}
        }
    }

    private fun removeOld(reviewed:Saved?=null){
        if(vm.trashBusy)return
        vm.trashBusy=true
        lifecycleScope.launch {
            val items=if(reviewed==null)vm.candidates() else listOf(reviewed)
            val check=withContext(Dispatchers.IO){
                checkReplacements(items,reviewed) { s->
                    runCatching {replacementProblem(s,reviewed!=null)}.getOrElse {"文件暂时无法读取"}
                }
            }
            vm.replacementIssues=(vm.replacementIssues-items.map{it.old.uri}.toSet())+check.skipped
            if(check.approved.isEmpty()){
                vm.trashBusy=false
                vm.error="未移除旧图，请查看各张图片的复核原因"
                return@launch
            }
            vm.approvedReplacements=check.approved
            requestTrash(check.approved.map {it.old.uri.toUri()})
        }
    }
    private fun requestTrash(uris:List<Uri>){
        try {
            vm.trashBusy=true
            val request=MediaStore.createTrashRequest(contentResolver,uris,true)
            vm.trashUris=uris.map {it.toString()}
            trash.launch(IntentSenderRequest.Builder(request).build())
        } catch(_:Exception){vm.resetTrash();vm.error="系统无法将所选图片移入回收站，请在系统相册中操作"}
    }
    override fun onCreate(savedInstanceState: Bundle?){
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        if(savedInstanceState==null)receive(intent)
        setContent {
            val dark=when(vm.theme){1->false;2->true;else->isSystemInDarkTheme()}
            val primary=accent(vm.primary,dark)
            val secondary=accent(vm.secondary,dark)
            val scheme=if(dark) darkColorScheme(primary=primary,secondary=secondary,onPrimary=Color(0xff051426),
                surface=Color(0xff1c1c1e),background=Color(0xff060608),onBackground=Color.White,
                onSurface=Color.White,onSurfaceVariant=Color(0xffb8b8c0),surfaceVariant=Color(0xff303035),primaryContainer=Color(0xff102943))
            else lightColorScheme(primary=primary,secondary=secondary,onPrimary=Color.White,surface=Color.White,
                background=if(vm.screen==0 && !vm.settings) Color(0xfffbfbfd) else Color(0xfff4f4f8),
                onBackground=Color(0xff141416),onSurface=Color(0xff141416),
                onSurfaceVariant=Color(0xff686872),surfaceVariant=Color(0xffededf1),primaryContainer=Color(0xffe1eeff))
            MaterialTheme(colorScheme=scheme){
                val snackbar=remember { SnackbarHostState() }
                BackHandler(vm.settings || vm.screen!=0 || vm.mode in 1..2 || vm.editing!=null){
                    when{
                        vm.trashBusy->Unit
                        vm.settings->vm.settings=false
                        vm.busy->if(vm.status.startsWith("正在查找"))vm.cancel()
                        vm.editing!=null->vm.editing=null
                        vm.screen==0->vm.backAlbum()
                        vm.screen==2->vm.screen=1
                        else->vm.toGallery()
                    }
                }
                LaunchedEffect(vm.notice){
                    if(vm.notice!=""){snackbar.showSnackbar(vm.notice);vm.notice=""}
                }
                Surface(Modifier.fillMaxSize(),color=scheme.background,contentColor=scheme.onBackground){
                Box(Modifier.fillMaxSize().safeDrawingPadding()){
                    Column(Modifier.fillMaxSize().padding(horizontal=14.dp)){
                        if(!vm.loggingIn && (vm.settings || vm.screen!=0))Row(Modifier.fillMaxWidth().padding(start=6.dp,end=3.dp,top=9.dp,bottom=13.dp),verticalAlignment=Alignment.CenterVertically){
                            Column(Modifier.weight(1f)){
                                if(vm.settings)Hint("寻绘  0.7.0")
                                Text(if(vm.settings)"设置" else if(vm.screen==1)"高清结果" else "新旧对比",
                                    fontSize=31.sp,letterSpacing=(-.7).sp,fontWeight=FontWeight.Bold,color=scheme.onBackground)
                            }
                            if(vm.settings) Action("完成"){vm.settings=false}
                            else if(!vm.busy) Surface(onClick={vm.settings=true},modifier=Modifier.size(42.dp),
                                shape=CircleShape,color=scheme.surface,shadowElevation=2.dp){
                                Icon(androidx.compose.ui.res.painterResource(R.drawable.ic_settings),"设置",
                                    Modifier.padding(10.dp),tint=scheme.onSurface)
                            }
                        }
                        if(!vm.settings && vm.screen!=2 && !vm.busy)vm.paused?.let { batch->
                            Surface(shape=RoundedCornerShape(18.dp),color=scheme.primaryContainer){
                                Row(Modifier.fillMaxWidth().padding(start=14.dp,end=4.dp),verticalAlignment=Alignment.CenterVertically){
                                    Text((if(batch.classify)"画师分类" else "搜图")+" · 剩余 ${batch.keys.size} 张",
                                        Modifier.weight(1f),fontSize=14.sp,color=scheme.onSurface)
                                    Action("继续处理"){vm.resumeLookup()}
                                    Action("清除"){vm.dismissPaused()}
                                }
                            }
                        }
                        when{
                            vm.loggingIn->PixivLogin(vm){vm.loggingIn=false}
                            vm.settings->Preferences(vm)
                            vm.screen==0->Gallery(vm,access,::requestPhotos,::google,::requestTrash)
                            vm.screen==1->Results(vm,::google)
                            else->Comparison(vm,::removeOld)
                        }
                    }
                    SnackbarHost(snackbar,Modifier.align(Alignment.BottomCenter).padding(bottom=80.dp))
                }
                }
                vm.focus?.let { FocusViewer(vm,it){vm.focus=null} }
                vm.editing?.let {photo->PhotoEditor(vm,photo,::requestTrash)}
                if(vm.sauceCount>0){
                    val seconds by produceState((Net.sauceDelay()+999)/1000,vm.sauceCount){
                        while(value>0){delay(500);value=(Net.sauceDelay()+999)/1000}
                    }
                    AlertDialog(onDismissRequest={vm.decideSauce(false)},title={Text("SauceNAO 请求受限")},
                        text={Text("其他搜索已完成，还剩 ${vm.sauceCount} 张。"+
                            (if(seconds>0)"约 $seconds 秒后再次尝试。" else "")+
                            "本批再次限流会自动等待，直到处理完成。可随时取消并稍后继续。")},
                        confirmButton={Action("等待并继续"){vm.decideSauce(true)}},
                        dismissButton={Action("稍后处理"){vm.decideSauce(false)}})
                }else if(vm.busy && vm.screen==0 && vm.editing==null){
                    val searching=vm.status.startsWith("正在查找")
                    AlertDialog(onDismissRequest={},title={Text(if(searching)"按画师分类" else vm.status)},text={
                        Column(verticalArrangement=Arrangement.spacedBy(14.dp)){
                            if(searching)Text(vm.status,fontSize=15.sp)
                            LinearProgressIndicator(Modifier.fillMaxWidth())
                        }
                    },confirmButton={if(searching)Action("取消"){vm.cancel()}})
                }
                googlePhoto?.let { photo ->
                    AlertDialog(onDismissRequest={googlePhoto=null},title={Text("Google 识图")},
                        text={Text("已安装 Google 时，可分享缩略图给智能镜头。也可以在网页手动选图，再把作品网址粘贴回寻绘。")},
                        confirmButton={Action("分享缩略图"){googlePhoto=null;sharePreview(photo)}},
                        dismissButton={Action("打开 Google 图片"){googlePhoto=null;browse("https://images.google.com/")}})
                }
                if(vm.error.isNotBlank()) AlertDialog(onDismissRequest={vm.error=""},title={Text("提示")},
                    text={Text(vm.error)},confirmButton={Action("知道了"){vm.error=""}})
            }
        }
    }
}

@Composable fun Hint(text:String,modifier:Modifier=Modifier){
    Text(text,modifier,color=MaterialTheme.colorScheme.onSurfaceVariant,fontSize=12.sp,lineHeight=17.sp)
}
@Composable fun Action(text:String,enabled:Boolean=true,click:()->Unit){
    TextButton(onClick=click,enabled=enabled,contentPadding=PaddingValues(horizontal=9.dp,vertical=5.dp)){
        Text(text,fontSize=14.sp)
    }
}
@Composable fun Primary(text:String,enabled:Boolean=true,click:()->Unit){
    Button(onClick=click,enabled=enabled,contentPadding=PaddingValues(horizontal=18.dp,vertical=12.dp)){
        Text(text,fontSize=15.sp,fontWeight=FontWeight.SemiBold)
    }
}
@Composable fun Panel(modifier:Modifier=Modifier,content:@Composable ColumnScope.()->Unit){
    Surface(modifier.fillMaxWidth(),shape=RoundedCornerShape(20.dp),color=MaterialTheme.colorScheme.surface){
        Column(Modifier.padding(horizontal=14.dp,vertical=10.dp),content=content)
    }
}
@Composable fun Footer(title:String,description:String,content:@Composable RowScope.()->Unit){
    Surface(Modifier.fillMaxWidth().padding(vertical=9.dp),shape=RoundedCornerShape(32.dp),shadowElevation=3.dp){
        Row(Modifier.padding(start=19.dp,end=7.dp,top=7.dp,bottom=7.dp),verticalAlignment=Alignment.CenterVertically){
            Column(Modifier.weight(1f)){
                Text(title,fontSize=15.sp,fontWeight=FontWeight.SemiBold)
                if(description.isNotEmpty())Hint(description)
            }
            content()
        }
    }
}

private val thumbnails=object:LruCache<String,Bitmap>(48*1024*1024){
    override fun sizeOf(key:String,value:Bitmap)=value.byteCount
}
internal fun cachedCover(src:String)=thumbnails["$src/300"]
internal val originalSizes=LruCache<String,Long>(512)
internal fun clearPreviews(){thumbnails.evictAll();originalSizes.evictAll()}
private val loads=Dispatchers.IO.limitedParallelism(4)
@Composable fun Cover(src:String,modifier:Modifier,fit:Boolean=false) {
    val context=LocalContext.current
    val limit=if(fit)1440 else 300
    val key="$src/$limit"
    val b by produceState<Bitmap?>(thumbnails[key],key){
        value=thumbnails[key] ?: withContext(loads){
            runCatching {
                when {
                    src.startsWith("content://")->context.bitmap(src,limit)
                    src.startsWith("https://")->Net.preview(src,limit)
                    else->null
                }?.also { thumbnails.put(key,it) }
            }.getOrNull()
        }
    }
    val image=b
    Box(modifier.clip(RoundedCornerShape(9.dp)).background(MaterialTheme.colorScheme.surfaceVariant),contentAlignment=Alignment.Center){
        if(image!=null)Image(image.asImageBitmap(),null,Modifier.fillMaxSize(),contentScale=if(fit) ContentScale.Fit else ContentScale.Crop)
        else Hint(if(src.isBlank())"链接" else "…")
    }
}

fun Context.browse(url:String) {
    val uri=url.toUri()
    if(uri.scheme!="https")return
    try{startActivity(Intent(Intent.ACTION_VIEW,uri))}
    catch(_:ActivityNotFoundException){
        getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("作品链接",url))
        android.widget.Toast.makeText(this,"已复制链接",android.widget.Toast.LENGTH_SHORT).show()
    }
}
