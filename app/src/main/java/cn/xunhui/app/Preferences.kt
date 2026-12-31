package cn.xunhui.app

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.*

@Composable fun Choice(label:String,values:List<String>,current:Int,onChange:(Int)->Unit){
    var show by remember { mutableStateOf(false) }
    Row(Modifier.fillMaxWidth().clickable { show=true },verticalAlignment=Alignment.CenterVertically){
        Text(label,Modifier.weight(1f),fontSize=15.sp)
        Box{
            Action(values[current]+"  ⌄"){show=true}
            DropdownMenu(show,{show=false}){
                values.forEachIndexed { i,name->
                    DropdownMenuItem(text={Text(name+if(i==current)"  ✓" else "")},onClick={onChange(i);show=false})
                }
            }
        }
    }
}

private val shades=listOf(
    "海蓝" to (Color(0xff006aea) to Color(0xff59adff)),
    "鸢尾" to (Color(0xff6451d9) to Color(0xffb3a1ff)),
    "莓红" to (Color(0xffbf375e) to Color(0xffff82a1)),
    "琥珀" to (Color(0xffab530e) to Color(0xffffb45d)),
    "松绿" to (Color(0xff16784e) to Color(0xff54da98)),
    "青碧" to (Color(0xff00777f) to Color(0xff54d4db)),
    "石墨" to (Color(0xff424751) to Color(0xffd3d6db))
)
fun accent(index:Int,dark:Boolean)=shades[index].second.let{if(dark)it.second else it.first}

@Composable private fun Swatches(label:String,current:Int,select:(Int)->Unit){
    val dark=MaterialTheme.colorScheme.background.luminance()<.5f
    Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween){
        Text(label,fontSize=15.sp)
        Hint(shades[current].first)
    }
    Row(Modifier.fillMaxWidth().padding(vertical=3.dp)){
        shades.forEachIndexed { index,pair->
            val ink=accent(index,dark)
            Box(Modifier.weight(1f).height(46.dp).semantics{contentDescription=label+pair.first}
                .selectable(current==index){ select(index) },contentAlignment=Alignment.Center){
                Box(Modifier.size(35.dp).border(2.dp,if(current==index)ink else Color.Transparent,CircleShape)
                    .padding(5.dp).background(ink,CircleShape))
            }
        }
    }
}

@Composable fun Preferences(vm:AppState) {
    val auth=remember {vm.accounts()}
    var sauce by remember { mutableStateOf(auth.sauce) }
    var login by remember { mutableStateOf(auth.login) }
    var key by remember { mutableStateOf(auth.key) }
    val context=LocalContext.current
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).imePadding(),verticalArrangement=Arrangement.spacedBy(10.dp)){
        Hint("个性化")
        Panel {
            Choice("显示模式",themeOptions,vm.theme){vm.theme=it;vm.remember()}
            Swatches("主色调 · 按钮与选取线",vm.primary){vm.primary=it;vm.remember()}
            Swatches("副色调 · 选区与图片边框",vm.secondary){vm.secondary=it;vm.remember()}
            Choice("每行图片",(3..6).map{"$it 张"},vm.columns-3){vm.columns=it+3;vm.remember()}
        }
        Hint("保存图片")
        Panel {
            Choice("保存位置",folderOptions,vm.folder){vm.folder=it;vm.remember()}
            Choice("命名规则",namingOptions,vm.naming){vm.naming=it;vm.remember()}
            val name=targetName(Version("Pixiv","","画师","作品","https://i.pximg.net/83430102_p1.jpg",pixiv="83430102",page=1),vm.naming,"jpg")
            Hint("示例　"+listOf("Pictures/寻绘/","Pictures/寻绘/画师/","原相册/")[vm.folder]+name)
            if(vm.folder==2)Hint("原相册不可写或通过分享导入时，保存到 Pictures/寻绘。")
        }
        Hint("搜图服务")
        Panel {
            val signedIn=vm.pixiv.enabled
            var clearing by remember {mutableStateOf(false)}
            Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically){
                Text("Pixiv",Modifier.weight(1f),fontSize=16.sp)
                Hint(if(clearing)"正在退出…" else if(signedIn)"已登录" else "未登录")
            }
            Hint(if(signedIn)"搜图、预览和原图下载使用当前账号的可见范围。登录过期后需重新验证。"
                else "未登录时仅查找公开作品。通过官网登录后，寻绘会在本机保留会话，不保存密码。")
            if(signedIn)Action("退出账号",!clearing){
                clearing=true
                vm.clearAccountResults()
                vm.pixiv.logout { clearing=false;vm.notice="已退出寻绘中的 Pixiv 账号" }
            }else Action("登录 Pixiv",!clearing){vm.loggingIn=true}
        }
        Panel {
            Text("IQDB · Danbooru",fontSize=16.sp)
            Hint("默认通过 IQDB 查找 Danbooru 收录的图片。填入 Danbooru 账号和 API 密钥后改用其官方接口。密钥仅保存在本机。")
            Spacer(Modifier.height(8.dp))
            OutlinedTextField(login,{login=it},Modifier.fillMaxWidth(),label={Text("Danbooru 用户名")},singleLine=true)
            OutlinedTextField(key,{key=it},Modifier.fillMaxWidth(),label={Text("Danbooru API 密钥")},singleLine=true,visualTransformation=PasswordVisualTransformation())
            Action("管理 Danbooru 密钥"){context.browse("https://danbooru.donmai.us/profile")}
            HorizontalDivider()
            Spacer(Modifier.height(8.dp))
            Text("SauceNAO",fontSize=16.sp)
            Hint("填入密钥后同时搜索插画来源。留空时不向该服务发送图片。")
            OutlinedTextField(sauce,{sauce=it},Modifier.fillMaxWidth(),label={Text("SauceNAO API 密钥")},singleLine=true,visualTransformation=PasswordVisualTransformation())
            Action("获取 SauceNAO 密钥"){context.browse("https://saucenao.com/user.php?page=search-api")}
            Primary("保存搜图设置",login.isBlank()==key.isBlank()){ vm.saveAccounts(sauce,login,key) }
            if(login.isBlank()!=key.isBlank())Hint("用户名和密钥需同时填写，或同时清空。")
        }
        Panel {
            Text("关于隐私",fontSize=16.sp)
            Hint("图库扫描在本机完成。点「开始搜索」或「重搜」会直接向搜图服务发送去除元数据的缩略图。Pixiv 登录状态只用于 Pixiv 相关请求。登录后的结果仅在本次运行中缓存，退出账号时清除。")
        }
        Spacer(Modifier.height(14.dp))
    }
}
