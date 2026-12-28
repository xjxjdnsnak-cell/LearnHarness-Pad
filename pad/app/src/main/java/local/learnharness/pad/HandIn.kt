package local.learnharness.pad

import android.content.SharedPreferences
import androidx.compose.runtime.*
import org.json.JSONObject
import java.util.UUID

internal data class HandIn(val page:String,val id:String,val version:String,val count:Int,val state:String) {
    fun matches(other:HandIn)=page==other.page && id==other.id && version==other.version && count==other.count

    fun settle(result:HandIn):HandIn {
        if(state!="pending" || !matches(result))return this
        return if(result.state=="accepted" || result.state=="unsent")result else this
    }
}

// This is a receipt lookup, never an offline queue. Do not persist answer text or images here.
internal class HandIns(private val prefs:SharedPreferences) {
    var current by mutableStateOf<HandIn?>(null)
        private set
    var supported=false
    private var verifyAt=0L
    var inFlight by mutableStateOf(false)
        private set
    fun tick() {
        if(inFlight && android.os.SystemClock.elapsedRealtime()>=verifyAt)inFlight=false
    }
    val waiting get()=current?.state=="pending"
    val refused get()=current?.state=="unsent"
    private fun remember(item:HandIn) {
        current=item
        inFlight=item.state=="pending"
        if(inFlight)verifyAt=android.os.SystemClock.elapsedRealtime()+8000
        prefs.edit().putString("receipt."+item.page,
            listOf(item.id,item.version,item.count,item.state).joinToString("|")).apply()
    }
    fun open(page:String) {
        inFlight=false
        current=prefs.getString("receipt.$page",null)?.split('|')?.takeIf { it.size==4 }?.let {
            HandIn(page,it[0],it[1],it[2].toIntOrNull() ?: return@let null,it[3])
        }
    }
    fun issue(page:String,version:String,count:Int,command:JSONObject) {
        if(!supported)return
        check(!waiting) { "正在核对上次提交" }
        val item=HandIn(page,UUID.randomUUID().toString(),version,count,"pending")
        remember(item)
        command.put("attempt",item.id).put("count",count)
    }
    fun receive(page:String,obj:JSONObject?,immediate:Boolean):String? {
        if(obj==null || obj.optString("key")!=page)return null
        val row=HandIn(page,obj.optString("id"),obj.optString("version"),obj.optInt("count",-1),obj.optString("state"))
        if(row.count<0 || row.version.isBlank() || row.id.isBlank())return null
        val before=current
        val next=when {
            before?.state=="pending" -> before.settle(row)
            immediate && row.state=="accepted" -> row // submitted on the desktop
            else -> return null
        }
        if(next==before)return null
        remember(next)
        return next.state
    }
    fun confirmed() {
        current?.takeIf { it.state=="pending" }?.let { remember(it.copy(state="accepted")) }
    }
    fun reset() { current=null; supported=false; inFlight=false }
}
