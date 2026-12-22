package local.learnharness.pad

import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.hardware.input.InputManager
import android.os.*
import android.provider.Settings
import android.util.Log
import android.view.InputDevice
import androidx.compose.runtime.*
import kotlin.math.roundToInt

internal class PenFeedback(private val context: Context, private val prefs: SharedPreferences) :
    InputManager.InputDeviceListener {
    private val manager = context.getSystemService(InputManager::class.java)
    private val main = Handler(Looper.getMainLooper())
    private val motion = PenMotion()
    private val audio = PaperAudio { main.post {
        sound(false)
        message = "摩擦声播放失败，请检查音频输出后重试"
    } }
    private var motor: Vibrator? = null
    private var amplitude = false
    private var systemTouch = true
    private var nextTick = 0L
    private var drawing = false
    var soundOn by mutableStateOf(prefs.getBoolean("paperAudio",false))
        private set
    var volume by mutableFloatStateOf(prefs.getFloat("paperVolume",.35f))
        private set
    var hapticsOn by mutableStateOf(prefs.getBoolean("penHaptic",true))
        private set
    var strength by mutableFloatStateOf(prefs.getFloat("penStrength",.45f))
        private set
    var available by mutableStateOf(false)
        private set
    var status by mutableStateOf("正在检测手写笔")
        private set
    var message by mutableStateOf("")
        private set
    private val settings = Intent("com.android.settings.MANUFACTURER_APPLICATION_SETTING_TOUCH_FEEDBACK")
        .setPackage("com.oplus.ipemanager")
    val hasSettings = settings.resolveActivity(context.packageManager) != null

    fun openSettings() {
        runCatching { context.startActivity(settings) }.onFailure {
            message = "请在系统设置中打开手写笔触感反馈"
        }
    }

    fun resume() {
        manager.registerInputDeviceListener(this,main)
        refresh()
    }
    fun pause() {
        manager.unregisterInputDeviceListener(this)
        drawing = false
        main.removeCallbacks(demo)
        audio.close()
        motor = null
    }
    override fun onInputDeviceAdded(deviceId: Int) = refresh()
    override fun onInputDeviceRemoved(deviceId: Int) = refresh()
    override fun onInputDeviceChanged(deviceId: Int) = refresh()

    @Suppress("DEPRECATION")
    private fun deviceMotor(device: InputDevice): Vibrator? {
        // Only the external pen's own motor. Never fall back to the tablet vibrator.
        if (!device.isExternal) return null
        return if (Build.VERSION.SDK_INT >= 31) {
            val motors = device.vibratorManager
            val id = motors.vibratorIds.firstOrNull() ?: return null
            motors.getVibrator(id)
        } else device.vibrator.takeIf { it.hasVibrator() }
    }

    fun refresh() {
        message = ""
        val penName = Regex("""(?i)\b(pencil|stylus|stylo|pen)\b|手写笔""")
        val pens = manager.inputDeviceIds.map { manager.getInputDevice(it) }.filterNotNull()
            .filter { !it.isVirtual && (it.supportsSource(InputDevice.SOURCE_STYLUS) ||
                it.supportsSource(InputDevice.SOURCE_BLUETOOTH_STYLUS) || penName.containsMatchIn(it.name)) }
        val external = pens.filter { it.isExternal }
        val match = external.firstNotNullOfOrNull { pen ->
            runCatching { deviceMotor(pen) }.getOrNull()?.let { pen to it }
        }
        motor = match?.second
        amplitude = motor?.hasAmplitudeControl() == true
        systemTouch = Settings.System.getInt(context.contentResolver,Settings.System.HAPTIC_FEEDBACK_ENABLED,1) != 0
        val name = (match?.first ?: external.firstOrNull())?.name
            ?.removeSuffix(" Mouse")?.removeSuffix(" Keyboard")
        available = motor != null && systemTouch
        status = when {
            motor != null && !systemTouch -> "系统触感反馈已关闭"
            motor != null -> "$name · 可试振"
            name != null -> "$name 已连接，Android 未提供笔身振动接口"
            else -> "未检测到可单独控制振动的手写笔"
        }
        Log.i("PadFeedback","Pen inputs=${pens.size}, external=${external.size}, motor=${motor != null}, systemTouch=$systemTouch, settings=$hasSettings")
    }

    fun sound(enabled: Boolean) {
        message = ""
        soundOn = enabled
        if (!enabled) {
            main.removeCallbacks(demo)
            audio.close()
        }
        prefs.edit().putBoolean("paperAudio",enabled).apply()
    }
    fun haptics(enabled: Boolean) {
        hapticsOn = enabled
        prefs.edit().putBoolean("penHaptic",enabled).apply()
    }
    fun volume(value: Float) {
        volume = value
        prefs.edit().putFloat("paperVolume",value).apply()
    }
    fun strength(value: Float) {
        strength = value
        prefs.edit().putFloat("penStrength",value).apply()
    }
    // Preview three strokes through the same pressure and speed response as real ink.
    private var demoStart = 0L
    private val demo = object : Runnable {
        override fun run() {
            val elapsed = SystemClock.uptimeMillis() - demoStart
            if (elapsed >= 1100 || !soundOn || drawing) return
            val part = (elapsed / 370).toInt()
            val t = (elapsed % 370) / 290f
            if (t < 1f) {
                val arc = 4f * t * (1f - t)
                val speed = (.18f + part * .28f) * arc
                val pressure = (.24f + part * .31f) * arc
                audio.play(volume * frictionLevel(speed,pressure),speed,pressure)
            } else audio.quiet()
            main.postDelayed(this,12)
        }
    }
    fun listen() {
        main.removeCallbacks(demo)
        demoStart = SystemClock.uptimeMillis()
        demo.run()
    }
    fun test() = pulse(1f,40)

    private fun pulse(force: Float, duration: Long = 11) {
        val target = motor ?: return
        if (!available || !hapticsOn || strength <= 0f || force <= 0f) return
        val level = force * strength
        val power = if (amplitude) (level*225).roundToInt().coerceIn(1,255) else VibrationEffect.DEFAULT_AMPLITUDE
        val millis = if (amplitude) duration else (duration*(.35f+.65f*level)).toLong().coerceAtLeast(2L)
        try {
            target.vibrate(VibrationEffect.createOneShot(millis,power))
        } catch (error: RuntimeException) {
            available = false
            motor = null
            status = "振动请求失败，请重新检测手写笔"
            Log.w("PadFeedback","Pen vibration unavailable",error)
        }
    }

    fun begin(x: Float, y: Float, ms: Long) {
        drawing = soundOn || (available && hapticsOn)
        if (!drawing) return
        if (soundOn) {
            main.removeCallbacks(demo)
            audio.prepare()
        }
        motion.reset(x,y,ms)
        nextTick = ms
    }

    fun move(x: Float, y: Float, ms: Long, pressure: Float) {
        if (!drawing) return
        val level = motion.update(x,y,ms,pressure)
        if (level == 0f) return
        if (soundOn) audio.play(level*volume,motion.speed,pressure)
        if (available && hapticsOn && ms >= nextTick) {
            pulse(level)
            nextTick = ms + 65 - (motion.speed*37).toLong()
        }
    }
    fun erase() = pulse(.68f,18)
    fun snap() = pulse(.85f,15)
    fun end() {
        drawing = false
        audio.quiet()
    }
}
