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
        val grain: Int = 0                                               // 0..255 alpha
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

    /** Looks at the scene's brightness, warmth and color and picks a film look for it. */
    fun pickAuto(bmp: Bitmap): Look {
        val sw = 48
        val sh = max(1, bmp.height * sw / max(1, bmp.width))
        val small = Bitmap.createScaledBitmap(bmp, sw, sh, true)
        var rs = 0L
        var gs = 0L
        var bs = 0L
        var sat = 0f
        for (y in 0 until sh) {
            for (x in 0 until sw) {
                val p = small.getPixel(x, y)
                val r = (p shr 16) and 0xFF
                val g = (p shr 8) and 0xFF
                val b = p and 0xFF
                rs += r; gs += g; bs += b
                val mx = max(r, max(g, b))
                val mn = minOf(r, minOf(g, b))
                if (mx > 0) sat += (mx - mn).toFloat() / mx
            }
        }
        val n = (sw * sh).toFloat()
        val r = rs / n
        val g = gs / n
        val b = bs / n
        val lum = (r + g + b) / 3f
        val avgSat = sat / n
        return when {
            lum < 75f -> byName("CINE 800T")
            r - b > 18f -> byName("KODAK GOLD")
            avgSat < 0.20f -> byName("PORTRA 400")
            lum > 150f -> byName("PORTRA 400")
            else -> byName("KODAK GOLD")
        }
    }

    /** The color part of a look (used for both the live preview and the saved photo). */
    fun colorMatrix(look: Look): ColorMatrix {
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
                intArrayOf(Color.TRANSPARENT, Color.argb((255 * look.vignette).toInt(), 0, 0, 0)),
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
            gp.alpha = look.grain
            canvas.drawRect(0f, 0f, w.toFloat(), h.toFloat(), gp)
        }
        return out
    }
}
