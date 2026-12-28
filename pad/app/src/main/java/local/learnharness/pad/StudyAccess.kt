package local.learnharness.pad

import android.content.SharedPreferences
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.unit.dp
import java.util.UUID

internal fun initialNoteAccess(permission:String?)=permission?.startsWith("existing-")==true

// The permission belongs to the locally saved pairing, never to a value in a QR code.
// USB debugging does not authenticate a PC at application level, so its grant is session-only.
internal class StudyAccess(private val prefs:SharedPreferences) {
    var permission by mutableStateOf<String?>(null)
        private set
    var shared by mutableStateOf(false)
        private set
    var label by mutableStateOf("")
        private set
    @Volatile var generation=0
        private set
    fun allowed(epoch:Int)=generation==epoch && shared
    fun newPair(share:Boolean):String {
        val id=UUID.randomUUID().toString()
        if(share)prefs.edit().putBoolean(id,true).apply()
        return id
    }
    fun select(id:String?,station:String,via:String):Boolean {
        if(permission!=id) {
            permission=id
            generation++
            shared=id!=null && prefs.getBoolean(id,initialNoteAccess(id))
        }
        val short=station.takeIf { it.matches(Regex("[0-9a-f-]{36}")) }?.take(6)?.uppercase()
        label=if(short==null) "$via · 旧版电脑" else "$via · 电脑 $short"
        return shared
    }
    fun change(on:Boolean) {
        val id=permission ?: return
        if(!id.startsWith("usb-"))prefs.edit().putBoolean(id,on).apply()
        shared=on
        generation++
    }
    fun clear() {
        permission=null
        label=""
        shared=false
        generation++
    }
}

@Composable
internal fun AccessDialog(title:String,enabled:Boolean,close:()->Unit,save:(Boolean)->Unit) {
    var share by remember { mutableStateOf(enabled) }
    AlertDialog(onDismissRequest=close,title={Text(title)},text={
        Column(verticalArrangement=Arrangement.spacedBy(10.dp)) {
            Text(if(share)"做题和项目笔记" else "仅联动做题",style=MaterialTheme.typography.titleMedium)
            Text("做题会传送本题作答、草稿和主动发送的追问。借用电脑时建议只做题。")
            Row(verticalAlignment=Alignment.CenterVertically) {
                Checkbox(checked=share,onCheckedChange={share=it})
                Text("双向同步全部项目笔记")
            }
            Text("包含题干、正文、讲解、手写图片和回收站。关闭后不会删除已同步到对方的副本。",style=MaterialTheme.typography.bodySmall)
        }
    },dismissButton={TextButton(onClick=close){Text("取消")}},
      confirmButton={Button(onClick={save(share)}){Text(if(share)"允许笔记同步" else "仅做题")}})
}

@Composable
internal fun StudyAccessRow(access:StudyAccess) {
    val key=access.permission ?: return
    var open by remember(key) { mutableStateOf(false) }
    TextButton(onClick={open=true}) {
        Text(access.label+" · "+when {
            !access.shared -> "仅做题"
            key.startsWith("usb-") -> "本次允许同步笔记"
            else -> "允许同步笔记"
        }+"  ›")
    }
    if(open)AccessDialog(access.label,access.shared,{open=false}) {
        if(access.permission==key)access.change(it)
        open=false
    }
}
