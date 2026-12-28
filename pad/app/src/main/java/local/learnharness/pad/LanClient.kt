package local.learnharness.pad

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.os.Handler
import android.os.Looper
import android.util.AtomicFile
import androidx.compose.runtime.*
import okhttp3.*
import okio.ByteString
import okio.ByteString.Companion.toByteString
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.InetAddress
import java.net.Proxy
import java.security.cert.CertificateException
import java.security.cert.X509Certificate
import java.util.concurrent.TimeUnit
import javax.net.ssl.SSLContext
import javax.net.ssl.X509TrustManager

// Numeric private addresses only. No platform DNS or proxy is consulted for a QR.
internal fun localIp(value:String): InetAddress {
    val parts=value.split('.')
    require(parts.size==4 && parts.all { it.length in 1..3 && it.all { c->c in '0'..'9' } && it.toInt() in 0..255 })
    return InetAddress.getByAddress(parts.map { it.toInt().toByte() }.toByteArray()).also {
        require(it.isSiteLocalAddress || it.isLinkLocalAddress)
    }
}

internal class LanPin(val pin:String): X509TrustManager {
    override fun getAcceptedIssuers()=emptyArray<X509Certificate>()
    override fun checkClientTrusted(chain:Array<X509Certificate>,type:String) { throw CertificateException() }
    override fun checkServerTrusted(chain:Array<X509Certificate>,type:String) {
        val cert=chain.firstOrNull() ?: throw CertificateException()
        cert.checkValidity()
        if(cert.encoded.toByteString().sha256().hex()!=pin) throw CertificateException("设备证书不符")
    }
}

internal class LanClient(context:Context,
    private val exchange:(JSONObject,StrokeDelta?,()->Boolean)->JSONObject,
    private val disconnected:()->Unit, name:String="lan.json",
    private val onReady:()->Unit={}) {
    private val file=AtomicFile(File(context.filesDir,name))
    private val main=Handler(Looper.getMainLooper())
    private val nsd=context.getSystemService(NsdManager::class.java)
    private val base=OkHttpClient.Builder().proxy(Proxy.NO_PROXY).followRedirects(false)
        .connectTimeout(1800,TimeUnit.MILLISECONDS).pingInterval(8,TimeUnit.SECONDS).build()
    private var saved=runCatching { JSONObject(String(file.readFully(),Charsets.UTF_8)) }.getOrNull()
    private var invite:JSONObject?=null
    private var address:String?=null
    private var newPort=0
    private var search:NsdManager.DiscoveryListener?=null
    @Volatile private var socket:WebSocket?=null
    @Volatile private var cipher:PacketCipher?=null
    private var active=false
    private val retry=Runnable { start() }
    var paired by mutableStateOf(saved!=null)
        private set
    var status by mutableStateOf(if(paired) "等待电脑" else "请扫码配对")
        private set
    var latency by mutableIntStateOf(-1)
        private set
    var connected by mutableStateOf(false)
        private set
    fun configure(data:JSONObject?) {
        stop()
        address=null
        saved=data
        paired=data!=null
    }

    val permissionId get()=saved?.optString("permissions")?.ifBlank { "existing-lan" }
    fun scan(raw:String,permissionId:String) {
        require(raw.length<=1024 && raw.startsWith("LHPAD1:"))
        val data=JSONObject(raw.removePrefix("LHPAD1:"))
        require(data.getString("id").matches(Regex("[a-f0-9]{16}")) &&
            data.getString("pin").matches(Regex("[a-f0-9]{64}")) &&
            data.getString("secret").matches(Regex("[a-f0-9]{48}")) &&
            data.getInt("port") in 1..65535)
        val hosts=data.getJSONArray("hosts")
        require(hosts.length() in 1..12)
        for(i in 0 until hosts.length()) localIp(hosts.getString(i))
        invite=data.put("permissions",permissionId)
        address=null
        status="正在连接电脑"
    }

    fun watch(msg:JSONObject,live:LiveInk) {
        val ws=socket ?: return
        val key=cipher ?: return
        val session=msg.getString("session")
        live.subscribe(msg.optString("stream")) { event->
            if(ws===socket && (ws.queueSize()<512*1024 || !event.has("points")))
                runCatching { if(!ws.send(key.seal(event.put("session",session)))) ws.cancel() }
                    .onFailure { ws.cancel() }
        }
    }

    private fun stopSearch() {
        search?.let { runCatching { nsd.stopServiceDiscovery(it) } }
        search=null
    }
    fun stop() {
        connected=false
        active=false
        main.removeCallbacks(retry)
        stopSearch()
        socket?.cancel()
        socket=null
        cipher=null
        latency=-1
        invite=null
        status=if(paired) "已断开" else "请扫码配对"
    }
    fun forget() {
        stop()
        file.delete()
        saved=null
        address=null
        paired=false
        status="请扫码配对"
    }

    @Suppress("DEPRECATION")
    private fun discover(id:String) {
        if(search!=null) return
        val listener=object:NsdManager.DiscoveryListener {
            override fun onServiceFound(info:NsdServiceInfo) {
                if(info.serviceName!="pad-$id") return
                val owner=this
                runCatching { nsd.resolveService(info,object:NsdManager.ResolveListener {
                    override fun onResolveFailed(service:NsdServiceInfo,code:Int) {}
                    override fun onServiceResolved(service:NsdServiceInfo) {
                        val ip=service.host?.hostAddress ?: return
                        if(runCatching { localIp(ip) }.isFailure || service.port !in 1..65535) return
                        main.post {
                            if(search!==owner || !active) return@post
                            address=ip
                            newPort=service.port
                            if(socket==null) { main.removeCallbacks(retry);start() }
                        }
                    }
                }) }
            }
            override fun onStartDiscoveryFailed(type:String,code:Int) {
                main.post { if(search===this) stopSearch() }
            }
            override fun onStopDiscoveryFailed(type:String,code:Int) {}
            override fun onDiscoveryStarted(type:String) {}
            override fun onDiscoveryStopped(type:String) {}
            override fun onServiceLost(info:NsdServiceInfo) {}
        }
        search=listener
        runCatching { nsd.discoverServices("_lhpad._tcp.",NsdManager.PROTOCOL_DNS_SD,listener) }
            .onFailure { search=null }
    }

    fun start() {
        active=true
        if(socket!=null) return
        val data=invite ?: saved ?: return
        val pairing=invite!=null
        val hosts=data.getJSONArray("hosts")
        val addresses=(listOfNotNull(address)+(0 until hosts.length()).map { hosts.getString(it) })
            .distinct().map(::localIp)
        val port=if(address!=null) newPort else data.getInt("port")
        val trust=LanPin(data.getString("pin"))
        val tls=SSLContext.getInstance("TLS")
        tls.init(null,arrayOf(trust),null)
        val client=base.newBuilder().sslSocketFactory(tls.socketFactory,trust)
            .dns(object:Dns { override fun lookup(hostname:String)=addresses }).build()
        val device=data.optJSONObject("device")
        val token=if(pairing) data.getString("secret") else device!!.getString("token")
        val path=if(pairing) "pair" else "link"
        val req=Request.Builder().url("wss://lhpad.local:$port/$path").header("Authorization","Bearer $token").build()
        if(!pairing) {
            cipher=PacketCipher(device!!)
            status="寻找局域网电脑…"
            discover(data.getString("id"))
        }
        socket=client.newWebSocket(req,object:WebSocketListener() {
            private val delta=StrokeDelta()
            private var sequence=0L
            private var session=""
            override fun onMessage(ws:WebSocket,text:String) {
                if(ws!==socket) return
                try {
                    val obj=JSONObject(text)
                    if(pairing) {
                        main.post {
                            if(ws!==socket) return@post
                            if(obj.has("code")) {
                                status="请在电脑确认 · "+obj.getString("code")
                            } else {
                                val creds=obj.getJSONObject("device")
                                val next=JSONObject().put("device",creds).put("id",data.getString("id"))
                                    .put("permissions",data.getString("permissions"))
                                    .put("hosts",hosts).put("pin",trust.pin).put("port",port)
                                try {
                                    val out=file.startWrite()
                                    try { out.write(next.toString().toByteArray());file.finishWrite(out) }
                                    catch(e:Exception) { file.failWrite(out);throw e }
                                    saved=next
                                    paired=true
                                    invite=null
                                    socket=null
                                    ws.close(1000,null)
                                    start()
                                } catch(_:Exception) { status="无法保存配对，请重试"; ws.cancel() }
                            }
                        }
                    } else {
                        check(session.isEmpty())
                        session=obj.getString("session")
                        check(ws.send(cipher!!.seal(JSONObject().put("hello",session).put("push",true))))
                        main.post { if(socket===ws){ stopSearch();connected=true;status="局域网已直连";onReady() } }
                    }
                } catch(_:Exception) { ws.cancel() }
            }
            override fun onMessage(ws:WebSocket,bytes:ByteString) {
                if(socket!==ws || pairing) return
                try {
                    val key=cipher!!
                    val msg=key.open(bytes)
                    check(session.isNotEmpty() && msg.getString("session")==session)
                    if(msg.has("ping")) {
                        check(ws.send(key.seal(JSONObject().put("pong",msg.getLong("ping")))))
                        main.post { if(socket===ws) latency=msg.optInt("rtt",-1) }
                    } else if(msg.getLong("seq")>sequence) {
                        sequence=msg.getLong("seq")
                        val result=exchange(msg,delta) { socket===ws }
                        check(ws.send(key.seal(result.put("id",msg.getString("id")).put("at",System.currentTimeMillis()))))
                    }
                } catch(_:Exception) { ws.cancel() }
            }
            private fun lost(ws:WebSocket) {
                main.post {
                    if(ws!==socket) return@post
                    socket=null
                    cipher=null
                    connected=false
                    if(!active)return@post
                    disconnected()
                    latency=-1
                    if(pairing) {
                        invite=null
                        status="配对未完成 · 请检查同一网络，刷新二维码后重试"
                    } else if(active) {
                        status="局域网断开 · 正在重试"
                        main.postDelayed(retry,1600)
                    }
                }
            }
            override fun onFailure(ws:WebSocket,t:Throwable,response:Response?)=lost(ws)
            override fun onClosing(ws:WebSocket,code:Int,reason:String) { ws.close(1000,null);lost(ws) }
            override fun onClosed(ws:WebSocket,code:Int,reason:String)=lost(ws)
        })
    }
}
