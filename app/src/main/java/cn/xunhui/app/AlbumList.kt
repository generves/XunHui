package cn.xunhui.app

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.lazy.grid.*
import androidx.compose.foundation.shape.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.*

@Composable private fun NameDialog(vm:AppState,close:()->Unit,id:String?=null,photos:List<Photo> = emptyList()){
    var name by remember {mutableStateOf(vm.albumIndex.names[id].orEmpty())}
    val duplicate=vm.albumIndex.names.any {it.key!=id && it.value==name.trim()}
    AlertDialog(onDismissRequest=close,title={Text(if(id==null)"新建相册" else "重命名相册")},
        text={Column {
            OutlinedTextField(name,{name=it.take(80)},label={Text("相册名称")},singleLine=true)
            if(duplicate)Hint("已有同名相册，请换一个名称")
        }},confirmButton={Action(if(id==null)"新建" else "保存",name.isNotBlank() && !duplicate){
            if(id==null)vm.newAlbum(name.trim(),photos) else vm.renameAlbum(id,name.trim())
            close()
        }},dismissButton={Action("取消",click=close)})
}

@Composable fun AddToAlbum(vm:AppState,photos:List<Photo>,close:()->Unit){
    var creating by remember {mutableStateOf(false)}
    if(creating){NameDialog(vm,close,photos=photos);return}
    AlertDialog(onDismissRequest=close,title={Text("加入相册 · ${photos.size} 张")},text={
        LazyColumn(Modifier.fillMaxWidth().heightIn(max=396.dp)){
            item {Action("＋ 新建相册"){creating=true}}
            items(vm.albumIndex.names.keys.toList(),key={it}){id->
                val existing=vm.albumIndex.members
                val count=photos.count {id !in existing[it.key].orEmpty()}
                Row(Modifier.fillMaxWidth().clickable(count>0){vm.members(id,photos,true);close()}.padding(vertical=10.dp),
                    verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(10.dp)){
                    AlbumCover(vm.albumGroups[id].orEmpty(),Modifier.size(48.dp))
                    Column(Modifier.weight(1f)){
                        Text(vm.albumIndex.names[id].orEmpty(),maxLines=1,overflow=TextOverflow.Ellipsis)
                        Hint(if(count==0)"已全部加入" else "可加入 $count 张")
                    }
                }
            }
        }
    },confirmButton={Action("取消",click=close)})
}

@Composable private fun AlbumCover(photos:List<Photo>,modifier:Modifier){
    val colors=MaterialTheme.colorScheme
    Box(modifier.clip(RoundedCornerShape(14.dp)).background(colors.surfaceVariant),contentAlignment=Alignment.Center){
        if(photos.isNotEmpty())Cover(photos.first().uri,Modifier.fillMaxSize())
        else Icon(androidx.compose.ui.res.painterResource(R.drawable.ic_grid),null,Modifier.size(30.dp),tint=colors.onSurfaceVariant)
    }
}

@Composable fun AlbumTools(vm:AppState,id:String){
    var menu by remember{mutableStateOf(false)}
    var rename by remember{mutableStateOf(false)}
    var deleting by remember{mutableStateOf(false)}
    Box {
        TextButton(onClick={menu=true}){
            Text("编辑")
            Icon(androidx.compose.ui.res.painterResource(R.drawable.ic_chevron),null,Modifier.padding(start=4.dp).size(12.dp))
        }
        DropdownMenu(menu,{menu=false},shape=RoundedCornerShape(20.dp)){
            DropdownMenuItem({Text("重命名相册")},{menu=false;rename=true})
            DropdownMenuItem({Text("删除相册",color=MaterialTheme.colorScheme.error)},{menu=false;deleting=true})
        }
    }
    if(rename)NameDialog(vm,{rename=false},id)
    if(deleting)AlertDialog(onDismissRequest={deleting=false},title={Text("删除「${vm.albumIndex.names[id]}」？")},
        text={Text("仅删除寻绘里的这个相册。手机原图和其他相册都会保留。")},
        confirmButton={TextButton(onClick={deleting=false;vm.deleteAlbum(id)}){Text("删除相册",color=MaterialTheme.colorScheme.error)}},
        dismissButton={Action("取消"){deleting=false}})
}

@Composable fun ColumnScope.AlbumList(vm:AppState,access:Int,request:()->Unit){
    val importing=vm.importing
    val search=vm.mode==1 && !importing
    var creating by remember { mutableStateOf(false) }
    val folders=if(importing)vm.folders else vm.albumGroups
    var imports by remember {mutableStateOf<Set<String>>(emptySet())}
    val draft=when{importing->imports;search->vm.albums;else->vm.classifyIds}
    var query by remember(importing,search){mutableStateOf("")}
    fun title(id:String)=if(importing)albumName(id) else vm.albumIndex.names[id].orEmpty()
    val visible=remember(folders,query,vm.albumIndex,importing){
        folders.keys.filter {title(it).contains(query.trim(),true) || (importing && it.contains(query.trim(),true))}
            .sortedWith(compareBy<String>{it==RETRY_ALBUM}.thenBy{if(importing)0 else if(it.startsWith("@artist:"))0 else 1}.thenBy{title(it).lowercase()})
    }
    fun choose(ids:Set<String>){
        when{
            importing->imports=ids
            search->{vm.albums=ids;vm.fine=vm.fine.filterKeys {it in ids};vm.remember()}
            else->vm.classifyIds=ids
        }
    }
    fun toggle(id:String)=choose(if(id in draft)draft-id else draft+id)
    val colors=MaterialTheme.colorScheme
    Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically){
        if(importing)Action("‹ 返回"){vm.importing=false}
        Text(when{importing->"设备相册";search->"选择相册";else->"我的相册"},
            Modifier.weight(1f).padding(start=5.dp),fontWeight=FontWeight.Bold,fontSize=22.sp)
        if(!importing){
            Action("从设备导入"){vm.importing=true}
            if(!search)Action("＋ 新建"){creating=true}
        }
    }
    if(creating)NameDialog(vm,{creating=false})
    if(access==1)Action("仅显示已授权的照片 · 调整权限",click=request)
    if(folders.isEmpty()){
        Column(Modifier.weight(1f).fillMaxWidth().padding(horizontal=28.dp),horizontalAlignment=Alignment.CenterHorizontally,
            verticalArrangement=Arrangement.Center){
            Icon(androidx.compose.ui.res.painterResource(R.drawable.ic_grid),null,Modifier.size(54.dp),tint=colors.primary)
            Spacer(Modifier.height(18.dp))
            Text(if(importing)"没有可导入的相册" else "还没有相册",fontWeight=FontWeight.Bold,fontSize=20.sp)
            Spacer(Modifier.height(7.dp))
            Hint(if(importing)"请检查照片访问权限" else "寻绘相册独立整理图片，不移动或复制手机原图。")
            Spacer(Modifier.height(20.dp))
            if(!importing)Primary("从设备导入"){vm.importing=true}
        }
        return
    }
    OutlinedTextField(query,{query=it},singleLine=true,shape=RoundedCornerShape(18.dp),
        placeholder={Text(if(importing)"搜索相册名称或路径" else "搜索相册名称")},modifier=Modifier.fillMaxWidth().padding(top=7.dp))
    Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically){
        Hint("${visible.size} 个相册",Modifier.weight(1f).padding(start=6.dp))
        if(draft.isNotEmpty())Action("取消选择"){choose(emptySet())}
        Action("全选",visible.isNotEmpty()){choose(draft+visible)}
    }
    if(visible.isEmpty())Hint("没有匹配的相册")
    val grid=rememberLazyGridState()
    LaunchedEffect(importing,search,query,folders.keys){grid.scrollToItem(0)}
    LazyVerticalGrid(GridCells.Fixed(2),Modifier.weight(1f),state=grid,verticalArrangement=Arrangement.spacedBy(14.dp),
        horizontalArrangement=Arrangement.spacedBy(12.dp),contentPadding=PaddingValues(bottom=10.dp)){
        items(visible,key={it}){id->
            val checked=id in draft
            val pictures=folders[id].orEmpty()
            Column(Modifier.clip(RoundedCornerShape(15.dp)).combinedClickable(
                onClick={if(search || importing)toggle(id) else vm.openAlbum(id)},
                onLongClick={if(search)vm.openAlbum(id) else toggle(id)})){
                Box{
                    AlbumCover(pictures,Modifier.fillMaxWidth().aspectRatio(1.38f)
                        .then(if(checked)Modifier.border(2.dp,colors.primary,RoundedCornerShape(14.dp)) else Modifier))
                    Box(Modifier.align(Alignment.TopEnd).size(44.dp).clickable{toggle(id)},contentAlignment=Alignment.Center){
                        Box(Modifier.background(colors.surface.copy(alpha=.94f),CircleShape).padding(2.dp)){Tick(checked,21)}
                    }
                }
                Text(title(id),Modifier.padding(start=4.dp,top=5.dp),fontSize=16.sp,fontWeight=FontWeight.SemiBold,
                    maxLines=1,overflow=TextOverflow.Ellipsis)
                val detail=when{
                    importing->id
                    search && checked && id in vm.fine->"已细选 ${pictures.count { it.key in vm.fine[id].orEmpty() }} 张"
                    id==RETRY_ALBUM->"未确认画师"
                    id.startsWith("@artist:")->"画师"
                    id.startsWith("@device:")->"已导入"
                    else->""
                }
                Hint("${pictures.size} 张"+if(detail.isEmpty())"" else " · $detail",Modifier.padding(start=4.dp))
            }
        }
    }
    val fine=if(search)vm.fine else emptyMap()
    val selected=remember(draft,folders,fine){selectedPhotos(folders,draft,fine)}
    Hint(when{
        importing->"导入当前照片，再次导入会补充新增图片。"
        search->"点按可多选，长按相册可细选图片。"
        draft.isNotEmpty()->"仅发送缺少画师名的图片缩略图，已有画师名的直接分类。"
        else->"点按进入，勾选后可按画师分类。橙点表示有高清图。"
    },Modifier.padding(horizontal=6.dp,vertical=4.dp))
    Footer("已选 ${draft.size} 个相册","共 ${selected.size} 张"){
        when{
            importing->Primary("导入",draft.isNotEmpty()){vm.importAlbums(folders.filterKeys {it in imports})}
            search->Primary("开始搜索",selected.isNotEmpty()){vm.search(selected)}
            else->Primary("按画师分类",selected.isNotEmpty()){vm.classify(selected)}
        }
    }
}
