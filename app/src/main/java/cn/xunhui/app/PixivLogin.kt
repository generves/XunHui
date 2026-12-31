package cn.xunhui.app

import android.annotation.SuppressLint
import android.content.Context
import android.webkit.*
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.edit
import kotlinx.coroutines.*
import okhttp3.Cookie
import okhttp3.CookieJar
import okhttp3.HttpUrl
import java.io.IOException

internal fun pixivResource(url:HttpUrl) = url.isHttps && url.port==443 &&
    (url.host=="www.pixiv.net" || url.host=="i.pximg.net")

// Let WebView enforce cookie domain/path scope separately for the artwork and image hosts.
internal object PixivCookies:CookieJar {
    override fun loadForRequest(url:HttpUrl):List<Cookie>{
        if(!pixivResource(url))return emptyList()
        val header=CookieManager.getInstance().getCookie(url.toString()) ?: return emptyList()
        return header.split(';').mapNotNull {Cookie.parse(url,it.trim())}
    }
    override fun saveFromResponse(url:HttpUrl,cookies:List<Cookie>){
        if(Net.usePixiv && pixivResource(url))cookies.forEach {CookieManager.getInstance().setCookie(url.toString(),it.toString())}
    }
}

class PixivSession(context:Context) {
    private val prefs=context.getSharedPreferences("settings",Context.MODE_PRIVATE)
    var enabled by mutableStateOf(prefs.getBoolean("pixivSession",false))
        private set
    private var checked=0L
    init { Net.usePixiv=enabled }

    private fun activate(value:Boolean){
        Net.usePixiv=value
        enabled=value
        prefs.edit { putBoolean("pixivSession",value) }
    }
    suspend fun verify():Boolean {
        val ok=Net.checkLogin()
        if(ok){
            withContext(Dispatchers.IO){CookieManager.getInstance().flush()}
            checked=android.os.SystemClock.elapsedRealtime()
        }
        activate(ok)
        return ok
    }
    suspend fun requireValid(){
        if(checked>0 && android.os.SystemClock.elapsedRealtime()-checked<600_000L)return
        if(!verify())throw IOException("Pixiv 登录已失效")
    }
    fun logout(done:()->Unit){
        activate(false)
        checked=0L
        WebStorage.getInstance().deleteAllData()
        CookieManager.getInstance().removeAllCookies {CookieManager.getInstance().flush();done()}
    }
}

private const val loginUrl="https://accounts.pixiv.net/login?return_to=https%3A%2F%2Fwww.pixiv.net%2F"

@SuppressLint("SetJavaScriptEnabled")
@Composable fun PixivLogin(vm:AppState,close:()->Unit){
    val scope=rememberCoroutineScope()
    var checking by remember{mutableStateOf(false)}
    var loading by remember{mutableStateOf(true)}
    var hint by remember{mutableStateOf("请在 Pixiv 官方页面登录，完成后点右上角验证。")}
    var web by remember{mutableStateOf<WebView?>(null)}
    fun verify(){
        if(checking)return
        checking=true
        scope.launch {
            try {
                if(vm.pixiv.verify()){
                    vm.clearAccountResults()
                    close()
                    vm.notice="Pixiv 已登录"
                }else hint="尚未登录，请完成官网验证后再试。"
            }catch(e:CancellationException){throw e}
            catch(_:Exception){hint="无法连接 Pixiv，请检查网络后重新验证。"}
            finally {checking=false}
        }
    }
    BackHandler { if(web?.canGoBack()==true)web?.goBack() else close() }
    Column(Modifier.fillMaxSize()){
        Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween){
            Action("关闭",click=close)
            Action("重新加载"){web?.loadUrl(loginUrl)}
            Action(if(checking)"验证中…" else "验证登录",!checking){verify()}
        }
        Hint(hint,Modifier.padding(horizontal=8.dp,vertical=6.dp))
        if(loading || checking)LinearProgressIndicator(Modifier.fillMaxWidth())
        AndroidView(modifier=Modifier.fillMaxWidth().weight(1f),factory={ ctx->
            WebView(ctx).apply {
                web=this
                settings.javaScriptEnabled=true
                settings.domStorageEnabled=true
                settings.allowFileAccess=false
                settings.allowContentAccess=false
                settings.mixedContentMode=WebSettings.MIXED_CONTENT_NEVER_ALLOW
                settings.cacheMode=WebSettings.LOAD_NO_CACHE
                webViewClient=object:WebViewClient(){
                    override fun shouldOverrideUrlLoading(view:WebView,r:WebResourceRequest):Boolean{
                        val u=r.url
                        if(u.scheme!="https")return true
                        if(!r.isForMainFrame)return false
                        if(u.port !in listOf(-1,443) || u.host !in listOf("accounts.pixiv.net","www.pixiv.net","pixiv.net")){
                            hint="请使用 Pixiv 官网提供的账号登录方式，外部跳转未打开。"
                            return true
                        }
                        return false
                    }
                    override fun onPageFinished(view:WebView,url:String){
                        loading=false
                        if(url.startsWith("https://www.pixiv.net/"))verify()
                    }
                    override fun onReceivedError(view:WebView,r:WebResourceRequest,e:WebResourceError){
                        if(r.isForMainFrame){loading=false;hint="登录页加载失败，请检查网络后重新加载。"}
                    }
                }
                loadUrl(loginUrl)
            }
        },onRelease={it.stopLoading();it.destroy()})
    }
}
