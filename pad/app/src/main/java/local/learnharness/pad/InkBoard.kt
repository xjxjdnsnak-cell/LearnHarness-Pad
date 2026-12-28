package local.learnharness.pad

import android.content.Context
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import android.os.Build
import android.view.MotionEvent
import android.view.PointerIcon
import android.view.View
import android.widget.FrameLayout
import androidx.compose.runtime.*
import androidx.ink.authoring.InProgressStrokeId
import androidx.ink.authoring.InProgressStrokesFinishedListener
import androidx.ink.authoring.InProgressStrokesView
import androidx.ink.rendering.android.canvas.CanvasStrokeRenderer
import androidx.ink.strokes.Stroke
import androidx.input.motionprediction.MotionEventPredictor
import kotlin.math.*

enum class Panel { PEN, ADD, ERASER, SELECT, PAPER, SETTINGS, CLEAR, QUICK }

class InkBoard(context: Context, private val preview: Boolean = false, owner: InkBoard? = null,
               noteKey:String = "") : FrameLayout(context) {
    init { require(noteKey.isEmpty() || owner!=null && noteKey.startsWith("note-")) }
    private val previewOwner = owner
    private val store = Store.get(context)
    private val prefs = context.getSharedPreferences("view", Context.MODE_PRIVATE)
    internal val feedback: PenFeedback = owner?.feedback ?: PenFeedback(context,prefs)
    private var history = History<Line>()
    private var nextId = 1L
    private var revision by mutableLongStateOf(0L)
    private var ready = preview
    private var saved = true
    private var page by mutableStateOf(noteKey)
    private val onQuestion get() = page.length == 64
    // A saved problem can reopen with both its solution and follow-ups above
    // the canvas. Pin the paper to that reader just as on the original task.
    private val hasReader get() = onQuestion || page.startsWith("note-")
    private var previousPaper = ""
    internal val notebook get() = store.notebook
    internal val currentNote get() = notebook.items.firstOrNull { it.uid == page }
    internal var source by mutableStateOf<NoteSource?>(null)
        private set
    internal var libraryOpen by mutableStateOf(false)
    internal var draft by mutableStateOf<NoteDraft?>(null)

    internal fun returnToPaper() = switchPage(previousPaper.takeIf { uid ->
        notebook.items.any { it.uid == uid && !it.trash }
    }.orEmpty())

    internal val desk:StudyDesk = owner?.desk ?: StudyDesk(context)
    internal var correction by mutableStateOf<InkBoard?>(null)
    internal fun correct(uid:String) {
        if(!canSubmit() || currentNote!=null || link.checking || link.handIns.waiting)return
        if(notebook.items.none { it.uid==uid && !it.trash })return
        correction=InkBoard(context,owner=this,noteKey=uid)
    }
    // Ordinary "保存本题" notes and correction notebooks have different identities.
    // Reopening a correction must never select the original answer or a normal note.
    internal var previous by mutableStateOf<OriginalPage?>(null)
    internal var preparingCopy by mutableStateOf(false)
        private set
    internal fun rememberCopy(origin:String,uid:String) {
        desk.prefs.edit().putString("correctionCopy.$origin",uid).apply()
    }
    internal fun correctPrevious() {
        val snapshot=previous ?: return
        if(preparingCopy || !canSubmit() || link.checking || link.handIns.waiting)return
        val original=snapshot.draft
        val uid=desk.prefs.getString("correctionCopy."+original.origin,null)
        if(uid!=null && notebook.items.any { it.uid==uid && !it.trash })return correct(uid)
        val turns=desk.prefs.getBoolean("turns",true)
        val copy=original.forCorrection(turns,desk.prefs.getBoolean("discarded",false))
        // Use the editor instead of silently truncating a long conversation.
        if(copy.note.body.length>BODY_LIMIT) { copyPrevious(true);return }
        preparingCopy=true
        notebook.create(copy.note,requireNotNull(copy.source),copy.ink) { ok ->
            preparingCopy=false
            if(!ok) {
                android.widget.Toast.makeText(context,"订正副本未能保存，请重试。原稿已保留",android.widget.Toast.LENGTH_SHORT).show()
                return@create
            }
            val key=copy.note.uid
            copy.camera?.let { rememberView(key,it) }
            if(turns && copy.refs.isNotBlank() && copy.ink.isNotEmpty())
                desk.prefs.edit().putString("refs.$key",copy.refs).apply()
            rememberCopy(original.origin,key)
            if(previous===snapshot && reviewing && isAttachedToWindow)correct(key)
        }
    }
    internal var reviewing=false
        private set
    internal fun showOriginal(on:Boolean) {
        if(reviewing==on)return
        reviewing=on
        if(on)gestures.cancel()
        visibility=if(on) INVISIBLE else VISIBLE
    }
    internal val pageId get()=page
    internal val stamp get()=link.version(revision)
    internal var showRoles by mutableStateOf(false)
        private set
    internal fun flipRoles() { showRoles=!showRoles; dry.invalidate() }
    internal fun locate(x:Float,y:Float) {
        followFigure=false
        updateCamera(camera.copy(dx=width/(2*density)-x*camera.scale,dy=height/(2*density)-y*camera.scale))
    }
    private val tints=java.util.WeakHashMap<Line,Stroke>()
    private fun tint(line:Line) = tints.getOrPut(line) {
        val color=when(line.role) {
            StepRole.FINAL -> 0xff7943ad
            StepRole.DRAFT -> 0xff2057c8
            StepRole.DISCARDED -> 0xffaf412a
        }
        Stroke(line.pen.brush(color.toInt(),line.stroke.brush.size),line.stroke.inputs)
    }
    internal fun frozen(feedback:String=link.feedback.current?.text.orEmpty()):NoteDraft {
        val prompt=link.prompt
        val title=questionTitle(prompt).ifBlank {
            "自由草稿 "+java.text.SimpleDateFormat("MM-dd HH:mm:ss",java.util.Locale.CHINA).format(java.util.Date())
        }
        val note=Note(title=title,project=notebook.projects.resolve(link.project).id)
        return NoteDraft(note,NoteSource(note.uid,prompt,feedback,figure?.id,figure?.bytes),
            history.visible.toMap(),camera,link.answerSummary(),desk.historyText(page),refs=desk.historyPositions(page),origin=if(onQuestion)page else "")
    }
    internal fun copyPaper() {
        if (canSubmit() && capture==null) draft=frozen((link.quotes.snapshot ?: link.feedback.current)?.text.orEmpty())
    }
    internal fun copyPrevious(correctAfter:Boolean=false) {
        previous?.draft?.let { draft=it.copy(note=it.note.copy(uid="note-"+java.util.UUID.randomUUID()),correctAfter=correctAfter).let { copy ->
            copy.copy(source=copy.source?.let { s -> NoteSource(copy.note.uid,s.prompt,s.feedback,s.imageId,s.image) })
        } }
    }
    internal fun retrySave() {
        if (!ready) { loadPage(); return }
        if (saved) { flushPen(); return }
        status="保存中"
        val current=revision
        store.retry(page) { ok -> post { if (current==revision) {
            saved=ok
            status=if(ok) "已存本机" else "保存失败，点此重试"
        } } }
    }
    private var awaitingInk by mutableIntStateOf(0)
    internal val inkPending get() = awaitingInk > 0
    private var drawing by mutableStateOf(false)
    internal val saveLabel get()=when {
        status.contains("失败") -> status
        drawing -> "正在书写"
        awaitingInk>0 -> "正在处理笔迹"
        else -> status
    }
    private fun flushPen() {
        if (active<0 && pending.isNotEmpty() && isAttachedToWindow) {
            runCatching { wet.flush(100,java.util.concurrent.TimeUnit.MILLISECONDS,false) }
            awaitingInk=pending.size
            if (pending.isNotEmpty()) dry.invalidate()
        }
    }
    private val checkPen=Runnable { flushPen() }
    private var origin: Float? = if (!preview && prefs.contains("top")) prefs.getFloat("top",0f) else null
    private var layoutPage: String? = ""
    private var anchor:PaperAnchor?=null
    // WebView finishes measuring after the first sync frame. Fit the new
    // figure only until the student first positions the paper or starts ink.
    private var followFigure=false
    private var orientation=resources.configuration.orientation
    internal fun alignPaper(y: Int) {
        val top = y / density
        val last = origin
        val rotated=orientation!=resources.configuration.orientation
        orientation=resources.configuration.orientation
        if(rotated || active>=0)anchor=null
        if(followFigure) fitFigure(true)
        else if (!rotated && last!=null && layoutPage==page && last!=top && active<0) {
            if(hasReader) {
                if(anchor==null)anchor=PaperAnchor(camera,last)
                applyAnchor(top)
            } else updateCamera(camera.reanchor(last,top))
        }
        origin = top
        layoutPage = page
    }

    private fun applyAnchor(top:Float) {
        val ref=anchor ?: return
        val c=ref.camera
        val first=if(top>ref.top && top-ref.top<140f)
            history.visible.values.asSequence().mapNotNull { it.bounds }
                .filter { it.yMax*c.scale+c.dy>=0f && it.xMax*c.scale+c.dx>=0f &&
                    it.xMin*c.scale+c.dx<=width/density }.minOfOrNull { it.yMin }
            else null
        val next=ref.at(top,first)
        if(next!=camera)updateCamera(next,layout=true)
    }

    internal fun rememberView(uid: String, c: Camera) {
        prefs.edit().putFloat("usb.$uid.s",c.scale).putFloat("usb.$uid.x",c.dx).putFloat("usb.$uid.y",c.dy).apply()
    }
    internal fun readCoursePaper(key:String,prompt:String,answer:String,feedback:String,root:String,done:(OriginalPage?)->Unit) {
        if(!Regex("[0-9a-f]{64}").matches(key)){done(null);return}
        val note=Note(title=questionTitle(prompt).ifBlank { "课程回看" },project=notebook.projects.resolve(root).id)
        val src=NoteSource(note.uid,prompt,feedback,null,null)
        val saved=Camera(prefs.getFloat("usb.$key.s",1f),prefs.getFloat("usb.$key.x",0f),prefs.getFloat("usb.$key.y",0f))
        store.readExisting(key) { lines->
            desk.readHistory(key) { turns,refs->
                done(lines?.let {
                    val draft=NoteDraft(note,src,it,saved,answer,turns,refs=refs,origin=key)
                    OriginalPage(draft,null,paper,PaperQuestion.read(prompt,emptyList()))
                })
            }
        }
    }
    internal var figure by mutableStateOf<QuestionFigure?>(null)
        private set
    private val viewKey get() = if (page.isEmpty()) "" else "usb.$page."
    internal val link by lazy { PadLink(this) }
    var status by mutableStateOf("正在恢复")
    var count by mutableIntStateOf(0)
    var writingRole by mutableStateOf(StepRole.DRAFT)
        private set
    var roles by mutableStateOf(RoleCounts())
        private set
    var canUndo by mutableStateOf(false)
    var canRedo by mutableStateOf(false)
    val pens = PenCase(prefs)
    var sample: Favorite? = null
    var panel by mutableStateOf<Panel?>(null)
    var options by mutableStateOf(if (preview) Options() else Options.read(prefs))
        private set
    val selection = Selection()
    internal var capture by mutableStateOf<RegionCapture?>(null)
        private set
    var paper by mutableStateOf(if (preview) Paper.PLAIN else Paper.valueOf(prefs.getString("paper", "PLAIN")!!))
        private set
    var camera by mutableStateOf(if (preview) Camera() else Camera(prefs.getFloat(viewKey+"s", 1f),
        prefs.getFloat(viewKey+"x", 0f), prefs.getFloat(viewKey+"y", 0f)))
        private set
    var stats by mutableStateOf("请用手写笔在纸上写一笔")
    var showStats by mutableStateOf(false)
    private val density = resources.displayMetrics.density
    private val screen = Matrix()
    private val inverse = Matrix()
    private val pane = Matrix()
    private var inputCamera = Camera()
    private var special = false
    private var inLens = false
    private val corrections = mutableMapOf<InProgressStrokeId, Fit>()
    private val renderer = CanvasStrokeRenderer.create()
    private val grid = Paint().apply { color = 0xffdee4ee.toInt(); strokeWidth = 1.5f }
    private val cursor = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xff3768ad.toInt()
        style = Paint.Style.STROKE
        strokeWidth = density
    }
    private var erasing: Erasure? = null
    private val gestures = Gestures(this)
    internal var gesturesLocked by mutableStateOf(prefs.getBoolean("gesturesLocked",false))
        private set
    internal fun toggleGestureLock() {
        gestures.cancel()
        gesturesLocked = !gesturesLocked
        prefs.edit().putBoolean("gesturesLocked",gesturesLocked).apply()
    }
    // Cache only the unchanged prefix as hardware drawing commands, never a scaled bitmap.
    private val settled = android.graphics.RenderNode("Pad ink").apply { setClipToBounds(false) }
    private var through=0L
    private var cachedCount=0
    private fun resetDrawingCache(){
        if(cachedCount!=0) settled.discardDisplayList()
        cachedCount=0
        through=0
    }
    private val dry = object : View(context) {
        override fun onSizeChanged(w:Int,h:Int,oldw:Int,oldh:Int) {
            resetDrawingCache()
            settled.setPosition(0,0,w,h)
        }
        override fun onDraw(canvas: Canvas) {
            val lens = if (preview || capture != null) null else math.lens()
            renderPaper(canvas,camera,screen,true)
            if (lens != null) {
                pane.setScale(lens.scale*density,lens.scale*density)
                pane.postTranslate(lens.magnified.dx*density,lens.magnified.dy*density)
                canvas.save()
                canvas.clipRect(0f,lens.divider*density,width.toFloat(),height.toFloat())
                renderPaper(canvas,lens.magnified,pane,false)
                canvas.restore()
                math.frame(canvas,lens)
            }
        }

        private fun renderPaper(canvas: Canvas, c: Camera, transform: Matrix, main: Boolean) {
            drawBackground(canvas,c,paper,grid,density,width,height)
            canvas.save()
            canvas.concat(transform)
            figure?.draw(canvas)
            val left = -c.dx / c.scale
            val top = -c.dy / c.scale
            val right = left + width / density / c.scale
            val bottom = top + height / density / c.scale
            val reuse=main && canvas.isHardwareAccelerated && !preview && !showRoles &&
                !selection.moving && erasing==null && history.visible.size>=96
            if(reuse && (!settled.hasDisplayList() || history.visible.size-cachedCount>=96)){
                val recording=settled.beginRecording()
                try {
                    for((id,line) in history.visible) {
                        through=id
                        val b=line.bounds
                        if(b!=null && (b.xMax<left || b.yMax<top || b.xMin>right || b.yMin>bottom)) continue
                        renderer.draw(recording,line.displayStroke,transform)
                    }
                    cachedCount=history.visible.size
                } finally { settled.endRecording() }
            }
            if(reuse)canvas.drawRenderNode(settled)
            val lines=if(reuse) history.after(through) else history.visible
            for ((id, line) in lines) {
                val drag = selection.moving && id in selection.items
                val b = line.bounds
                if (!drag && b != null && (b.xMax < left || b.yMax < top || b.xMin > right || b.yMin > bottom)) continue
                if (drag) { canvas.save(); canvas.translate(selection.x, selection.y) }
                val parts = erasing?.fragments?.get(id)
                if (parts == null) renderer.draw(canvas, if(showRoles) tint(line) else line.displayStroke, transform)
                else parts.forEach { renderer.draw(canvas, it.displayStroke, transform) }
                if (drag) canvas.restore()
            }
            if (main && !preview && capture == null) math.overlay(canvas,c.scale)
            capture?.draw(canvas,c.scale)
            selection.draw(canvas, c.scale)
            erasing?.let { eraser ->
                cursor.strokeWidth = 1f/c.scale
                eraser.tip?.let { canvas.drawCircle(it.x,it.y,eraser.radius,cursor) }
            }
            canvas.restore()
        }
    }
    val math: Drafting = Drafting(this,prefs,dry)
    private val wet = InProgressStrokesView(context)
    private val pending = mutableMapOf<InProgressStrokeId, Pair<Favorite,StepRole>>()
    private var predictor: MotionEventPredictor? = null
    private var lastTipX = 0f
    private var lastTipY = 0f
    private var input: InputFilter? = null
    private var active = -1
    private var mode = Mode.WRITE
    private var activeStroke: InProgressStrokeId? = null
    private var pressureMax = 0f
    private var buttons = 0
    private var tiltMax = 0
    private var lastStats = 0L
    private var keyHeld = false
    private var lastKey = -1000L

    init {
        addView(dry, LayoutParams(-1, -1))
        addView(wet, LayoutParams(-1, -1))
        updateCamera(camera)
        wet.addFinishedStrokesListener(object : InProgressStrokesFinishedListener {
            override fun onStrokesFinished(strokes: Map<InProgressStrokeId, Stroke>) {
                for ((id, stroke) in strokes) {
                    val (favorite, role) = pending.remove(id) ?: continue
                    awaitingInk=pending.size
                    val line = Line(favorite.type, stroke,role)
                    val fitted = corrections.remove(id)
                    val removal = if (!preview && fitted == null && options.scribble &&
                        favorite.type != Pen.MARK) scribble(line) else null
                    if (removal != null) commit(removal,id)
                    else {
                        val key = nextId++
                        val raw = mapOf(key to line)
                        commit(Edit(added = raw),id)
                        // Undo shape recognition separately from the original handwriting.
                        if (fitted != null) commit(Edit(mapOf(key to geometryLine(fitted.trace,favorite).copy(role=role)),raw))
                    }
                }
                wet.removeFinishedStrokes(strokes.keys)
            }
        })
        if (!preview) loadPage()
    }

    private fun loadPage() {
        ready = false
        status = "正在恢复"
        store.load(page) { result ->
            post {
                result.onSuccess { sheet ->
                    val lines = sheet.lines
                    if (page.startsWith("note-")) {
                        source = sheet.source
                        figure = sheet.figure
                    }
                    history = History(lines)
                    origin?.let { applyAnchor(it) }
                    nextId = (lines.keys.maxOrNull() ?: 0L) + 1
                    count = lines.size
                    roles = RoleCounts().change(Edit(added=lines),Line::role)
                    ready = true
                    status = "已存本机"
                    dry.invalidate()
                }.onFailure { status = "读取失败，已保护原稿" }
            }
        }
    }

    internal fun switchPage(next: String): Boolean {
        if (next == page) return true
        if (draft!=null || (!idle() && status != "读取失败，已保护原稿") || panel != null || !saved) return false
        if (onQuestion && next.length==64) previous=OriginalPage(frozen(),figure,paper,link.printed)
        saveCamera()
        capture = null
        math.select(Figure.FREE)
        deselect()
        gestures.cancel()
        if (next.length == 64 && !onQuestion) previousPaper = page
        source = null
        resetDrawingCache()
        page = next
        followFigure=false
        showRoles=false
        writingRole = StepRole.DRAFT
        roles = RoleCounts()
        figure = null
        revision++
        history = History()
        canUndo = false
        canRedo = false
        count = 0
        val restored = Camera(prefs.getFloat(viewKey+"s",1f),prefs.getFloat(viewKey+"x",0f),prefs.getFloat(viewKey+"y",0f))
        // A switch can reuse the previous layout without another placement callback.
        val top = origin
        anchor=null
        if (top != null && prefs.contains(viewKey+"top")) {
            layoutPage = page
            val savedTop=prefs.getFloat(viewKey+"top",top)
            if(hasReader) {
                anchor=PaperAnchor(restored,savedTop)
                applyAnchor(top)
            } else updateCamera(restored.reanchor(savedTop,top))
        } else {
            layoutPage = null
            updateCamera(restored)
        }
        loadPage()
        return true
    }

    internal fun setFigure(next: QuestionFigure?): Boolean {
        if (figure?.id == next?.id) return true
        if (!saved || active >= 0 || pending.isNotEmpty()) return false
        if (capture!=null) endCapture()
        figure = next
        revision++
        dry.invalidate()
        followFigure=next!=null && !prefs.contains(viewKey+"s") && count==0
        if(followFigure)post { if(figure===next && followFigure) fitFigure(true) }
        return true
    }

    internal fun locateFigure() {
        followFigure=false
        fitFigure(false)
        saveCamera()
    }

    private fun fitFigure(leaveRoom:Boolean) {
        val box=figure?.rect ?: return
        if(active>=0 || width==0 || height==0)return
        val fitted=figureCamera(width/density,height/density,box.left,box.top,box.width(),box.height(),leaveRoom)
        if(camera!=fitted)updateCamera(fitted)
    }

    internal fun canSubmit() = saved && idle() && panel == null
    // A tap just after ACTION_UP may precede Ink's finished-stroke callback.
    // The command can wait in memory for this local save, never for a reconnect.
    internal val canRequestSubmit get()=!status.contains("失败") && ready && !drawing && panel==null && capture==null

    internal fun snapshot(key: String, known: String, streaming: Boolean = false): PageSnapshot {
        check(onQuestion && key == page) { "题目已切换，请检查平板" }
        check(ready && (streaming || (saved && idle()))) { if (!ready || !saved) status else "等待抬笔" }
        val version = link.version(revision)
        return PageSnapshot(page,version,count,if (known == version) null else history.visible.toMap(),figure,roles)
    }

    private fun scribble(line: Line): Edit<Line>? {
        val path = line.dots()
        if (!isScribble(path, 16f/camera.scale)) return null
        val eraser = Erasure(history.visible, options.copy(partial = false, filter = Filter.WRITING), 2f/camera.scale)
        path.forEach(eraser::append)
        return eraser.edit { nextId++ }
    }
    private fun commit(edit: Edit<Line>?, id: InProgressStrokeId? = null) {
        if (edit != null) change(history.edit(edit),id) else dry.invalidate()
    }
    private fun change(edit: Edit<Line>?, id: InProgressStrokeId? = null) {
        if (edit == null) return
        if(onQuestion && id==null)link.cancelQueuedSubmission()
        if(cachedCount>0 && (edit.removed.keys.any{it<=through} || edit.added.keys.any{it<=through})) resetDrawingCache()
        count = history.visible.size
        roles = roles.change(edit,Line::role)
        canUndo = history.canUndo
        canRedo = history.canRedo
        dry.invalidate()
        if (preview) return
        val current = ++revision
        if (onQuestion) link.wireless.live.changed(id,edit,count,link.version(current-1),link.version(current),roles)
        status = "保存中"
        saved = false
        store.save(page,edit) { ok ->
            post { if (current == revision) {
                saved = ok
                if(!ok && onQuestion)link.cancelQueuedSubmission()
                status = if (ok) "已存本机" else "保存失败，点此重试"
            } }
        }
    }

    fun configure(next: Options) { options = next; next.save(prefs) }
    fun deselect() { selection.clear(); dry.invalidate() }
    internal fun beginCapture() {
        if (!idle() || preview || capture != null) return
        gestures.cancel()
        deselect()
        capture = RegionCapture(figure,history.visible.values,link.quotes) { dry.invalidate() }
    }
    internal fun endCapture() {
        link.quotes.clear()
        gestures.cancel()
        capture = null
        dry.invalidate()
    }
    fun selectPen(at: Int) { deselect(); pens.select(at) }
    fun tool(next: Mode) {
        if (next != Mode.WRITE && math.figure != Figure.FREE && math.figure != Figure.LENS)
            math.select(Figure.FREE)
        deselect()
        pens.mode = next
    }
    fun mathTool(next: Figure) { if (idle()) math.select(next) }
    fun toggleMath() { if (idle()) math.toggle() }
    fun undo() { if (idle()) { deselect(); change(history.undo()) } }
    fun redo() { if (idle()) { deselect(); change(history.redo()) } }
    fun clear() {
        if (saved && idle() && count > 0) { deselect(); commit(Edit(removed = history.visible.toMap())) }
    }
    fun paste() {
        if (!idle()) return
        pens.mode = Mode.LASSO
        commit(selection.paste(world(width/2f,height/2f)) { nextId++ })
    }
    fun applySelection(action: Selection.() -> Edit<Line>?) {
        if (idle()) commit(selection.action())
    }
    fun writeAs(role: StepRole) {
        if (!onQuestion || role == StepRole.DISCARDED || !idle()) return
        writingRole = role
        tool(Mode.WRITE)
    }
    fun setPage(value: Paper) {
        paper = value
        prefs.edit().putString("paper", value.name).apply()
        dry.invalidate()
    }
    fun zoomBy(factor:Float) {
        if (!idle() || reviewing) return
        followFigure=false
        val x=width/(2*density)
        val y=height/(2*density)
        updateCamera(camera.gesture(x,y,x,y,factor))
        saveCamera()
    }
    fun resetCamera() {
        if (idle()) { followFigure=false; updateCamera(Camera()); math.recenter(); saveCamera() }
    }
    private fun idle() = ready && active < 0 && pending.isEmpty()
    private fun updateCamera(next: Camera,layout:Boolean=false) {
        if(!layout)anchor=null
        resetDrawingCache()
        camera = next
        screen.setScale(density * next.scale, density * next.scale)
        screen.postTranslate(density * next.dx, density * next.dy)
        dry.invalidate()
    }
    fun saveCamera() {
        if (preview) return
        val c=anchor?.camera ?: camera
        val edit = prefs.edit().putFloat(viewKey+"s",c.scale).putFloat(viewKey+"x",c.dx)
            .putFloat(viewKey+"y",c.dy)
        (anchor?.top ?: origin)?.let { edit.putFloat(viewKey+"top",it) }
        edit.apply()
    }
    fun pan(a: Dot, b: Dot, c: Dot, d: Dot) {
        followFigure=false
        updateCamera(camera.gesture((a.x+b.x)/(2*density), (a.y+b.y)/(2*density),
            (c.x+d.x)/(2*density), (c.y+d.y)/(2*density), c.distance(d)/a.distance(b).coerceAtLeast(1f)))
    }
    private fun world(x: Float, y: Float) = Dot((x/density-camera.dx)/camera.scale,(y/density-camera.dy)/camera.scale)

    private fun cancelInput() {
        capture?.cancel()
        feedback.end()
        math.cancel()
        special = false
        inLens = false
        activeStroke?.let {
            if (onQuestion) link.wireless.live.cancel(it)
            wet.cancelStroke(it); pending.remove(it); corrections.remove(it)
            awaitingInk=pending.size
        }
        erasing = null
        gestures.cancel()
        selection.cancel()
        dry.invalidate()
        activeStroke = null
        drawing=false
        active = -1
        predictor = null
        input = null
    }
    fun pause() {
        correction?.pause()
        if(previewOwner==null)feedback.pause()
        flushPen()
        desk.flushEditor()
        saveCamera()
        cancelInput()
        keyHeld = false
    }

    override fun onDetachedFromWindow() {
        if (active >= 0) cancelInput()
        super.onDetachedFromWindow()
    }

    private fun keyEvent(e: MotionEvent) {
        val held = e.isButtonPressed(MotionEvent.BUTTON_STYLUS_PRIMARY)
        if (held && !keyHeld && options.doubleKey && active < 0 && !preview && capture == null) {
            if (e.eventTime-lastKey in 40..380 && pens.pens.size > 1) {
                selectPen(pens.previous.coerceIn(pens.pens.indices))
                lastKey = -1000L
            } else lastKey = e.eventTime
        }
        keyHeld = held
    }
    override fun onGenericMotionEvent(event: MotionEvent): Boolean {
        if (event.actionMasked == MotionEvent.ACTION_BUTTON_PRESS || event.actionMasked == MotionEvent.ACTION_BUTTON_RELEASE) {
            guardPalm(event.eventTime)
            keyEvent(event)
            return true
        }
        return super.onGenericMotionEvent(event)
    }
    override fun onResolvePointerIcon(event: MotionEvent, pointerIndex: Int): PointerIcon? =
        when (event.getToolType(pointerIndex)) {
            MotionEvent.TOOL_TYPE_STYLUS, MotionEvent.TOOL_TYPE_ERASER -> PointerIcon.getSystemIcon(context,PointerIcon.TYPE_NULL)
            else -> super.onResolvePointerIcon(event,pointerIndex)
        }

    private var guardUntil=0L
    private fun guardPalm(time:Long) {
        if(time>=guardUntil) gestures.cancel()
        guardUntil=time+420L
    }
    override fun onHoverEvent(event: MotionEvent): Boolean {
        if (event.getToolType(0) == MotionEvent.TOOL_TYPE_STYLUS || event.getToolType(0) == MotionEvent.TOOL_TYPE_ERASER) {
            guardPalm(event.eventTime)
            keyEvent(event)
            return true
        }
        return super.onHoverEvent(event)
    }

    private fun begin(e: MotionEvent, i: Int) {
        if (preview) parent?.requestDisallowInterceptTouchEvent(true)
        anchor=null
        followFigure=false
        if(onQuestion)link.cancelQueuedSubmission()
        gestures.cancel()
        pressureMax = 0f
        buttons = 0
        tiltMax = 0
        keyEvent(e)
        active = e.getPointerId(i)
        drawing=true
        mode = when {
            preview -> Mode.WRITE
            e.getToolType(i) == MotionEvent.TOOL_TYPE_ERASER || (keyHeld && options.key == PenButton.ERASE) -> Mode.ERASE
            keyHeld && options.key == PenButton.SELECT -> Mode.LASSO
            selection.items.isNotEmpty() -> Mode.LASSO
            else -> pens.mode
        }
        val lens = math.lens()
        inLens = lens != null && e.getY(i) >= lens.divider*density
        inputCamera = if (inLens && lens != null) lens.magnified else camera
        val p = inputCamera.toPaper(e.getX(i)/density,e.getY(i)/density)
        special = !preview && math.begin(p,mode == Mode.WRITE,lens != null && !inLens)
        if (mode == Mode.WRITE && (!special || math.drawingInk))
            feedback.begin(e.getX(i)/density,e.getY(i)/density,e.eventTime)
        if (special) return
        when (mode) {
            Mode.ERASE -> {
                feedback.erase()
                deselect()
                erasing = Erasure(history.visible, options, options.diameter/(2*inputCamera.scale)).also { it.append(p) }
            }
            Mode.LASSO -> selection.start(p, options.rectangle, 8f/inputCamera.scale)
            Mode.WRITE -> {
                if (!preview) math.track(p)
                val pen = sample ?: pens.current
                inverse.setTranslate(-inputCamera.dx*density,-inputCamera.dy*density)
                val scale = 1f/(inputCamera.scale*density)
                inverse.postScale(scale,scale)
                val tuning = previewOwner?.options ?: options
                val steady = tuning.steady && pen.type == Pen.MONO && pen.smooth == 0f
                input = if (steady || pen.smooth > 0 || pen.type == Pen.INK) InputFilter(pen,density,steady) else null
                val adjusted = input?.map(e,i)
                val id = wet.startStroke(adjusted ?: e, active, pen.inkBrush, inverse)
                adjusted?.recycle()
                pending[id] = pen to writingRole
                awaitingInk=pending.size
                activeStroke = id
                if (onQuestion) link.wireless.live.begin(id,pen,p,e.eventTime)
                lastTipX = e.getX(i)
                lastTipY = e.getY(i)
                predictor = if (tuning.predict && e.pointerCount == 1) MotionEventPredictor.newInstance(this) else null
            }
        }
        // Wake the Ink surface even when the rest of the window is idle.
        // The settled layer is unchanged until the finished-stroke callback.
        if (mode == Mode.WRITE) wet.invalidate() else dry.invalidate()
    }

    private fun diagnostics(e: MotionEvent, i: Int) {
        pressureMax = max(pressureMax, e.getPressure(i))
        for (sample in 0 until e.historySize) pressureMax = max(pressureMax, e.getHistoricalPressure(i,sample))
        buttons = buttons or e.buttonState
        tiltMax = max(tiltMax, Math.toDegrees(e.getAxisValue(MotionEvent.AXIS_TILT, i).toDouble()).roundToInt())
        if (e.actionMasked != MotionEvent.ACTION_MOVE || e.eventTime-lastStats > 60) {
            lastStats = e.eventTime
            stats = String.format(java.util.Locale.ROOT, "%s    压力 %.3f    峰值 %.3f    最大倾角 %d°    按键 0x%X",
                when(mode) { Mode.LASSO -> "套索"; Mode.ERASE -> "擦除"; else -> "手写笔" },
                e.getPressure(i), pressureMax, tiltMax, buttons)
        }
    }

    private fun appendInk(e: MotionEvent, i: Int) {
        val adjusted = input?.map(e,i)
        val predicted = predictor?.predict()
        val pi = predicted?.findPointerIndex(active) ?: -1
        // Unbuffered input often has no historical samples, so retain the previous real tip.
        val n = e.historySize-1
        val x = e.getX(i)
        val y = e.getY(i)
        val dx = x - if (n >= 0) e.getHistoricalX(i,n) else lastTipX
        val dy = y - if (n >= 0) e.getHistoricalY(i,n) else lastTipY
        lastTipX = x
        lastTipY = y
        val preview = predicted?.takeIf { pi >= 0 && it.eventTime > e.eventTime &&
            usePrediction(dx,dy,it.getX(pi)-x,it.getY(pi)-y,density) }
        val future = preview?.let { input?.map(it,pi,true) }
        wet.addToStroke(adjusted ?: e, active, future ?: preview)
        if (onQuestion) link.wireless.live.samples(adjusted ?: e,if (adjusted == null) i else 0,inputCamera,density,false)
        future?.recycle()
        predicted?.recycle()
        adjusted?.recycle()
    }

    private fun circle(e: MotionEvent, session: RegionCapture) {
        val action = e.actionMasked
        if (action == MotionEvent.ACTION_CANCEL) {
            session.cancel()
            gestures.cancel()
            return
        }
        if (session.pointer < 0) {
            val i = e.actionIndex
            if ((action == MotionEvent.ACTION_DOWN || action == MotionEvent.ACTION_POINTER_DOWN) &&
                e.getToolType(i) == MotionEvent.TOOL_TYPE_STYLUS) {
                gestures.cancel()
                session.start(e.getPointerId(i),world(e.getX(i),e.getY(i)))
            } else gestures.onEvent(e)
            return
        }
        val i = e.findPointerIndex(session.pointer)
        if (i < 0) return session.cancel()
        val ending = (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_POINTER_UP) && e.actionIndex == i
        if (ending && Build.VERSION.SDK_INT >= 33 && e.flags and MotionEvent.FLAG_CANCELED != 0) return session.cancel()
        if (action == MotionEvent.ACTION_MOVE || ending) {
            for (n in 0 until e.historySize)
                session.move(world(e.getHistoricalX(i,n),e.getHistoricalY(i,n)),camera.scale)
            session.move(world(e.getX(i),e.getY(i)),camera.scale)
            if (ending) session.finish(camera.scale)
        }
    }

    override fun onTouchEvent(e: MotionEvent): Boolean {
        if(reviewing)return true
        if (!ready) return true
        val tool=e.getToolType(e.actionIndex)
        if(tool==MotionEvent.TOOL_TYPE_STYLUS || tool==MotionEvent.TOOL_TYPE_ERASER) {
            if(e.actionMasked==MotionEvent.ACTION_DOWN || e.actionMasked==MotionEvent.ACTION_POINTER_DOWN) {
                guardPalm(e.eventTime)
                requestUnbufferedDispatch(e)
            }
            if(e.actionMasked==MotionEvent.ACTION_UP || e.actionMasked==MotionEvent.ACTION_POINTER_UP ||
                e.actionMasked==MotionEvent.ACTION_CANCEL) guardPalm(e.eventTime)
        } else if(active<0 && (capture?.pointer ?: -1)<0 && e.eventTime<guardUntil &&
            e.actionMasked!=MotionEvent.ACTION_CANCEL) return true
        capture?.let { circle(e,it); return true }
        val action = e.actionMasked
        if (action == MotionEvent.ACTION_CANCEL) { cancelInput(); return true }
        if (Build.VERSION.SDK_INT >= 33 && upCanceled(e) && active < 0) {
            gestures.cancel()
            return true
        }
        val idx = e.actionIndex
        val down = action == MotionEvent.ACTION_DOWN || action == MotionEvent.ACTION_POINTER_DOWN
        val up = action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_POINTER_UP
        val type = e.getToolType(idx)
        if (active < 0 && down && (type == MotionEvent.TOOL_TYPE_STYLUS || type == MotionEvent.TOOL_TYPE_ERASER)) {
            begin(e,idx)
        } else if (active < 0) {
            if (!preview && idle()) gestures.onEvent(e)
            return true
        }
        val i = e.findPointerIndex(active)
        if (i < 0) { cancelInput(); return true }
        if (e.pointerCount > 1) predictor = null
        predictor?.record(e)
        if (showStats) diagnostics(e,i)
        val ending = up && e.getPointerId(idx) == active
        if (ending && Build.VERSION.SDK_INT >= 33 && e.flags and MotionEvent.FLAG_CANCELED != 0) {
            cancelInput()
            return true
        }
        if (action == MotionEvent.ACTION_MOVE || ending) {
            val dpY = e.getY(i)/density
            val lens = math.lens()
            if (inLens && lens != null && dpY < lens.divider) {
                // Never write into the overview when a stroke crosses the divider.
                if (action == MotionEvent.ACTION_MOVE) return true
                e.offsetLocation(0f,lens.divider*density-e.getY(i))
            }
            val tip = inputCamera.toPaper(e.getX(i)/density,e.getY(i)/density)
            if (!ending) feedback.move(e.getX(i)/density,dpY,e.eventTime,e.getPressure(i))
            if (special) {
                math.move(tip)
                if (ending) {
                    val parts = math.finish()
                    if (parts.isNotEmpty()) commit(Edit(added = parts.associate { nextId++ to it.copy(role=writingRole) }))
                    special = false
                }
            } else if (mode == Mode.WRITE) {
                if (!preview) math.track(tip)
                if (!ending) appendInk(e,i)
                else {
                    math.release()?.let { corrections[checkNotNull(activeStroke)] = it }
                    val adjusted = input?.map(e,i)
                    if (onQuestion) link.wireless.live.samples(adjusted ?: e,if (adjusted == null) i else 0,inputCamera,density,true)
                    wet.finishStroke(adjusted ?: e, active)
                    wet.postInvalidateOnAnimation()
                    removeCallbacks(checkPen)
                    postDelayed(checkPen,600)
                    adjusted?.recycle()
                }
            } else {
                for (n in 0..e.historySize) {
                    val p = if (n < e.historySize) inputCamera.toPaper(e.getHistoricalX(i,n)/density,e.getHistoricalY(i,n)/density)
                            else tip
                    if (mode == Mode.LASSO) selection.append(p) else erasing?.append(p)
                }
                dry.invalidate()
            }
        }
        if (ending) {
            feedback.end()
            val focusOnly = math.figure == Figure.LENS && !inLens
            if (!focusOnly && mode == Mode.ERASE) {
                commit(erasing?.edit { nextId++ })
                erasing = null
                if (options.once && pens.mode == Mode.ERASE) pens.mode = Mode.WRITE
            } else if (!focusOnly && mode == Mode.LASSO) commit(selection.finish(history.visible,options.fit))
            inLens = false
            activeStroke = null
            drawing=false
            active = -1
            predictor = null
            input = null
        }
        return true
    }

    private fun upCanceled(event: MotionEvent) =
        event.actionMasked == MotionEvent.ACTION_POINTER_UP &&
            Build.VERSION.SDK_INT >= 33 && event.flags and MotionEvent.FLAG_CANCELED != 0
}
