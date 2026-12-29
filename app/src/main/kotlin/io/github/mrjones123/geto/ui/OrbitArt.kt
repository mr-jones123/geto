package io.github.mrjones123.geto.ui

import android.animation.ValueAnimator
import android.graphics.Bitmap
import androidx.compose.foundation.Canvas
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlin.math.*

private const val Width = 200
private const val Height = 138
private val bayer = intArrayOf(0, 8, 2, 10, 12, 4, 14, 6, 3, 11, 1, 9, 15, 7, 13, 5)

// Fixed Bayer thresholds keep the pixel grid still as the light moves.
private fun planet(phase: Double): Bitmap {
    val drift = sin(phase)
    val pixels = IntArray(Width * Height)
    for (y in 0 until Height) for (x in 0 until Width) {
        val u = (x - Width / 2) / 51.0
        val v = (y - Height / 2) / 51.0
        val r = u * u + v * v
        val a = u * .94 - v * .34
        val b = v * .94 + u * .34
        val ring = sqrt(a * a + 16 * b * b)
        val light = when {
            (r >= 1 || b > 0) && ring in 1.16..1.84 -> {
                val band = when { ring < 1.47 -> .74; ring < 1.55 -> 0.0; else -> .36 }
                band * (1 + .16 * sin(phase * 2 + a * 3))
            }
            r < 1 -> {
                val z = sqrt(1 - r)
                .05 + .95 * max(0.0, -(.55 + .085 * drift) * u - .67 * v + .45 * z) + .32 * (1 - z).pow(5)
            }
            r > 1.6 && sin(x * 73 + y * 9.23) * cos(y * 2.45 + x * 5.74) > .989 ->
                .68 + .28 * sin(phase * 3 + x)
            else -> 0.0
        }
        if (light * 16 > bayer[y % 4 * 4 + x % 4] + .5) pixels[y * Width + x] = -1
    }
    return Bitmap.createBitmap(pixels, Width, Height, Bitmap.Config.ARGB_8888)
}

@Composable
internal fun OrbitArt(modifier: Modifier) {
    val focused = LocalWindowInfo.current.isWindowFocused
    val image = produceState<androidx.compose.ui.graphics.ImageBitmap?>(null, focused) {
        var frame = 0
        do {
            value = withContext(Dispatchers.Default) { planet(frame * PI / 45).asImageBitmap() }
            if (!focused || !ValueAnimator.areAnimatorsEnabled()) break
            delay(200)
            frame = (frame + 1) % 90
        } while (true)
    }
    Canvas(modifier) {
        val bitmap = image.value ?: return@Canvas
        val scale = min(size.width / Width, size.height / Height)
        val w = (Width * scale).roundToInt()
        val h = (Height * scale).roundToInt()
        drawImage(bitmap, dstOffset = IntOffset(((size.width - w) / 2).toInt(), ((size.height - h) / 2).toInt()),
            dstSize = IntSize(w, h), filterQuality = FilterQuality.None)
    }
}

enum class Mark { Folder, Settings, Chip, File, Search, Terminal, Diagonal, Send, Down, Menu, Plus, Trash, Back }

@Composable
internal fun Glyph(mark: Mark, modifier: Modifier, color: Color = Color.White) {
    Canvas(modifier) {
        val unit = size.minDimension / 24
        fun point(x: Int, y: Int) = Offset(x * unit, y * unit)
        fun line(x: Int, y: Int, u: Int, v: Int) = drawLine(color, point(x,y), point(u,v), 1.6f * unit, StrokeCap.Round)
        fun box(x: Int, y: Int, w: Int, h: Int) = drawRect(color, point(x,y),
            androidx.compose.ui.geometry.Size(w * unit, h * unit), style = Stroke(1.6f * unit))
        when (mark) {
            Mark.Folder -> {
                line(2,5,10,5); line(10,5,13,8); line(13,8,22,8); line(22,8,22,20); line(22,20,2,20); line(2,20,2,5)
            }
            Mark.Settings -> {
                line(2,7,8,7); box(8,4,4,6); line(12,7,22,7)
                line(2,17,13,17); box(13,14,4,6); line(17,17,22,17)
            }
            Mark.Chip -> {
                box(5,5,14,14); box(9,9,6,6)
                for (p in listOf(9,15)) { line(p,2,p,5); line(p,19,p,22); line(2,p,5,p); line(19,p,22,p) }
            }
            Mark.File -> { box(5,2,14,20); line(8,9,16,9); line(8,13,14,13) }
            Mark.Search -> { drawCircle(color, 7 * unit, point(10,10), style = Stroke(1.6f * unit)); line(15,15,21,21) }
            Mark.Terminal -> { line(4,6,10,12); line(10,12,4,18); line(13,18,20,18) }
            Mark.Diagonal -> { line(5,19,19,5); line(6,5,19,5); line(19,5,19,18) }
            Mark.Send -> { line(12,4,12,20); line(5,11,12,4); line(12,4,19,11) }
            Mark.Down -> { line(6,9,12,15); line(12,15,18,9) }
            Mark.Menu -> { line(4,7,20,7); line(4,12,20,12); line(4,17,15,17) }
            Mark.Plus -> { line(12,5,12,19); line(5,12,19,12) }
            Mark.Trash -> {
                line(4,7,20,7); line(9,4,15,4); box(6,7,12,14)
                line(10,11,10,17); line(14,11,14,17)
            }
            Mark.Back -> { line(19,12,5,12); line(11,6,5,12); line(5,12,11,18) }
        }
    }
}
