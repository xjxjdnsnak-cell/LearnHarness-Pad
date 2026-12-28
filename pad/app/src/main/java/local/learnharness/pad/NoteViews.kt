package local.learnharness.pad

import android.graphics.Bitmap
import android.util.LruCache
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.text.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.*

@Composable internal fun Highlight(text:String,query:String,lines:Int) {
    Text(buildAnnotatedString {
        append(text)
        for(term in query.trim().split(' ').filter(String::isNotBlank)) {
            val i=text.indexOf(term,ignoreCase=true)
            if(i>=0) addStyle(SpanStyle(background=Color(0xffffe696)),i,i+term.length)
        }
    },maxLines=lines,overflow=TextOverflow.Ellipsis,fontSize=14.sp)
}
@Composable internal fun NoteTitle(n:Note,query:String) {
    val label=remember(n.title) { noteLabel(n.title) }
    if(query.isBlank()) Text(label,fontWeight=FontWeight.Bold,maxLines=2,overflow=TextOverflow.Ellipsis)
    else Highlight(label,query,2)
}

private val thumbnails=LruCache<String,Bitmap>(48)
@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
private val renderWorker=Dispatchers.IO.limitedParallelism(1)
@Composable internal fun NoteImage(book:Notebook,n:Note,small:Boolean) {
    val picture by produceState<Bitmap?>(null,n.version,small) {
        value=if(small) thumbnails.get(n.version) else null
        if(value==null) value=withContext(renderWorker) {
            runCatching {
                val ink=book.lines(n.uid)
                val frame=PageSnapshot(n.uid,n.version,n.count,ink,book.source(n.uid).figure(),RoleCounts())
                val pic=decodePicture(frame.encode(false,true).getString("png")).bitmap
                if(small) {
                    val ratio=256f/maxOf(pic.width,pic.height)
                    Bitmap.createScaledBitmap(pic,maxOf(1,(pic.width*ratio).toInt()),maxOf(1,(pic.height*ratio).toInt()),true)
                        .also { thumbnails.put(n.version,it); if(pic!==it) pic.recycle() }
                } else pic
            }.getOrNull()
        }
    }
    picture?.let {
        if(small) Image(it.asImageBitmap(),"笔记缩略图",Modifier.fillMaxSize())
        else ZoomPicture(RegionImage(it,0),0)
    } ?: if(small && n.count==0) { Text(remember(n.body){noteLabel(n.body.take(160)).take(48)},Modifier.padding(8.dp),fontSize=12.sp) } else Unit
}

@Composable internal fun ConflictDialog(book:Notebook,uid:String,close:()->Unit) {
    val pair=remember(uid) {
        val copy=book.items.first { it.uid==uid }
        val original=book.items.first { it.uid==book.meta[uid]?.parent }
        original to copy
    }
    val (a,b)=pair
    val secondary=b.copy(title=b.title.removePrefix("冲突副本 · "))
    var merged by remember { mutableStateOf(a) }
    var saving by remember { mutableStateOf(false) }
    fun finish(value:Note?) {
        saving=true
        book.resolve(a,b,value) { saving=false; if(it) close() }
    }
    AlertDialog(onDismissRequest={if(!saving) close()},title={Text("对比修改 · 选择后可继续编辑")},text={
        Column(Modifier.verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(8.dp)) {
            @Composable fun version(name:String,n:Note) {
                Text(name+" · "+java.text.SimpleDateFormat("MM-dd HH:mm",java.util.Locale.CHINA).format(java.util.Date(n.modified))+
                    if(n.trash) " · 回收站" else "",fontWeight=FontWeight.Bold)
                Text(n.title+"  /  "+book.projects.resolve(n.project).name+"  "+n.tags)
                Text(n.body.ifBlank { "无正文" })
                Row {
                    TextButton(onClick={merged=merged.copy(title=n.title,project=n.project,tags=n.tags,favorite=n.favorite,trash=false)}){Text("采用标题与分类")}
                    TextButton(onClick={merged=merged.copy(body=n.body,trash=false)}){Text("采用正文")}
                }
            }
            version("平板原稿",a)
            HorizontalDivider()
            version("另一份修改",secondary)
            OutlinedTextField(merged.title,{merged=merged.copy(title=it.take(100))},label={Text("合并标题")})
            OutlinedTextField(merged.body,{merged=merged.copy(body=it)},label={Text("合并正文")},maxLines=8)
            OutlinedTextField(merged.tags,{merged=merged.copy(tags=it.take(180))},label={Text("合并标签")})
            Text("合并保留原稿笔迹。被修改的原稿和另一份可从回收站恢复。",fontSize=13.sp)
            if(book.error.isNotBlank()) Text(book.error,color=Color.Red)
        }
    },dismissButton={TextButton(enabled=!saving,onClick={finish(null)}) {Text("保留两份")}},
        confirmButton={Button(enabled=!saving && merged.title.isNotBlank() && merged.body.length<=BODY_LIMIT,
            onClick={finish(merged.copy(trash=false))}) {Text("确认合并")}})
}
