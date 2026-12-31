package cn.xunhui.app

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.shape.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.*
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.withStyle

@Composable private fun SourceSize(prefix:String,v:Version,local:Photo) {
    val bytes by produceState(v.bytes,v.image,v.bytes) {
        value=v.bytes
        if(value==0L && v.image.isNotBlank()){
            value=Net.originalSize(v.image)
        }
    }
    Text(buildAnnotatedString {
        append(prefix+v.size)
        if(v.higherThan(local))withStyle(SpanStyle(color=Color(0xffeb9600),fontSize=15.sp)){append(" ★")}
        append(" · "+fileSize(bytes))
    },fontSize=12.sp,lineHeight=18.sp,color=MaterialTheme.colorScheme.onSurfaceVariant)
}

@Composable private fun ResultRow(vm:AppState,f:Found,send:(Photo)->Unit){
    val ctx=LocalContext.current
    val matches=f.result
    val best=f.primary
    val lead=best ?: matches.items.firstOrNull()
    var expanded by remember { mutableStateOf(false) }
    var manual by remember {mutableStateOf(false)}
    var address by remember {mutableStateOf("")}
    val active=!vm.busy
    Panel {
        Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(10.dp)){
            val remote=lead?.takeIf{it.thumb.isNotBlank() || it.image.isNotBlank()}
            val src=remote?.let {it.thumb.ifEmpty{it.image}} ?: f.photo.uri
            val focus=if(remote!=null)Focus(online=remote) else Focus(photo=f.photo)
            Cover(src,Modifier.size(64.dp).previewTouch(vm,focus))
            Column(Modifier.weight(1f).clickable {expanded=!expanded}){
                Text(vm.info(f.photo).name.takeIf{it.isNotBlank()} ?: lead?.artist?.ifBlank{"画师未知"} ?: if(matches.warnings.isEmpty() || (f.photo.gif && !matches.sauceLimited))"未找到结果" else "检索未完成",
                    fontSize=16.sp,fontWeight=FontWeight.SemiBold,maxLines=1,overflow=TextOverflow.Ellipsis)
                if(lead!=null)SourceSize("${lead.site}  ",lead,f.photo)
                Hint("本地 ${f.photo.size} · ${fileSize(f.photo.bytes)}")
                val info=when{
                    lead==null->"补充来源"
                    best==null->"请核对 · 查看来源"
                    matches.group.size>1->"共 ${matches.group.size} 页 · 已选 ${f.selected.size}"
                    else->"其他来源与相似图"
                }
                Text(info+if(expanded)"  ⌃" else "  ⌄",fontSize=13.sp,color=MaterialTheme.colorScheme.primary)
            }
            if(best!=null)Box(Modifier.size(44.dp).clickable(active){vm.setFound(f.toggle(best))},contentAlignment=Alignment.Center){
                Tick(best.id in f.selected,22)
            }
        }
        if(matches.warnings.isNotEmpty()){
            Spacer(Modifier.height(7.dp))
            Hint(matches.warnings.joinToString("；"))
        }
        if(expanded && lead!=null){
            Spacer(Modifier.height(9.dp))
            HorizontalDivider()
            val group=matches.group
            if(group.size>1) {
                Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically){
                    Text("Pixiv · ${group.size} 页",Modifier.weight(1f),fontWeight=FontWeight.Medium)
                    Action(if(group.all {it.id in f.selected})"取消整组" else "整组全选",active){vm.setFound(f.allPages())}
                }
                LazyRow(horizontalArrangement=Arrangement.spacedBy(8.dp)){
                    items(group,key={it.id}){v->
                        Column(Modifier.width(100.dp).previewTouch(vm,Focus(online=v)){if(active)vm.setFound(f.toggle(v))}){
                            Cover(v.thumb,Modifier.fillMaxWidth().aspectRatio(1f).selectionFrame(v.id in f.selected))
                            Hint("第 ${v.page+1} 页"+if(v.score>=MATCH)" · 对应" else "")
                            SourceSize("",v,f.photo)
                        }
                    }
                }
            }
            matches.items.filter {it.site!="Pixiv" || it.page<0 || group.size<=1 || it.score>=MATCH}.forEach {v->
                Row(Modifier.fillMaxWidth().padding(top=12.dp),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(9.dp)){
                    if(v.thumb.isNotBlank()) Cover(v.thumb,Modifier.size(44.dp).previewTouch(vm,Focus(online=v)))
                    Column(Modifier.weight(1f).clickable {ctx.browse(v.link)}){
                        val desc=when{v.image.isEmpty()->"打开网页";v.score>=MATCH->"对应图";else->"相似图 · 手选"}
                        Text("${v.site} · $desc ↗",fontWeight=FontWeight.Medium,fontSize=14.sp,color=MaterialTheme.colorScheme.primary)
                        SourceSize(if(v.artist.isNotEmpty())"${v.artist} · " else "",v,f.photo)
                        Hint(v.link)
                    }
                    if(v.image.isNotBlank())Box(Modifier.size(40.dp).clickable(active){vm.setFound(f.toggle(v))},contentAlignment=Alignment.Center){
                        Tick(v.id in f.selected,21)
                    }
                }
            }
        }
        if(expanded || lead==null){
            Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween){
                Action("Google 识图",active){send(f.photo)}
                Action("粘贴链接",active){manual=true}
                Action("重搜",active){vm.search(listOf(f.photo),retry=true)}
            }
        }
    }
    if(manual)AlertDialog(onDismissRequest={manual=false},title={Text("补充作品来源")},text={
        Column{
            Hint("可粘贴 Pixiv 作品网址、数字 ID 或 Danbooru 帖子网址。只查询该作品，不会上传图片。")
            OutlinedTextField(address,{address=it},label={Text("作品链接或 ID")},singleLine=true,modifier=Modifier.fillMaxWidth())
        }
    },confirmButton={Action("查找作品",address.isNotBlank()){manual=false;vm.search(listOf(f.photo),address.trim())}},
        dismissButton={Action("取消"){manual=false}})
}

@Composable fun ColumnScope.Results(vm:AppState,send:(Photo)->Unit){
    val n=vm.chosen.size
    Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween){
        Action("‹ 选图",!vm.busy){vm.toGallery()}
        Action("取消全选",!vm.busy){vm.found=vm.found.map {it.copy(selected=emptySet())}}
        Action("全选对应页",!vm.busy){vm.found=vm.found.map {it.copy(selected=setOfNotNull(it.primary?.id))}}
    }
    LazyColumn(Modifier.weight(1f),verticalArrangement=Arrangement.spacedBy(9.dp)){
        items(vm.found,key={it.photo.key}){f->ResultRow(vm,f,send)}
        if(vm.found.isEmpty())item{
            Panel {
                Hint(if(vm.busy)"正在比对缩略图和公开来源…" else "搜索已停止，可返回图库查看未处理图片。")
            }
        }
    }
    if(vm.busy){
        LinearProgressIndicator(Modifier.fillMaxWidth())
        Footer(vm.status,"已返回 ${vm.found.size} 组"){Action("取消"){vm.cancel()}}
    }else{
        if(vm.saved.isNotEmpty())Action("查看已保存的 ${vm.saved.size} 张"){vm.screen=2}
        Footer("已选 $n 张",folderOptions[vm.folder]){
            Action("下载并替换",n>0){vm.download(replace=true)}
            Primary("下载",n>0){vm.download()}
        }
    }
}

@Composable fun ColumnScope.Comparison(vm:AppState,remove:(Saved?)->Unit){
    var review by remember {mutableStateOf<Saved?>(null)}
    val count=vm.removable().size
    if(vm.error.isBlank() && !vm.busy && !vm.trashBusy && count>0)when(vm.replaceAfterDownload){
        true->LaunchedEffect(Unit){
            vm.replaceAfterDownload=null
            remove(null)
        }
        false->AlertDialog(onDismissRequest={vm.replaceAfterDownload=null},
            title={Text("要移除 $count 张旧图吗？")},
            text={Text("已保存分辨率更高的对应图片。旧图将移入系统回收站，其他图片会保留。")},
            dismissButton={Action("保留旧图"){vm.replaceAfterDownload=null}},
            confirmButton={Action("移入回收站"){vm.replaceAfterDownload=null;remove(null)}})
        null->Unit
    }
    Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween){
        Action("‹ 搜索结果",!vm.trashBusy){vm.screen=1}
        Action("返回选图",!vm.trashBusy){vm.toGallery()}
    }
    LazyColumn(Modifier.weight(1f),verticalArrangement=Arrangement.spacedBy(10.dp)){
        items(vm.saved,key={it.new.uri}){s->
            Panel {
                Row(horizontalArrangement=Arrangement.spacedBy(10.dp)){
                    listOf(s.old,s.new).forEach {p->
                        Column(Modifier.weight(1f)){
                            val caption=(if(p==s.old)"旧图 " else "新图 ")+p.size+" · "+fileSize(p.bytes)
                            Cover(p.uri,Modifier.fillMaxWidth().aspectRatio(1f).previewTouch(vm,Focus(photo=p)))
                            Hint(caption)
                        }
                    }
                }
                Spacer(Modifier.height(7.dp))
                Text(s.name,fontSize=13.sp)
                Hint(when{
                    s.old.uri in vm.trashed->"旧图已移入回收站"
                    s.old.gif->"已保留 GIF 原图，单帧匹配无法核对完整动画"
                    s.old.uri in vm.replacementIssues->vm.replacementIssues.getValue(s.old.uri)
                    !s.same->"新旧图画面或比例有差异，已保留旧图"
                    !s.improved->"新图分辨率未提高，已保留旧图"
                    !s.eligible->"旧图无法由系统相册管理，请在原应用中处理"
                    else->"同图且分辨率更高，可清理旧图"
                })
                if(!s.same && s.canReplace && s.old.uri !in vm.trashed &&
                    vm.saved.none {it.old.uri==s.old.uri && it.eligible}){
                    Action("人工核对旧图",!vm.trashBusy){review=s}
                }
            }
        }
    }
    review?.let {s->
        AlertDialog(onDismissRequest={review=null},title={Text("确认是同一张图？")},text={
            Column {
                Row(horizontalArrangement=Arrangement.spacedBy(6.dp)){
                    Cover(s.old.uri,Modifier.weight(1f).aspectRatio(1f),fit=true)
                    Cover(s.new.uri,Modifier.weight(1f).aspectRatio(1f),fit=true)
                }
                Text("自动比对没有通过，可能是不同差分。确认右侧新图可替代左侧旧图后，再将旧图移入回收站。")
            }
        },confirmButton={Action("确认替换此图"){review=null;remove(s)}},
            dismissButton={Action("保留旧图"){review=null}})
    }
    val summary=removalSummary(vm.saved.map {it.old.uri},vm.trashed)
    Footer("已保存 ${vm.saved.size} 张",if(vm.trashBusy)"正在核对回收站…" else summary+"旧图"){
        if(count>0)Button(onClick={remove(null)},enabled=!vm.trashBusy,colors=ButtonDefaults.buttonColors(containerColor=MaterialTheme.colorScheme.error)){
            Text("移除 $count 张旧图")
        } else Primary("完成",!vm.trashBusy){vm.toGallery()}
    }
}
