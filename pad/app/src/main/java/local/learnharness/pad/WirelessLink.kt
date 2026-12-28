package local.learnharness.pad

import android.content.Context
import android.os.Handler
import android.os.Looper
import androidx.compose.runtime.*
import okhttp3.*
import okio.ByteString
import okio.ByteString.Companion.toByteString
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.security.KeyStore
import java.security.cert.CertificateFactory
import java.util.UUID
import java.util.concurrent.TimeUnit
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec
import javax.net.ssl.*

/** An immutable revision acknowledged by the desktop is the only valid delta base. */
internal class StrokeDelta {
    private var previous: PageSnapshot? = null

    fun encode(frame: PageSnapshot, known: String): JSONObject {
        val result = frame.header()
        val current = frame.strokes ?: return result
        val base = previous?.takeIf { it.key == frame.key && it.version == known }
        val old = base?.strokes.orEmpty()
        val add = encodeLines(current.filter { (id,line) -> old[id] !== line })
        previous = frame
        return result.put("base",base?.version ?: "").put("add",add)
            .put("remove",JSONArray(old.keys.filterNot(current::containsKey)))
    }
}

private class Pairing(json: JSONObject) : PacketCipher(json) {
    val request = Request.Builder().url(json.getString("url")).header("Authorization","Bearer "+json.getString("token")).build()
    val client: OkHttpClient
    init {
        require(request.isHttps)
        client = if(json.has("ca")) legacyClient(json) else signalClient(json.optString("pin"))
    }
    private fun legacyClient(json:JSONObject):OkHttpClient {
        val cert = CertificateFactory.getInstance("X.509").generateCertificate(json.getString("ca").byteInputStream())
        val store = KeyStore.getInstance(KeyStore.getDefaultType())
        store.load(null)
        store.setCertificateEntry("relay",cert)
        val tm = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm())
        tm.init(store)
        val trust = tm.trustManagers.single() as X509TrustManager
        val tls = SSLContext.getInstance("TLS")
        tls.init(null,arrayOf(trust),null)
        return OkHttpClient.Builder().sslSocketFactory(tls.socketFactory,trust)
            .followRedirects(false).followSslRedirects(false).connectTimeout(7,TimeUnit.SECONDS)
            .pingInterval(20,TimeUnit.SECONDS).build()
    }

}

internal open class PacketCipher(json: JSONObject) {
    private val key = SecretKeySpec(json.getString("key").chunked(2).map { it.toInt(16).toByte() }.toByteArray(),"AES")
    init { require(key.encoded.size==32) }
    fun open(bytes: ByteString, signal: Boolean=false): JSONObject {
        require(bytes.size in 29..1_200_000)
        val data = bytes.toByteArray()
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.DECRYPT_MODE,key,GCMParameterSpec(128,data,0,12))
        c.updateAAD((if(signal) "desktop/ice1" else "desktop").toByteArray())
        return JSONObject(String(c.doFinal(data,12,data.size-12),Charsets.UTF_8))
    }

    fun seal(value: JSONObject, signal: Boolean=false): ByteString {
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.ENCRYPT_MODE,key)
        c.updateAAD((if(signal) "pad/ice1" else "pad").toByteArray())
        val data = value.toString().toByteArray()
        check(data.size < 6_000_000)
        return (c.iv + c.doFinal(data)).toByteString()
    }
}

internal class WirelessLink(private val context: Context,
    private val exchange: (JSONObject, StrokeDelta?, () -> Boolean) -> JSONObject,
    private val disconnected: () -> Unit) {
    private val file = File(context.filesDir,"wireless.json")
    private val main = Handler(Looper.getMainLooper())
    private val prefs = context.getSharedPreferences("relay",Context.MODE_PRIVATE)
    private val roamingFile=android.util.AtomicFile(File(context.filesDir,"roaming.json"))
    private var profile=runCatching { JSONObject(String(roamingFile.readFully(),Charsets.UTF_8)) }.getOrNull()
    private val fallback=Runnable { startPeer() }
    private val nearby=LanClient(context,exchange,{
        if(roaming && foreground && enabled && peer?.online!=true){
            disconnected()
            main.removeCallbacks(fallback)
            startPeer()
        }
    },"nearby.json") {
        main.removeCallbacks(fallback)
        main.removeCallbacks(retry)
        socket?.cancel()
        socket=null
        peer?.close()
        peer=null
    }.also { it.configure(profile?.optJSONObject("nearby")) }
    private var enrolling:CrossPair?=null
    var enrollment by mutableStateOf("")
        private set
    var hasProfile by mutableStateOf(profile!=null)
        private set
    var roaming by mutableStateOf(hasProfile && prefs.getBoolean("roaming",false))
        private set
    val lan=LanClient(context,exchange,disconnected)
    val iroh=IrohLink(context,exchange){live.stop();disconnected()}
    var experimental by mutableStateOf(prefs.getBoolean("iroh",false))
        private set
    var local by mutableStateOf(prefs.getBoolean("local",false))
        private set
    var wide by mutableStateOf(file.isFile)
        private set
    val paired get()=if(experimental) iroh.paired else roaming || if(local) lan.paired else wide
    var enabled by mutableStateOf(prefs.getBoolean("enabled",true))
        private set
    private var publicStatus by mutableStateOf("未连接")
    var status: String
        get()=if(experimental) iroh.status else if(roaming && nearby.connected) nearby.status else if(local) lan.status else publicStatus
        private set(value) { publicStatus=value }
    private var publicLatency by mutableIntStateOf(-1)
    var latency: Int
        get()=if(experimental) iroh.latency else if(roaming && nearby.connected) nearby.latency else if(local) lan.latency else publicLatency
        private set(value) { publicLatency=value }
    private var config: Pairing? = null
    private var foreground = false
    private var delay = 1000L
    @Volatile private var socket: WebSocket? = null
    @Volatile private var peer: DirectPeer? = null
    private val retry = Runnable { connect() }
    val live = LiveInk()
    val access=StudyAccess(context.getSharedPreferences("study-access",Context.MODE_PRIVATE))
    private fun permissions()=when {
        experimental -> iroh.permissionId
        roaming -> profile?.optString("permissions")?.ifBlank { "existing-roaming" }
        local -> lan.permissionId
        wide -> "existing-wide"
        else -> null
    }
    fun studyRoute(remote:Boolean)=if(remote)"wireless-"+requireNotNull(permissions()) else "usb"
    fun identify(remote:Boolean,station:String,session:String):Boolean {
        val key=if(remote) permissions() else "usb-$station-$session"
        return access.select(key,station,if(remote)"无线" else "USB")
    }

    fun watch(msg: JSONObject) {
        if(experimental)return iroh.watch(msg,live)
        if(roaming && nearby.connected) return nearby.watch(msg,live)
        if(local) return lan.watch(msg,live)
        val target = peer ?: return
        val pair = config ?: return
        val session = msg.getString("session")
        live.subscribe(msg.optString("stream")) { event ->
            // Never interrupt a final PNG transfer for a transient preview.
            if (target===peer) runCatching {
                target.send(pair.seal(event.put("session",session)).toByteArray(),event.has("points"))
            }.onFailure { main.post { if(peer===target) retryDirect() } }
        }
    }

    fun resume() {
        foreground = true
        wide = file.isFile
        if (enabled) connect()
    }
    fun pause() {
        foreground = false
        disconnect()
    }
    private fun disconnect() {
        iroh.stop()
        main.removeCallbacks(fallback)
        nearby.stop()
        if(enrolling!=null){
            enrolling?.cancel()
            enrolling=null
            enrollment=""
        }
        lan.stop()
        peer?.close()
        peer=null
        latency=-1
        disconnected()
        live.stop()
        main.removeCallbacks(retry)
        socket?.cancel()
        socket = null
        delay = 1000
        status = "已断开"
    }
    fun toggle(on: Boolean) {
        enabled = on
        prefs.edit().putBoolean("enabled",on).apply()
        if (on) connect() else disconnect()
    }
    fun forget() {
        access.clear()
        disconnect()
        if(experimental)return iroh.forget()
        if(roaming){
            roamingFile.delete()
            profile=null
            nearby.configure(null)
            roaming=false
            hasProfile=false
            config=null
            local=true
            prefs.edit().putBoolean("local",true).putBoolean("roaming",false).apply()
            return
        }
        if(local) return lan.forget()
        config = null
        wide = !file.delete() && file.exists()
        if (paired) status = "解除失败"
    }
    fun useIroh(scan:String?=null,share:Boolean=false){
        access.clear()
        disconnect()
        if(scan!=null)iroh.scan(scan,access.newPair(share))
        experimental=true
        roaming=false
        local=false
        prefs.edit().putBoolean("iroh",true).putBoolean("roaming",false).putBoolean("local",false).apply()
        toggle(true)
    }
    fun useLocal(on:Boolean,scan:String?=null,share:Boolean=false) {
        if(scan?.startsWith("LHI1:")==true)return useIroh(scan,share)
        access.clear()
        if(scan?.startsWith("LHPAD2:")==true){
            val next=CrossPair(scan,{enrollment=it},{
                enrolling=null
                if(enabled)connect()
            }) { grant ->
                grant.put("permissions",access.newPair(share))
                val out=roamingFile.startWrite()
                try {out.write(grant.toString().toByteArray());roamingFile.finishWrite(out)}
                catch(e:Exception){roamingFile.failWrite(out);throw e}
                profile=grant
                hasProfile=true
                nearby.configure(grant.getJSONObject("nearby"))
                useRoaming()
            }
            disconnect()
            enrolling=next
            next.start()
            return
        }
        disconnect()
        if(scan!=null) try { lan.scan(scan,access.newPair(share)) } catch(e:Exception) {
            if(enabled) connect()
            throw e
        }
        roaming=false
        config=null
        local=on
        experimental=false
        prefs.edit().putBoolean("iroh",false).apply()
        prefs.edit().putBoolean("local",on).putBoolean("roaming",false).apply()
        toggle(true)
    }
    fun useRoaming(){
        if(!hasProfile)return
        disconnect()
        experimental=false
        prefs.edit().putBoolean("iroh",false).apply()
        enrollment=""
        local=false
        roaming=true
        config=null
        prefs.edit().putBoolean("local",false).putBoolean("roaming",true).apply()
        toggle(true)
    }
    private fun retryDirect() {
        val backoff=delay
        disconnect()
        if(!foreground || !enabled) return
        status="直连中断 · 自动重试"
        main.postDelayed(retry,backoff)
        delay=(backoff*2).coerceAtMost(12000L)
    }
    private fun connect() {
        if(enrolling!=null)return
        if(experimental){if(foreground && enabled)iroh.start();return}
        if(local) { if(foreground && enabled) lan.start();return }
        if(roaming && foreground && enabled){
            status="正在寻找同网电脑"
            if(nearby.paired && profile?.getJSONObject("nearby")?.getJSONArray("hosts")?.length()!=0){
                nearby.start()
                main.removeCallbacks(fallback)
                main.postDelayed(fallback,1800)
                return
            }
        }
        startPeer()
    }
    private fun startPeer() {
        if (local || !foreground || !enabled || !paired || socket != null || nearby.connected) return
        status = "正在连接"
        val pair = config ?: runCatching { Pairing(if(roaming) checkNotNull(profile) else JSONObject(file.readText())) }.getOrElse {
            status = "请重新配对"
            return
        }.also { config = it }
        socket = pair.client.newWebSocket(pair.request,object: WebSocketListener() {
            override fun onMessage(ws: WebSocket, text: String) {
                main.post {
                    if(ws!==socket || peer?.online==true) return@post
                    peer?.close()
                    peer=null
                    if(text!="ready") {
                        status="等待电脑"
                        return@post
                    }
                    status="尝试 IPv6 直连和 IPv4 打洞"
                    val session=UUID.randomUUID().toString()
                    val delta=StrokeDelta()
                    var sequence=0L
                    lateinit var direct: DirectPeer
                    fun fail() { main.post { if(peer===direct) retryDirect() } }
                    fun send(data: JSONObject) = direct.send(pair.seal(data).toByteArray())
                    direct=DirectPeer(context,session,
                        signal={ fields ->
                            if(peer===direct && !ws.send(pair.seal(fields.put("session",session),true))) fail()
                        },
                        opened={
                            send(JSONObject().put("hello",session).put("push",true))
                            main.post {
                                if(peer===direct) {
                                    nearby.stop()
                                    status="已直连 · 不经中继"
                                    delay=1000
                                }
                            }
                        },
                        receive={ bytes ->
                            val msg=pair.open(bytes.toByteString())
                            check(msg.getString("session")==session)
                            if(msg.has("ping")) {
                                // The first direct probe confirms the desktop received our hello.
                                if(!msg.has("rtt")) ws.close(1000,null)
                                send(JSONObject().put("pong",msg.getLong("ping")))
                                main.post {
                                    if(peer===direct){
                                        latency=msg.optInt("rtt",-1)
                                        status=when(msg.optString("path")){
                                            "IPv6" -> "IPv6 已直连"
                                            "UDP" -> "IPv4 UDP 已直连"
                                            "本地" -> "本地已直连"
                                            else -> "已直连"
                                        }
                                    }
                                }
                            } else if(msg.getLong("seq")>sequence) {
                                sequence=msg.getLong("seq")
                                val reply=exchange(msg,delta) { peer===direct }
                                send(reply.put("id",msg.getString("id")).put("at",System.currentTimeMillis()))
                            }
                        },
                        failed=::fail)
                    peer=direct
                    if(!ws.send(pair.seal(JSONObject().put("hello",session),true))) fail()
                }
            }
            override fun onMessage(ws: WebSocket, bytes: ByteString) {
                try {
                    require(bytes.size<=128*1024)
                    val msg=pair.open(bytes,true)
                    main.post {
                        val direct=peer ?: return@post
                        if(socket===ws && !direct.online && msg.optString("session")==direct.session)
                            direct.accept(msg)
                    }
                } catch (_: Exception) { ws.cancel() }
            }
            private fun lost(ws: WebSocket) {
                main.post {
                    if(socket===ws && peer?.online!=true) retryDirect()
                }
            }
            override fun onFailure(ws: WebSocket,t: Throwable,response: Response?) = lost(ws)
            override fun onClosing(ws: WebSocket,code: Int,reason: String) { ws.close(1000,null); lost(ws) }
        })
    }
}
