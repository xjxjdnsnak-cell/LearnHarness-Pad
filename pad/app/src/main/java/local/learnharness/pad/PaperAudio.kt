package local.learnharness.pad

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.os.Process
import android.os.SystemClock
import android.util.Log

/** One writer per burst of handwriting. No audio work or blocking writes on the Ink thread. */
internal class PaperAudio(private val onError: () -> Unit) {
    @Volatile private var gain = 0f
    @Volatile private var speed = 0f
    @Volatile private var pressure = 0f
    @Volatile private var until = 0L
    @Volatile private var writer: Thread? = null

    fun play(level: Float, velocity: Float, force: Float) {
        if (level <= 0f) return
        speed = velocity
        pressure = force
        gain = level
        until = SystemClock.uptimeMillis() + 38
        prepare()
    }

    fun prepare() {
        if (writer == null) synchronized(this) {
            if (writer == null) {
                val thread = Thread(::stream, "PaperAudio")
                writer = thread
                thread.start()
            }
        }
    }

    fun quiet() { until = 0L }

    @Synchronized fun close() {
        quiet()
        writer = null
    }

    private fun stream() {
        val current = Thread.currentThread()
        var track: AudioTrack? = null
        try {
            Process.setThreadPriority(Process.THREAD_PRIORITY_AUDIO)
            val format = AudioFormat.Builder().setSampleRate(48000)
                .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                .setEncoding(AudioFormat.ENCODING_PCM_16BIT).build()
            val audio = AudioTrack.Builder().setAudioFormat(format)
                .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build())
                .setTransferMode(AudioTrack.MODE_STREAM)
                .setPerformanceMode(AudioTrack.PERFORMANCE_MODE_LOW_LATENCY)
                .setBufferSizeInBytes(1920).build()
            track = audio
            val pcm = ShortArray(240)
            val texture = PaperTexture()
            audio.play()
            var lastActive = SystemClock.uptimeMillis()
            while (writer === current) {
                val now = SystemClock.uptimeMillis()
                val active = now < until
                if (active) lastActive = now
                if (now - lastActive > 800) synchronized(this) {
                    if (writer === current && now >= until) writer = null
                }
                if (writer !== current) break
                texture.render(pcm, if (active) gain else 0f, speed, pressure)
                var offset = 0
                while (offset < pcm.size && writer === current) {
                    val written = audio.write(pcm, offset, pcm.size-offset, AudioTrack.WRITE_BLOCKING)
                    check(written > 0) { "AudioTrack write failed ($written)" }
                    offset += written
                }
            }
        } catch (error: RuntimeException) {
            Log.w("PadFeedback","Paper audio unavailable",error)
            if (writer === current) onError()
        } finally {
            synchronized(this) { if (writer === current) writer = null }
            track?.release()
        }
    }
}
