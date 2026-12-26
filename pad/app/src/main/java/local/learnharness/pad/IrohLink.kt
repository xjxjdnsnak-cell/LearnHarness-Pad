package local.learnharness.pad

import android.content.Context
import android.os.Handler
import android.os.Looper
import androidx.compose.runtime.*
import computer.iroh.*
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.security.SecureRandom
import java.util.zip.DeflaterOutputStream
import java.util.zip.InflaterInputStream

private const val MAX_PACKET=8*1024*1024

private suspend fun RecvStream.packet():JSONObject {
    val n=ByteBuffer.wrap(readExact(4u)).int
    require(n in 1..MAX_PACKET)
    val data=ByteArrayOutputStream()
    InflaterInputStream(readExact(n.toUInt()).inputStream()).use { input ->
        val buf=ByteArray(8192)
        while(true){
            val count=input.read(buf)
            if(count<0)break
            require(data.size()+count<=MAX_PACKET)
            data.write(buf,0,count)
        }
    }
    return JSONObject(data.toString("UTF-8"))
}
private suspend fun SendStream.packet(value:JSONObject){
    val data=ByteArrayOutputStream()
    DeflaterOutputStream(data).use { it.write(value.toString().toByteArray()) }
    require(data.size()<=MAX_PACKET)
    writeAll(ByteBuffer.allocate(4+data.size()).putInt(data.size()).put(data.toByteArray()).array())
}

internal class IrohLink(private val context:Context,
    private val exchange:(JSONObject,StrokeDelta?,()->Boolean)->JSONObject,
    private val lost:()->Unit){
    private val prefs=context.getSharedPreferences("iroh",Context.MODE_PRIVATE)
    private val main=Handler(Looper.getMainLooper())
    private val scope=CoroutineScope(Dispatchers.IO+SupervisorJob())
    private var job:Job?=null
    private var invite:JSONObject?=null
    private var stored=prefs.getString("pair",null)?.let { JSONObject(it) }
    private var run=0L
    @Volatile private var outbound:Channel<JSONObject>?=null
    var paired by mutableStateOf(stored!=null)
        private set
    var status by mutableStateOf("请扫描电脑的 iroh 配对码")
        private set
    var latency by mutableIntStateOf(-1)
        private set
    val permissionId get()=stored?.optString("permissions")?.ifBlank { "existing-iroh" }
    fun scan(raw:String,permissionId:String){
        require(raw.length<=4096 && raw.startsWith("LHI1:"))
        val obj=JSONObject(raw.substring(5))
        require(obj.getString("token").matches(Regex("[a-f0-9]{64}")))
        EndpointTicket.fromString(obj.getString("ticket"))
        invite=JSONObject().put("ticket",obj.getString("ticket")).put("token",obj.getString("token"))
            .put("permissions",permissionId)
            .put("key",android.util.Base64.encodeToString(SecretKey.generate().toBytes(),2))
            .put("code",(100000+SecureRandom().nextInt(900000)).toString())
    }
    fun watch(msg:JSONObject,live:LiveInk){
        val q=outbound?:return
        val session=msg.getString("session")
        live.subscribe(msg.optString("stream")){event->
            if(q===outbound && !q.trySend(event.put("session",session)).isSuccess)q.close()
        }
    }
    fun stop(){
        run++
        outbound=null
        job?.cancel()
        job=null
        latency=-1
        invite=null
        status="已断开"
    }
    fun forget(){
        stop()
        prefs.edit().remove("pair").apply()
        stored=null
        paired=false
        status="已解除配对"
    }
    fun start(){
        if(job?.isActive==true)return
        val pair=invite?:stored?:return
        val generation=++run
        job=scope.launch {
            fun update(fn:()->Unit){main.post{if(run==generation)fn()}}
            IrohAndroid.installAndroidContext(context.applicationContext)
            var backoff=900L
            while(isActive){
                var ep:Endpoint?=null
                try {
                    update {status="iroh · 正在连接"}
                    val ticket=EndpointTicket.fromString(pair.getString("ticket"))
                    ep=Endpoint.bind(EndpointOptions(secretKey=android.util.Base64.decode(pair.getString("key"),2)))
                    val conn=withTimeout(22000L){ep.connect(ticket.endpointAddr(),"lh-pad/iroh-1".toByteArray())}
                    val stream=conn.openBi()
                    val tx=stream.send()
                    val rx=stream.recv()
                    tx.packet(JSONObject().put("token",pair.optString("token")).put("code",pair.optString("code")))
                    if(pair.has("code"))update {status="请在电脑确认 · "+pair.getString("code")}
                    val hello=withTimeout(if(pair.has("token"))125000L else 15000L){rx.packet()}
                    val session=hello.getString("session")
                    pair.remove("code")
                    pair.remove("token")
                    backoff=900L
                    val q=Channel<JSONObject>(96)
                    update {
                        if(invite===pair){
                            stored=pair
                            prefs.edit().putString("pair",pair.toString()).apply()
                            invite=null
                            paired=true
                        }
                        outbound=q
                        status="iroh · 已连接"
                    }
                    val delta=StrokeDelta()
                    var seq=0L
                    coroutineScope {
                        val writer=launch {for(msg in q)tx.packet(msg);error("queue closed")}
                        try {
                            q.send(JSONObject().put("hello",session).put("push",true))
                            while(isActive){
                                val msg=withTimeout(24000L){rx.packet()}
                                require(msg.getString("session")==session)
                                if(msg.has("ping")){
                                    val p=conn.paths().firstOrNull {it.isSelected}
                                    val route=when {
                                        p==null -> "unknown"
                                        p.isRelay -> "relay"
                                        p.remoteAddr.count{it==':'}>1 -> "ipv6"
                                        else -> "ipv4"
                                    }
                                    q.send(JSONObject().put("pong",msg.getLong("ping")).put("route",route))
                                    update {
                                        latency=p?.rttMs?.toInt()?:-1
                                        status=when(route){
                                            "unknown" -> "iroh · 连接中"
                                            "relay" -> "已连接 · 加密中继"
                                            "ipv6" -> "已连接 · IPv6 直连"
                                            else -> "已连接 · IPv4 直连"
                                        }
                                    }
                                }else if(msg.getLong("seq")>seq){
                                    seq=msg.getLong("seq")
                                    val reply=exchange(msg,delta){outbound===q}
                                    q.send(reply.put("id",msg.getString("id")).put("at",System.currentTimeMillis()))
                                }
                            }
                        }finally{writer.cancel()}
                    }
                }catch(_:Exception){
                    ensureActive()
                    update {outbound=null;latency=-1;lost();status="iroh · 自动重连中"}
                    if(pair.has("token")){
                        update {invite=null;status="未能配对，请刷新电脑上的 iroh 码重试"}
                        break
                    }
                }finally{
                    withContext(NonCancellable){withTimeoutOrNull(3500L){runCatching{ep?.shutdown()}}}
                }
                delay(backoff)
                backoff=(backoff*2).coerceAtMost(9000L)
            }
        }
    }
}
