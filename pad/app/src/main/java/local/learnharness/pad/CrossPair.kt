package local.learnharness.pad

import android.os.Handler
import android.os.Looper
import okhttp3.*
import okio.ByteString
import okio.ByteString.Companion.toByteString
import org.json.JSONObject
import java.security.SecureRandom
import java.util.concurrent.TimeUnit
import javax.net.ssl.SSLContext

internal fun signalClient(pin:String):OkHttpClient {
    val builder=OkHttpClient.Builder().followRedirects(false).followSslRedirects(false)
        .connectTimeout(7,TimeUnit.SECONDS).pingInterval(20,TimeUnit.SECONDS)
    if(pin.isNotEmpty()){
        require(pin.matches(Regex("[a-f0-9]{64}")))
        val trust=LanPin(pin)
        val tls=SSLContext.getInstance("TLS")
        tls.init(null,arrayOf(trust),null)
        builder.sslSocketFactory(tls.socketFactory,trust)
    }
    return builder.build()
}

// Only enrollment and ICE metadata use this socket. The QR secret is never persisted.
internal class CrossPair(raw:String, private val status:(String)->Unit,
                         private val resume:()->Unit,
                         private val accept:(JSONObject)->Unit):WebSocketListener() {
    private val main=Handler(Looper.getMainLooper())
    private val data=JSONObject(raw.removePrefix("LHPAD2:"))
    private val keyPattern=Regex("[0-9a-f]{64}")
    private val cipher=PacketCipher(data)
    private val random=SecureRandom()
    private val code=(100000+random.nextInt(900000)).toString()
    private val nonce=ByteArray(16).also { random.nextBytes(it) }.toByteString().hex()
    private val url=data.getString("url")
    private val pin=data.optString("pin")
    private val room=data.getString("room")
    private val request=Request.Builder().url(url).header("Authorization","Bearer p-$room").build()
    private val client=signalClient(pin)
    private var active:WebSocket?=null
    private val expire=Runnable{fail()}
    init {
        require(raw.startsWith("LHPAD2:") && raw.length<=1024 && url.startsWith("wss://") &&
            request.url.encodedPath=="/signal" && request.url.query==null && request.url.fragment==null &&
            request.url.username.isEmpty() && request.url.password.isEmpty() &&
            room.matches(keyPattern) && data.getString("key").matches(keyPattern))
    }
    fun start(){
        status("正在连接跨网信令服务")
        active=client.newWebSocket(request,this)
        main.postDelayed(expire,120000)
    }
    fun cancel(){
        main.removeCallbacks(expire)
        active?.cancel()
        active=null
    }
    private fun fail(reason:String="配对码过期或连接中断"){
        cancel()
        status("跨网配对未完成 · $reason，请刷新电脑二维码后重试")
        resume()
    }
    override fun onMessage(ws:WebSocket,text:String){
        main.post {
            if(ws!==active)return@post
            if(text=="ready"){
                val msg=JSONObject().put("code",code).put("nonce",nonce)
                if(ws.send(cipher.seal(msg,true)))status("请在电脑确认 · $code") else fail()
            }else status("等待电脑确认连接")
        }
    }
    override fun onMessage(ws:WebSocket,bytes:ByteString){
        main.post {
            if(ws!==active)return@post
            runCatching {
                require(bytes.size<=65536)
                val grant=cipher.open(bytes,true)
                require(grant.getString("nonce")==nonce && grant.getString("key").matches(keyPattern) &&
                    grant.getString("room").matches(keyPattern))
                val near=grant.getJSONObject("nearby")
                val hosts=near.getJSONArray("hosts")
                require(hosts.length()<=12 && near.getInt("port") in 1..65535 && near.getString("pin").matches(keyPattern))
                for(i in 0 until hosts.length())localIp(hosts.getString(i))
                val device=near.getJSONObject("device")
                require(device.getString("key").matches(keyPattern) && device.getString("token").matches(keyPattern))
                val next=JSONObject().put("url",url).put("pin",pin).put("token","p-"+grant.getString("room"))
                    .put("key",grant.getString("key")).put("nearby",near)
                cancel()
                accept(next)
            }.onFailure {fail("配对信息无效或无法保存")}
        }
    }
    override fun onFailure(ws:WebSocket,t:Throwable,response:Response?){
        val reason=when {
            response!=null -> "信令服务返回 ${response.code}"
            t is java.net.UnknownHostException -> "无法解析信令地址"
            t is javax.net.ssl.SSLException -> "信令服务安全连接失败"
            t is java.net.SocketTimeoutException -> "信令连接超时"
            else -> "无法访问跨网信令服务"
        }
        main.post{if(active===ws)fail(reason)}
    }
    override fun onClosing(ws:WebSocket,code:Int,reason:String){ws.close(1000,null);main.post{if(active===ws)fail()}}
}
