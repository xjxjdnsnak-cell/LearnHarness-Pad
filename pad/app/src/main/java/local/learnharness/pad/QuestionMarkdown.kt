package local.learnharness.pad

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Color
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import org.json.JSONArray
import android.text.TextUtils
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.layout
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import java.io.ByteArrayInputStream
import org.json.JSONObject
import org.json.JSONTokener

private const val ORIGIN = "https://pad.invalid/"

// The reader can only load bundled scripts, CSS and fonts. No JS bridge or URL navigation.
private class QuestionAssets(private val context: Context, private val choose:(Int,Int)->Unit,
                             private val ready: () -> Unit) : WebViewClient() {
    override fun onPageFinished(view: WebView, url: String) = ready()
    override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest):Boolean {
        val url=request.url.toString()
        if(request.isForMainFrame && request.hasGesture() && url.startsWith(ORIGIN+"answer/")) {
            val parts=request.url.pathSegments
            if(parts.size==3) choose(parts[1].toIntOrNull() ?: -1,parts[2].toIntOrNull() ?: -1)
        }
        return true
    }

    override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? {
        // WebView also intercepts the in-memory document created by loadDataWithBaseURL.
        if (request.isForMainFrame && request.url.scheme == "data") return null
        val name = request.url.toString().removePrefix(ORIGIN)
        val mime = when (name) {
            "marked.umd.js", "purify.min.js", "katex.min.js", "question.js" -> "application/javascript"
            "katex.min.css", "question.css" -> "text/css"
            else -> if (name.matches(Regex("fonts/KaTeX_[a-zA-Z0-9-]+[.]woff2"))) "font/woff2" else null
        }
        if (mime != null && request.url.toString() == ORIGIN + name) {
            val stream = runCatching { context.assets.open("question/$name") }.getOrNull()
            if (stream != null) return WebResourceResponse(mime, null, stream)
        }
        return WebResourceResponse("text/plain","UTF-8",403,"Blocked",emptyMap(),ByteArrayInputStream(byteArrayOf()))
    }
}

@SuppressLint("SetJavaScriptEnabled")
private class QuestionView(context: Context) : WebView(context) {
    private var shown: String? = null
    private var loaded = false
    private var style=""
    private var labels=emptyList<String>()
    private var rows:AnswerRows?=null
    private var revision=0
    var onChoice:(String,Int)->Unit={_,_->}
    var onTypesetFailure:()->Unit={}
    private var pressedRevision=0
    private val touchSlop=ViewConfiguration.get(context).scaledTouchSlop
    private var tap=false
    private var start=Dot(0f,0f)
    private data class Mark(val path:Path,val badge:Dot)
    private val marks=mutableMapOf<Excerpt,Mark>()
    private var excerpts=emptyList<Excerpt>()
    private val unit=resources.displayMetrics.density
    private val badge=Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color=0xff2859ab.toInt()
        textSize=14f*unit
        textAlign=Paint.Align.CENTER
    }
    fun references(items:List<Excerpt>) {
        if(items==excerpts)return
        excerpts=items
        marks.keys.retainAll(items.toSet())
        invalidate()
    }
    private fun choose(stamp:Int,index:Int) {
        val ticket=rows ?: return
        if (isShown && visibility==VISIBLE && stamp==revision && ticket.enabled && index in labels.indices)
            onChoice(ticket.choice.token,index)
    }
    var selection: ReaderQuotes? = null
    var feedback: Feedback? = null
    var from = "prompt"
    private val points = mutableListOf<Dot>()
    private val pen = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style=Paint.Style.STROKE
        color=0xff3768ad.toInt()
        strokeWidth=2.2f*resources.displayMetrics.density
        strokeCap=Paint.Cap.ROUND
        strokeJoin=Paint.Join.ROUND
    }
    private val path=Path()
    private var pointer = -1
    private var ticket = 0

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        for ((item,mark) in marks) {
            val index=excerpts.indexOf(item)
            if(index<0)continue
            canvas.drawPath(mark.path,pen)
            val x=mark.badge.x
            val y=mark.badge.y
            badge.color=0xff2859ab.toInt()
            canvas.drawCircle(x,y,14*unit,badge)
            badge.color=Color.WHITE
            canvas.drawText((index+1).toString(),x,y-(badge.ascent()+badge.descent())/2, badge)
        }
        if (points.isEmpty()) return
        canvas.save()
        canvas.translate(scrollX.toFloat(),scrollY.toFloat())
        canvas.drawPath(path,pen)
        canvas.restore()
    }

    override fun onTouchEvent(e: MotionEvent): Boolean {
        val quotes=selection ?: return super.onTouchEvent(e)
        val action=e.actionMasked
        if (pointer<0) {
            if (action!=MotionEvent.ACTION_DOWN || e.getToolType(0)!=MotionEvent.TOOL_TYPE_STYLUS)
                return super.onTouchEvent(e)
            parent?.requestDisallowInterceptTouchEvent(true)
            pointer=e.getPointerId(0)
            pressedRevision=revision
            tap=true
            start=Dot(e.x,e.y)
            ticket=quotes.begin(feedback)
            path.reset()
            path.moveTo(e.x,e.y)
        }
        val i=e.findPointerIndex(pointer)
        val cancelled=i<0 || action==MotionEvent.ACTION_CANCEL ||
            (android.os.Build.VERSION.SDK_INT>=33 && e.flags and MotionEvent.FLAG_CANCELED!=0 && e.actionIndex==i)
        val end=(action==MotionEvent.ACTION_UP || action==MotionEvent.ACTION_POINTER_UP) && e.actionIndex==i
        if (!cancelled) {
            fun point(x: Float,y: Float) {
                val p=Dot(x,y)
                if (tap && p.distance(start)>touchSlop) tap=false
                if (points.isNotEmpty() && points.last().distance(p)<pen.strokeWidth/2) return
                points.add(p)
                path.lineTo(x,y)
            }
            for (n in 0 until e.historySize) point(e.getHistoricalX(i,n),e.getHistoricalY(i,n))
            point(e.getX(i),e.getY(i))
        }
        if (cancelled || end) {
            parent?.requestDisallowInterceptTouchEvent(false)
            pointer=-1
            val shape=if (cancelled || width<=0) null else Region.from(points,1f/resources.displayMetrics.density)
            points.clear()
            val stamp=ticket
            val origin=from
            if(cancelled || tap || width<=0) {
                quotes.cancelStroke(stamp)
                if(!cancelled && tap && width>0 && rows?.enabled==true) {
                    val rev=pressedRevision
                    val x=start.x/width
                    val y=start.y/width
                    evaluateJavascript("window.optionAt && window.optionAt($x,$y,$rev)") {
                        choose(rev,it?.toIntOrNull() ?: -1)
                    }
                }
            } else if(shape==null) quotes.finish(stamp,origin,"")
            else {
                // Region.from turns a diagonal into a rectangle. Draw the
                // region we actually quote, anchored to the scrolled page.
                val dx=scrollX.toFloat()
                val dy=scrollY.toFloat()
                val trace=Path().apply {
                    moveTo(shape.outline.first().x,shape.outline.first().y)
                    for (p in shape.outline) lineTo(p.x,p.y)
                    close()
                    offset(dx,dy)
                }
                val anchor=shape.box.badge(Area(0f,0f,width.toFloat(),height.toFloat()),17f*unit,
                    marks.values.map { Dot(it.badge.x-dx,it.badge.y-dy) })
                val coords=shape.outline.joinToString(",","[","]") { "[${it.x/width},${it.y/width}]" }
                evaluateJavascript("window.quoteAt && window.quoteAt($coords)") { json ->
                    val text=runCatching { JSONTokener(json).nextValue() as? String }.getOrNull()
                    val item=quotes.finish(stamp,origin,text.orEmpty())
                    if (item!=null) {
                        marks[item]=Mark(trace,Dot(anchor.x+dx,anchor.y+dy))
                        invalidate()
                    }
                }
            }
        }
        invalidate()
        return true
    }

    init {
        setBackgroundColor(Color.TRANSPARENT)
        isHorizontalScrollBarEnabled = false
        settings.apply {
            allowFileAccess = false
            allowContentAccess = false
            blockNetworkLoads = true
            javaScriptEnabled = true
            setSupportZoom(false)
        }
        webViewClient = QuestionAssets(context.applicationContext,::choose) {
            loaded = true
            render()
        }
    }

    // Do not replace the document on selection, confidence or sync updates.
    private fun markAnswers() {
        if(labels.isEmpty())return
        val state=rows
        if(state==null) {
            evaluateJavascript("window.markAnswers && window.markAnswers($revision,false,[],false)",null)
            return
        }
        val checked=JSONArray(labels.indices.filter(state::checked))
        evaluateJavascript("window.markAnswers && window.markAnswers($revision,${state.choice.multi},$checked,${state.enabled})",null)
    }
    private fun render() {
        val value=JSONObject.quote(shown.orEmpty())
        val key=shown
        val count=labels.size
        val script="""(function(){
            if(!window.renderQuestion) return false;
            window.renderQuestion($value,${JSONArray(labels)},"$style");
            return document.querySelectorAll("#question .options > button").length===$count;
        })()"""
        evaluateJavascript(script) {
            if (count>0 && key==shown && labels.size==count && it!="true")onTypesetFailure()
        }
        markAnswers()
    }

    fun showQuestion(text:String,options:List<String>,appearance:String,answer:AnswerRows?) {
        val content=shown!=text || labels!=options || style!=appearance
        if (!content && rows==answer) return
        revision++
        rows=answer
        if (!content) {
            if(loaded)markAnswers()
            return
        }
        val first=shown==null
        shown=text
        labels=options
        style=appearance
        marks.clear()
        if (loaded) return render()
        if (!first) return
        scrollTo(0,0)
        // Keep the escaped source readable if local typesetting fails.
        val html = """<!doctype html><html lang="zh-CN"><head>
            <meta charset="utf-8">
            <meta name="viewport" content="width=device-width, initial-scale=1">
            <meta http-equiv="Content-Security-Policy" content="default-src 'none'; script-src 'self'; style-src 'self' 'unsafe-inline'; font-src 'self'; base-uri 'none'; form-action 'none'">
            <link rel="stylesheet" href="katex.min.css">
            <link rel="stylesheet" href="question.css">
            <script defer src="marked.umd.js"></script>
            <script defer src="purify.min.js"></script>
            <script defer src="katex.min.js"></script>
            <script defer src="question.js"></script>
            </head><body><main id="question" class="source">${TextUtils.htmlEncode(text)}</main></body></html>"""
        loadDataWithBaseURL(ORIGIN,html,"text/html","UTF-8",null)
    }
}

@Composable
internal fun QuestionMarkdown(prompt: String, maxHeight: Int = 150, quotes: ReaderQuotes? = null,
                              feedback: Feedback? = null, from: String = "prompt", visible:Boolean=true,
                              style:String="", options:List<String> = emptyList(), rows:AnswerRows?=null,
                              onChoice:(String,Int)->Unit={_,_->}, onTypesetFailure:()->Unit={}) {
    // A hidden prompt keeps its layout width and DOM. Do not shrink the WebView
    // to zero: that would reset scrollLeft in formulas, tables and code blocks.
    val size = Modifier.layout { child,constraints ->
        val box=child.measure(constraints)
        layout(box.width,if(visible)box.height else constraints.minHeight) {
            if(visible)box.placeRelative(0,0)
        }
    }.fillMaxWidth().heightIn(min = 36.dp, max = maxHeight.dp)
    if (WebView.getCurrentWebViewPackage() == null) {
        Text(prompt,size.verticalScroll(rememberScrollState()))
        return
    }
    AndroidView(factory = { QuestionView(it) }, modifier = size,
        onRelease = { it.destroy() }, update = {
            it.visibility=if(visible)View.VISIBLE else View.INVISIBLE
            it.selection=quotes.takeIf { visible }
            it.feedback=feedback
            it.from=from
            it.onChoice=onChoice
            it.onTypesetFailure=onTypesetFailure
            it.references(quotes?.items?.toList().orEmpty())
            it.showQuestion(prompt,options,style,rows)
        })
}
