package com.framed.autocam

import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.Shader
import kotlin.math.hypot
import kotlin.math.max
import kotlin.random.Random

/** Simple film-style looks: color matrix + vignette + grain. All on-device. */
object FilmLook {

    data class Look(
        val name: String,
        val saturation: Float = 1f,
        val contrast: Float = 1f,
        val r: Float = 1f, val g: Float = 1f, val b: Float = 1f,       // channel gains
        val rOff: Float = 0f, val gOff: Float = 0f, val bOff: Float = 0f, // offsets (0..255 scale)
        val vignette: Float = 0f,                                        // 0..1
        val grain: Int = 0,                                              // 0..255 alpha
        val strength: Float = 1f                                         // 0..1 blend toward the look
    )

    val ALL = listOf(
        Look("AUTO"),
        Look("NATURAL"),
        Look("KODAK GOLD", saturation = 1.15f, contrast = 1.06f, r = 1.08f, g = 1.02f, b = 0.90f,
            rOff = 8f, gOff = 4f, bOff = -6f, vignette = 0.25f, grain = 22),
        Look("PORTRA 400", saturation = 0.95f, contrast = 0.96f, r = 1.03f, g = 1.01f, b = 0.98f,
            rOff = 12f, gOff = 9f, bOff = 7f, vignette = 0.15f, grain = 16),
        Look("CINE 800T", saturation = 1.10f, contrast = 1.12f, r = 1.04f, g = 1.00f, b = 1.08f,
            rOff = -4f, gOff = 0f, bOff = 6f, vignette = 0.35f, grain = 26),
        Look("FADED", saturation = 0.80f, contrast = 0.88f, rOff = 22f, gOff = 22f, bOff = 22f,
            vignette = 0.20f, grain = 18),
        Look("B&W TRI-X", saturation = 0f, contrast = 1.25f, vignette = 0.30f, grain = 34)
    )

    private val noiseTile: Bitmap by lazy {
        val size = 256
        val px = IntArray(size * size) {
            val v = Random.nextInt(256)
            Color.rgb(v, v, v)
        }
        Bitmap.createBitmap(px, size, size, Bitmap.Config.ARGB_8888)
    }

    fun byName(name: String): Look = ALL.first { it.name == name }

    /** What the analyzer measured in the captured frame. */
    data class Scene(
        val lum: Float,        // mean brightness 0..255
        val range: Float,      // p95 - p5 brightness (flat vs contrasty)
        val sat: Float,        // mean saturation 0..1
        val warmth: Float,     // mean (R - B); positive = warm cast already in the scene
        val greenShare: Float  // share of clearly green pixels (foliage)
    )

    fun analyze(bmp: Bitmap): Scene {
        val sw = 64
        val sh = max(1, bmp.height * sw / max(1, bmp.width))
        val small = Bitmap.createScaledBitmap(bmp, sw, sh, true)
        val hist = IntArray(256)
        var rs = 0L; var bs = 0L; var ls = 0L
        var sat = 0f
        var green = 0
        for (y in 0 until sh) {
            for (x in 0 until sw) {
                val p = small.getPixel(x, y)
                val r = (p shr 16) and 0xFF
                val g = (p shr 8) and 0xFF
                val b = p and 0xFF
                val l = (r * 299 + g * 587 + b * 114) / 1000
                hist[l]++
                ls += l; rs += r; bs += b
                val mx = max(r, max(g, b))
                val mn = minOf(r, minOf(g, b))
                if (mx > 0) sat += (mx - mn).toFloat() / mx
                if (g > r + 8 && g > b + 8) green++
            }
        }
        val n = (sw * sh).toFloat()
        fun pct(q: Float): Int {
            val target = (n * q).toInt()
            var acc = 0
            for (i in 0..255) { acc += hist[i]; if (acc >= target) return i }
            return 255
        }
        return Scene(
            lum = ls / n,
            range = (pct(0.95f) - pct(0.05f)).toFloat(),
            sat = sat / n,
            warmth = (rs - bs) / n,
            greenShare = green / n
        )
    }

    /**
     * Picks the look that fits THIS scene and how strongly to apply it.
     * The idea: a look should fix what the scene lacks, never pile onto what it already has.
     * (A sunset is already warm, so it must not get a golden film cast on top.)
     */
    fun pickAuto(bmp: Bitmap): Look {
        val s = analyze(bmp)
        return when {
            // night / very dark: cool, contrasty cine stock; keep it gentle so noise isn't boosted
            s.lum < 60f -> byName("CINE 800T").copy(strength = 0.75f)
            // already warm (sunset, golden hour, tungsten): do NOT add more warmth
            s.warmth > 22f -> byName("PORTRA 400").copy(strength = 0.55f)
            // cool / blue-hour / open shade: add a little warmth back
            s.warmth < -8f -> byName("KODAK GOLD").copy(strength = 0.55f)
            // flat, low-color light (overcast, fog): bring some life in
            s.sat < 0.17f || s.range < 95f -> byName("KODAK GOLD").copy(strength = 0.45f)
            // bright high-key scene: soft, pastel stock
            s.lum > 155f -> byName("PORTRA 400").copy(strength = 0.8f)
            // lots of foliage: keep greens natural, soft contrast
            s.greenShare > 0.35f -> byName("PORTRA 400").copy(strength = 0.7f)
            // balanced everyday light: very light touch
            else -> byName("PORTRA 400").copy(strength = 0.5f)
        }
    }

    /** The color part of a look (used for both the live preview and the saved photo). */
    fun colorMatrix(look: Look): ColorMatrix {
        val full = fullMatrix(look)
        val k = look.strength.coerceIn(0f, 1f)
        if (k >= 0.999f) return full
        val a = full.array
        val id = ColorMatrix().array
        return ColorMatrix(FloatArray(20) { i -> id[i] + (a[i] - id[i]) * k })
    }

    private fun fullMatrix(look: Look): ColorMatrix {
        val cm = ColorMatrix()
        cm.setSaturation(look.saturation)
        val c = look.contrast
        val t = 128f * (1f - c)
        cm.postConcat(
            ColorMatrix(
                floatArrayOf(
                    c * look.r, 0f, 0f, 0f, t + look.rOff,
                    0f, c * look.g, 0f, 0f, t + look.gOff,
                    0f, 0f, c * look.b, 0f, t + look.bOff,
                    0f, 0f, 0f, 1f, 0f
                )
            )
        )
        return cm
    }

    fun apply(src: Bitmap, look: Look): Bitmap {
        if (look.name == "NATURAL" || look.name == "AUTO") return src

        val w = src.width
        val h = src.height
        val out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(out)

        val cm = colorMatrix(look)
        val base = Paint(Paint.FILTER_BITMAP_FLAG)
        base.colorFilter = ColorMatrixColorFilter(cm)
        canvas.drawBitmap(src, 0f, 0f, base)

        if (look.vignette > 0f) {
            val radius = hypot(w.toFloat(), h.toFloat()) / 2f
            val vp = Paint()
            vp.shader = RadialGradient(
                w / 2f, h / 2f, radius,
                intArrayOf(Color.TRANSPARENT, Color.argb((255 * look.vignette * look.strength).toInt(), 0, 0, 0)),
                floatArrayOf(0.55f, 1f),
                Shader.TileMode.CLAMP
            )
            canvas.drawRect(0f, 0f, w.toFloat(), h.toFloat(), vp)
        }

        if (look.grain > 0) {
            val shader = BitmapShader(noiseTile, Shader.TileMode.REPEAT, Shader.TileMode.REPEAT)
            val m = Matrix()
            m.setScale(2f, 2f)
            shader.setLocalMatrix(m)
            val gp = Paint()
            gp.shader = shader
            gp.alpha = (look.grain * look.strength).toInt()
            canvas.drawRect(0f, 0f, w.toFloat(), h.toFloat(), gp)
        }
        return out
    }
}
