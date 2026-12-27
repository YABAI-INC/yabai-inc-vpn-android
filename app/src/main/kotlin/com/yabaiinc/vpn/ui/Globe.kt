package com.yabaiinc.vpn.ui

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Paint
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import org.json.JSONObject
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin

enum class Mood { IDLE, BUSY, DONE, PROBLEM }

private const val TURN = 9f // Degrees a second, while no country is chosen.
private const val STEP = 5 // Degrees between two lines of dots.
private fun radians(degrees: Float) = (degrees * PI / 180).toFloat()

/** Dots, and the middle of each country. */
private class World(context: Context) {
    val places: Map<String, Pair<Float, Float>>
    val land: BooleanArray
    val dots: FloatArray // Four numbers each: sine and cosine of the longitude and of the latitude.

    init {
        val data = JSONObject(context.assets.open("world.json").bufferedReader().use { it.readText() })
        val rows = data.getJSONArray("land").let { rows -> List(rows.length(), rows::getString) }
        val dots = ArrayList<Float>()
        val land = ArrayList<Boolean>()
        for (south in STEP / 2 until 180 step STEP) {
            val latitude = radians(90f - south)
            val around = maxOf(1, (cos(latitude) * 360 / STEP).roundToInt()) // As far apart near the poles.
            val row = rows[south * rows.size / 180]
            repeat(around) { number ->
                val east = (number + 0.5f) * 360 / around
                val longitude = radians(east - 180)
                dots += listOf(sin(longitude), cos(longitude), sin(latitude), cos(latitude))
                land += row[(east * row.length / 360).toInt()] == '#'
            }
        }
        this.dots = dots.toFloatArray()
        this.land = land.toBooleanArray()
        val found = data.getJSONObject("places")
        places = found.keys().asSequence().associateWith { found.getJSONArray(it).run { getDouble(0).toFloat() to getDouble(1).toFloat() } }
    }
}

/** Where the globe has turned to. There is one, which both screens show. */
class GlobeState {
    private var world by mutableStateOf<World?>(null)
    private var place = ""
    private var mood = Mood.IDLE
    private var east = 20f
    private var north = 18f
    private var moment = 0f // Seconds.
    private var frame by mutableIntStateOf(0) // Read only while drawing, so that nothing else is done again.
    private val near = FloatArray(4000)
    private val far = FloatArray(4000)
    private val sea = FloatArray(4000)
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { strokeCap = Paint.Cap.SQUARE }

    /** Runs for as long as the globe is on the screen. */
    suspend fun live(context: Context, place: String, mood: Mood) {
        this.place = place
        this.mood = mood
        val world = world ?: withContext(Dispatchers.Default) { World(context) }.also { world = it }
        if (!ValueAnimator.areAnimatorsEnabled()) { // The user wants no animations.
            arrive(world, 1f)
            frame++
            return
        }
        var last = 0L
        while (true) {
            val far = withFrameNanos { now ->
                val passed = if (last == 0L) 0f else min(0.1f, (now - last) / 1e9f)
                last = now
                moment += passed
                val before = east to north
                if (place in world.places) arrive(world, min(1f, passed * 4)) else {
                    east = (east + passed * TURN * (if (mood == Mood.BUSY) 5 else 1)) % 360
                    north += (18 - north) * min(1f, passed * 4)
                }
                frame++
                abs(before.first - east) + abs(before.second - north) > 0.05f
            }
            if (!far && mood != Mood.BUSY) delay(24) // Slow movements need fewer pictures, and less power.
        }
    }

    /** Turn a part of the way to the country, the shorter way round. */
    private fun arrive(world: World, share: Float) {
        val (toEast, toNorth) = world.places[place] ?: (east to 18f)
        east += ((toEast - east + 540).mod(360f) - 180) * share
        north += (toNorth.coerceIn(-50f, 50f) - north) * share
    }

    fun draw(scope: DrawScope, colors: Colors) = with(scope) {
        frame
        val world = world
        val middle = size.minDimension / 2
        val unit = 1.dp.toPx()
        val radius = middle - 8 * unit
        val shade = when (mood) { Mood.DONE -> DARK.good; Mood.PROBLEM -> DARK.bad; else -> YELLOW }
        drawCircle(NIGHT, radius)
        val out = radius - 5 * unit
        if (world != null) {
            drawDots(world, middle, out)
            if (place in world.places) drawPlace(world, middle, out, shade)
        }
        val corner = Offset(3 * unit, 3 * unit)
        val ring = Size(size.width - 6 * unit, size.height - 6 * unit)
        drawArc(colors.edge, 0f, 360f, false, corner, ring, style = Stroke(1.5f * unit))
        when (mood) {
            Mood.IDLE -> {}
            Mood.BUSY -> for (start in listOf(0f, 180f)) {
                drawArc(colors.progress, moment * 200 % 360 + start, 70f, false, corner, ring, style = Stroke(3 * unit))
            }
            else -> drawArc(if (mood == Mood.DONE) colors.good else colors.bad, 0f, 360f, false, corner, ring, style = Stroke(3 * unit))
        }
    }

    private fun DrawScope.drawDots(world: World, middle: Float, out: Float) {
        val se = sin(radians(east)); val ce = cos(radians(east))
        val sn = sin(radians(north)); val cn = cos(radians(north))
        var nears = 0; var fars = 0; var seas = 0
        for (number in world.land.indices) {
            val sinLong = world.dots[number * 4]; val cosLong = world.dots[number * 4 + 1]
            val sinLat = world.dots[number * 4 + 2]; val cosLat = world.dots[number * 4 + 3]
            val forward = cosLat * (cosLong * ce + sinLong * se)
            val depth = sinLat * sn + forward * cn
            if (depth <= 0.08f) continue
            val x = middle + out * cosLat * (sinLong * ce - cosLong * se)
            val y = middle - out * (sinLat * cn - forward * sn)
            if (!world.land[number]) { sea[seas++] = x; sea[seas++] = y }
            else if (depth > 0.45f) { near[nears++] = x; near[nears++] = y }
            else { far[fars++] = x; far[fars++] = y }
        }
        val wide = size.minDimension / 48 // As coarse as the app's icon.
        drawIntoCanvas { canvas ->
            fun points(spots: FloatArray, count: Int, color: Color, size: Float) {
                paint.color = color.toArgb()
                paint.strokeWidth = size
                canvas.nativeCanvas.drawPoints(spots, 0, count, paint)
            }
            points(sea, seas, Color(0xFF39414F), wide * 0.5f)
            points(far, fars, Color(0xFF96772A), wide)
            points(near, nears, YELLOW, wide)
        }
    }

    private fun DrawScope.drawPlace(world: World, middle: Float, out: Float, shade: Color) {
        val (placeEast, placeNorth) = world.places.getValue(place)
        val apart = radians(placeEast - east); val up = radians(north); val lat = radians(placeNorth)
        if (sin(lat) * sin(up) + cos(lat) * cos(apart) * cos(up) < 0.1f) return // Still on the other side.
        val spot = Offset(middle + out * cos(lat) * sin(apart), middle - out * (sin(lat) * cos(up) - cos(lat) * cos(apart) * sin(up)))
        val dot = size.minDimension / 30
        val wave = moment * (if (mood == Mood.BUSY) 1.4f else 0.6f) % 1
        drawCircle(shade.copy(alpha = 1 - wave), dot * (1 + wave * 3), spot, style = Stroke(1.5.dp.toPx()))
        drawCircle(if (mood == Mood.IDLE || mood == Mood.BUSY) Color.White else shade, dot, spot)
        drawCircle(NIGHT, dot, spot, style = Stroke(1.5.dp.toPx()))
    }
}

/** Turns to the chosen country, and shows how things are going. The texts beside it say the same. */
@Composable
fun Globe(state: GlobeState, modifier: Modifier = Modifier) {
    val colors = LocalColors.current
    Canvas(modifier.aspectRatio(1f)) { state.draw(this, colors) }
}

@Composable
fun GlobeLife(state: GlobeState, context: Context, place: String, mood: Mood) = LaunchedEffect(state, place, mood) { state.live(context, place, mood) }
