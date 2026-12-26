package local.learnharness.pad

import android.annotation.SuppressLint
import android.content.Context
import android.view.ViewGroup.LayoutParams
import android.webkit.*
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import java.io.ByteArrayInputStream

@Composable
internal fun DemoButton(lesson:Lesson, enabled:Boolean=true) {
    if(lesson.demo!=null) TextButton(
        onClick=lesson::show, enabled=enabled,
        contentPadding=PaddingValues(horizontal=10.dp),
        shape=PaperStyle.curve,
        colors=ButtonDefaults.textButtonColors(containerColor=PaperStyle.paleBlue)
    ) { Text("互动演示", fontSize=14.sp, maxLines=1) }
}

@Composable
internal fun WaitingLesson(board:InkBoard) {
    val lesson=board.link.lesson
    if(lesson.check==null && lesson.demo==null) return
    val enabled=board.canRequestSubmit && !board.inkPending && board.correction==null
    Row(Modifier.fillMaxWidth().background(PaperStyle.exam).padding(horizontal=14.dp,vertical=3.dp),
        horizontalArrangement=Arrangement.spacedBy(12.dp),verticalAlignment=Alignment.CenterVertically) {
        DemoButton(lesson,enabled)
        Text(lesson.demo?.title ?: "有一道待展开的检验题",Modifier.weight(1f),
            color=PaperStyle.ink,fontSize=15.sp,maxLines=1,overflow=TextOverflow.Ellipsis)
        if(lesson.check!=null) Button(onClick={ lesson.requestCheck() },enabled=enabled && !lesson.opening,
            shape=PaperStyle.curve) { Text(if(lesson.opening)"打开中…" else "打开题目") }
    }
    HorizontalDivider(color=PaperStyle.rule)
}

@Composable
internal fun LessonViewer(lesson:Lesson,study:Boolean) {
    val item=lesson.demo ?: return
    if(!lesson.viewing) return
    Dialog(onDismissRequest=lesson::hide,properties=DialogProperties(usePlatformDefaultWidth=false)) {
        var reload by remember(item.id){ mutableIntStateOf(0) }
        Column(Modifier.fillMaxSize().background(PaperStyle.pageWhite).safeDrawingPadding()) {
            Row(Modifier.fillMaxWidth().padding(horizontal=12.dp,vertical=4.dp),
                verticalAlignment=Alignment.CenterVertically) {
                TextButton(onClick=lesson::hide) { Text(if(study)"返回本题" else "返回画布") }
                Text(item.title,Modifier.weight(1f).padding(horizontal=12.dp),color=PaperStyle.ink,
                    fontSize=17.sp,fontWeight=FontWeight.SemiBold,maxLines=2,overflow=TextOverflow.Ellipsis)
                if(lesson.offline) Text("离线演示",color=PaperStyle.muted,fontSize=13.sp)
                if(item.html!=null) TextButton(onClick={reload++}) { Text("重置") }
            }
            HorizontalDivider(color=PaperStyle.rule)
            Box(Modifier.fillMaxSize(),contentAlignment=Alignment.Center) {
                when {
                    item.large -> Text("演示较大，请在电脑查看。",color=PaperStyle.muted)
                    item.html==null -> Column(horizontalAlignment=Alignment.CenterHorizontally) {
                        CircularProgressIndicator(Modifier.size(24.dp),strokeWidth=2.dp)
                        Text("正在从电脑获取演示…",Modifier.padding(16.dp),color=PaperStyle.muted)
                    }
                    else -> key(item.id,reload) { DemoPage(item.html) }
                }
            }
        }
    }
}

@Composable
private fun DemoPage(html:String) {
    val context=LocalContext.current
    var failed by remember { mutableStateOf(false) }
    var warning by remember { mutableStateOf(false) }
    var loading by remember { mutableStateOf(true) }
    val browser=remember {
        runCatching { lessonBrowser(context,html,{ failed=true },{ warning=true },{ loading=false }) }.getOrNull()
    }
    if(browser==null || failed) {
        Text("当前演示无法打开，请重置或在电脑查看。",color=PaperStyle.muted)
    } else {
        Column(Modifier.fillMaxSize()) {
            Box(Modifier.weight(1f).fillMaxWidth(),contentAlignment=Alignment.Center) {
                AndroidView(factory={browser},modifier=Modifier.fillMaxSize(),onRelease={ it.destroy() })
                if(loading) CircularProgressIndicator(Modifier.size(24.dp),strokeWidth=2.dp)
            }
            if(warning) Text("演示运行受限。外部资源已禁用，可在电脑查看完整效果。",
                Modifier.padding(12.dp),fontSize=13.sp,color=PaperStyle.muted)
        }
    }
}

// Same origin isolation as the desktop, inside a separate, network-disabled
// WebView. Neither the Markdown bridge nor any app/native interface is present.
internal fun demoDocument(html:String):String {
    val src=html.replace("&","&amp;").replace("\"","&quot;").replace("<","&lt;").replace(">","&gt;")
    return """<!doctype html><html><head><meta charset="utf-8">
        <meta http-equiv="Content-Security-Policy" content="default-src 'none'; frame-src 'self'; script-src 'unsafe-inline'; style-src 'unsafe-inline'; img-src data: blob:; font-src data:; media-src data: blob:; connect-src 'none'; base-uri 'none'; form-action 'none'; object-src 'none'; worker-src 'none'">
        <meta name="viewport" content="width=device-width,initial-scale=1,maximum-scale=4">
        <meta name="referrer" content="no-referrer">
        <style>html,body,iframe{margin:0;padding:0;border:0;width:100%;height:100%;display:block}body{overflow:hidden;background:white}</style>
        </head><body><script>
        function fit(){if(innerHeight>0)document.documentElement.style.height=innerHeight+"px"}
        fit();addEventListener("resize",fit);addEventListener("load",fit);
        </script><iframe sandbox="allow-scripts" referrerpolicy="no-referrer" srcdoc="$src"></iframe></body></html>"""
}

@SuppressLint("SetJavaScriptEnabled")
private fun lessonBrowser(context:Context,html:String,failed:()->Unit,warn:()->Unit,ready:()->Unit)=WebView(context).apply {
    layoutParams=LayoutParams(LayoutParams.MATCH_PARENT,LayoutParams.MATCH_PARENT)
    settings.apply {
        allowFileAccess=false
        allowContentAccess=false
        blockNetworkLoads=true
        domStorageEnabled=false
        cacheMode=WebSettings.LOAD_NO_CACHE
        mixedContentMode=WebSettings.MIXED_CONTENT_NEVER_ALLOW
        javaScriptCanOpenWindowsAutomatically=false
        setSupportMultipleWindows(true)
        mediaPlaybackRequiresUserGesture=true
        builtInZoomControls=true
        displayZoomControls=false
        javaScriptEnabled=true
    }
    setDownloadListener { _,_,_,_,_->warn() }
    webChromeClient=object:WebChromeClient(){
        override fun onPermissionRequest(request:PermissionRequest) { request.deny() }
        override fun onConsoleMessage(message:ConsoleMessage):Boolean {
            if(message.messageLevel()==ConsoleMessage.MessageLevel.ERROR) warn()
            return true
        }
    }
    webViewClient=object:WebViewClient(){
        override fun shouldOverrideUrlLoading(view:WebView,request:WebResourceRequest)=true
        override fun shouldInterceptRequest(view:WebView,request:WebResourceRequest):WebResourceResponse? {
            // Serve exactly our local wrapper. The invalid origin is never
            // fetched, and no other HTTP(S) request is allowed.
            if(request.isForMainFrame && request.url.toString()=="https://lesson.invalid/") {
                return WebResourceResponse("text/html","UTF-8",ByteArrayInputStream(demoDocument(html).toByteArray()))
            }
            if(request.url.scheme in listOf("about","data","blob")) return null
            return WebResourceResponse("text/plain","UTF-8",403,"Blocked",emptyMap(),ByteArrayInputStream(byteArrayOf()))
        }
        override fun onReceivedError(view:WebView,request:WebResourceRequest,error:WebResourceError) {
            if(request.isForMainFrame) failed() else warn()
        }
        override fun onPageFinished(view:WebView,url:String) { ready() }
        override fun onRenderProcessGone(view:WebView,detail:RenderProcessGoneDetail):Boolean {
            failed()
            return true
        }
    }
    loadUrl("https://lesson.invalid/")
}
