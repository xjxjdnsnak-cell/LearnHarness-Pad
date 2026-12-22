package local.learnharness.pad

import kotlin.math.*

internal fun frictionLevel(speed: Float, pressure: Float) =
    sqrt(speed) * (.22f + .78f * sqrt(pressure.coerceIn(0f,1f)))

/** Screen dp per millisecond. Zooming the paper must not change the sound. */
internal class PenMotion {
    private var x = 0f
    private var y = 0f
    private var time = 0L
    var speed = 0f
        private set

    fun reset(px: Float, py: Float, ms: Long) {
        x = px
        y = py
        time = ms
        speed = 0f
    }

    fun update(px: Float, py: Float, ms: Long, pressure: Float): Float {
        val dt = ms - time
        if (dt <= 0) return 0f
        val distance = hypot(px-x, py-y)
        reset(px,py,ms)
        if (dt > 100 || distance < .075f || pressure <= 0f) return 0f
        speed = (distance / dt / 1.25f).coerceAtMost(1f)
        return frictionLevel(speed,pressure)
    }
}

/** A moving nib excites the page, the pencil body and a brighter tip at different frequencies.
 * Crossings of unevenly spaced fibres follow travel, not the tablet's touch sample rate.
 * The audio thread renders 48 kHz mono, with no allocations in the sample loop. */
internal class PaperTexture {
    private var seed = 15731
    private var gap = 0f
    private var bite = 0f
    private var grain = 0f
    private var level = 0f
    private var travel = 0f
    private var grit = 0f
    private var patch = 0f
    private var nib = 0f
    private val paper = Band(.102f,.64f)
    private val wood = Band(.231f,.51f)
    private val tip = Band(.492f,.72f)

    // Damped band-pass resonator. Broad peaks avoid pitched whistles.
    private class Band(val frequency: Float, val damping: Float) {
        private var low = 0f
        private var band = 0f
        fun excite(input: Float): Float {
            low += frequency * band
            band += frequency * (input - low - damping * band)
            return band
        }
    }

    private fun random(): Float {
        seed = 1664525 * seed + 1013904223
        return seed * (1f / 2147483648f)
    }

    fun render(out: ShortArray, gain: Float, speed: Float, pressure: Float = .5f) {
        val target = gain.coerceIn(0f,1f)
        val velocity = speed.coerceIn(0f,1f)
        val force = pressure.coerceIn(0f,1f)
        for (i in out.indices) {
            travel += .004f * (velocity - travel)
            grit += .004f * (force - grit)
            level += .009f * (target - level)
            if (target == 0f && level < .00001f) {
                out[i] = 0
                continue
            }
            // Individual short catches become a continuous scrape with increasing speed.
            gap -= .0009f + .026f * travel
            if (gap <= 0f) {
                gap += .16f + 1.65f * abs(random())
                val hardness = abs(random())
                bite += (.09f + .94f * hardness * hardness) * (.8f + .6f * grit)
                patch += .13f * (random() - patch)
            }
            bite *= .989f - .005f * travel
            grain += .09f * (bite - grain)
            val white = random()
            val rough = (.13f + .09f * travel + grain) * (1f + patch)
            nib += (.24f + .28f * travel) * (white * rough - nib)
            val scrape = paper.excite(nib) * (.9f + .65f * grit) +
                wood.excite(nib) * (1.1f - .28f * travel) +
                tip.excite(nib) * (.38f + .52f * travel + .25f * grit)
            val sample = scrape * level * 1.55f
            out[i] = (30000f * sample / (1f + abs(sample))).toInt().toShort()
        }
    }
}
