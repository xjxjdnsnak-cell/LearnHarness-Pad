package local.learnharness.pad

import android.content.Context
import android.os.Handler
import android.os.HandlerThread
import android.os.SystemClock
import org.json.JSONObject
import org.webrtc.*
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer

// All native calls, framing and Pad exchanges are serialized off the UI and
// WebRTC callback threads. DataChannel buffers must be copied before returning.
internal class DirectPeer(
    private val context: Context,
    val session: String,
    private val signal: (JSONObject) -> Unit,
    private val opened: () -> Unit,
    private val receive: (ByteArray) -> Unit,
    private val failed: () -> Unit
) {
    companion object {
        private const val CHUNK = 16383
        private val thread by lazy { HandlerThread("PadDirect").apply { start() } }
        private var factory: PeerConnectionFactory? = null
        private fun factory(context: Context): PeerConnectionFactory {
            factory?.let { return it }
            PeerConnectionFactory.initialize(PeerConnectionFactory.InitializationOptions.builder(context)
                .createInitializationOptions())
            return PeerConnectionFactory.builder().createPeerConnectionFactory().also { factory=it }
        }
    }

    private val worker=Handler(thread.looper)
    private var pc: PeerConnection?=null
    private var channel: DataChannel?=null
    @Volatile var online=false
        private set
    @Volatile private var closed=false
    private var remoteSet=false
    private val candidates=mutableListOf<IceCandidate>()
    private val incoming=ByteArrayOutputStream()
    private val outgoing=ArrayDeque<ByteArray>()
    private var offset=0
    private var queued=0
    private var lastPacket=SystemClock.elapsedRealtime()

    private fun runLater(block: () -> Unit) {
        worker.post {
            if(!closed) try { block() } catch (_: Exception) { failed() }
        }
    }
    private val timeout=object: Runnable {
        override fun run() {
            if(closed) return
            if(!online || SystemClock.elapsedRealtime()-lastPacket>15000) failed()
            else worker.postDelayed(this,4000)
        }
    }
    init { worker.postDelayed(timeout,21000) }

    fun close() {
        closed=true
        worker.post {
            worker.removeCallbacks(timeout)
            channel?.unregisterObserver()
            channel?.dispose()
            channel=null
            pc?.dispose()
            pc=null
            outgoing.clear()
        }
    }

    private inner class Sdp(private val done: () -> Unit): SdpObserver {
        override fun onSetSuccess() = runLater(done)
        override fun onCreateSuccess(sdp: SessionDescription) = runLater {
            pc!!.setLocalDescription(Sdp { signal(JSONObject().put("answer",sdp.description)) },sdp)
        }
        override fun onCreateFailure(reason: String) = failed()
        override fun onSetFailure(reason: String) = failed()
    }

    fun accept(value: JSONObject) = runLater {
        if(value.has("offer") && pc==null) {
            val config=PeerConnection.RTCConfiguration(listOf(
                PeerConnection.IceServer.builder("stun:stun.cloudflare.com:3478").createIceServer()))
            config.tcpCandidatePolicy=PeerConnection.TcpCandidatePolicy.DISABLED
            config.disableIPv6OnWifi=false
            val peer=checkNotNull(factory(context).createPeerConnection(config,events))
            pc=peer
            peer.setRemoteDescription(Sdp {
                remoteSet=true
                candidates.forEach { peer.addIceCandidate(it) }
                candidates.clear()
                peer.createAnswer(Sdp {},MediaConstraints())
            },SessionDescription(SessionDescription.Type.OFFER,value.getString("offer")))
        } else if(value.has("candidate")) {
            val ice=IceCandidate(value.getString("mid"),0,value.getString("candidate"))
            require(" typ relay" !in ice.sdp)
            if(remoteSet) pc!!.addIceCandidate(ice) else if(candidates.size<128) candidates.add(ice)
        }
    }

    private val events=object: PeerConnection.Observer {
        override fun onIceCandidate(c: IceCandidate) = runLater {
            if(!online) signal(JSONObject().put("candidate",c.sdp).put("mid",c.sdpMid))
        }
        override fun onConnectionChange(state: PeerConnection.PeerConnectionState) {
            if(state==PeerConnection.PeerConnectionState.FAILED ||
                state==PeerConnection.PeerConnectionState.DISCONNECTED) runLater { failed() }
        }
        override fun onDataChannel(dc: DataChannel) = runLater {
            check(channel==null && dc.label()=="lhpad/1")
            channel=dc
            dc.registerObserver(listener)
            checkChannel()
        }
        override fun onSignalingChange(state: PeerConnection.SignalingState) {}
        override fun onIceConnectionChange(state: PeerConnection.IceConnectionState) {}
        override fun onIceConnectionReceivingChange(receiving: Boolean) {}
        override fun onIceGatheringChange(state: PeerConnection.IceGatheringState) {}
        override fun onIceCandidatesRemoved(c: Array<IceCandidate>) {}
        override fun onAddStream(stream: MediaStream) {}
        override fun onRemoveStream(stream: MediaStream) {}
        override fun onRenegotiationNeeded() {}
    }
    private fun checkChannel() {
        when(channel?.state()) {
            DataChannel.State.OPEN -> if(!online) {
                online=true
                lastPacket=SystemClock.elapsedRealtime()
                opened()
            }
            DataChannel.State.CLOSING,DataChannel.State.CLOSED -> failed()
            else -> Unit
        }
    }
    private val listener=object: DataChannel.Observer {
        override fun onStateChange() = runLater { checkChannel() }
        override fun onBufferedAmountChange(previous: Long) = runLater { flush() }
        override fun onMessage(buffer: DataChannel.Buffer) {
            val data=buffer.data
            if(!buffer.binary || data.remaining() !in 2..CHUNK+1) return failed()
            val part=ByteArray(data.remaining())
            data.get(part)
            runLater {
                require(part[0].toInt()==0 || (part[0].toInt()==1 && part.size==CHUNK+1))
                require(incoming.size()+part.size-1<=1_200_000)
                incoming.write(part,1,part.size-1)
                if(part[0].toInt()==0) {
                    val bytes=incoming.toByteArray()
                    incoming.reset()
                    receive(bytes)
                    lastPacket=SystemClock.elapsedRealtime()
                }
            }
        }
    }

    fun send(data: ByteArray,preview: Boolean=false) = runLater {
        if(preview && queued+channel!!.bufferedAmount()>512*1024) return@runLater
        check(queued+data.size<=12*1024*1024)
        outgoing.addLast(data)
        queued+=data.size
        flush()
    }
    private fun flush() {
        val dc=channel ?: return
        while(outgoing.isNotEmpty() && dc.bufferedAmount()<256*1024) {
            val message=outgoing.first()
            val end=minOf(offset+CHUNK,message.size)
            val part=ByteBuffer.allocate(end-offset+1)
            part.put(if(end==message.size) 0.toByte() else 1.toByte())
            part.put(message,offset,end-offset)
            part.flip()
            check(dc.send(DataChannel.Buffer(part,true)))
            offset=end
            if(end==message.size) {
                outgoing.removeFirst()
                queued-=message.size
                offset=0
            }
        }
    }
}
