package io.github.yuroyami.kitepdf.compose

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PixelMap
import androidx.compose.ui.graphics.toComposeImageBitmap
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.input.pointer.PointerButtons
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.PointerType
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import io.github.yuroyami.kitepdf.PdfDocument
import io.github.yuroyami.kitepdf.writer.ContentStreamBuilder
import io.github.yuroyami.kitepdf.writer.PdfBuilder

/** A PDF with a page of each size of [sizes], in points, whose content [draw] writes. */
internal fun sizedPdf(vararg sizes: Pair<Int, Int>, draw: ContentStreamBuilder.(page: Int) -> Unit = {}): PdfDocument {
    val builder = PdfBuilder()
    sizes.forEachIndexed { index, (width, height) -> builder.page(width.toDouble(), height.toDouble()) { draw(index) } }
    return PdfDocument.open(builder.build())
}

/** A PDF of [count] pages of [width] by [height] points. */
internal fun evenPdf(count: Int, width: Int, height: Int, draw: ContentStreamBuilder.(page: Int) -> Unit = {}): PdfDocument =
    sizedPdf(*Array(count) { width to height }, draw = draw)

/** The bytes of a PDF whose objects 1, 2 and so on have [bodies]; object 1 is the catalog. */
internal fun pdfOf(bodies: List<String>): ByteArray {
    val data = StringBuilder("%PDF-1.7\n")
    val offsets = ArrayList<Int>()
    for ((index, body) in bodies.withIndex()) {
        offsets += data.length
        data.append("${index + 1} 0 obj\n$body\nendobj\n")
    }
    val xref = data.length
    data.append("xref\n0 ${bodies.size + 1}\n0000000000 65535 f \n")
    for (offset in offsets) data.append("${offset.toString().padStart(10, '0')} 00000 n \n")
    data.append("trailer\n<< /Size ${bodies.size + 1} /Root 1 0 R >>\nstartxref\n$xref\n%%EOF\n")
    return data.toString().encodeToByteArray()
}

/** Paints the whole of a page of [width] by [height] points in one colour. */
internal fun ContentStreamBuilder.flood(color: Color, width: Int, height: Int) {
    setFillRgb(color.red.toDouble(), color.green.toDouble(), color.blue.toDouble())
    rectangle(0.0, 0.0, width.toDouble(), height.toDouble())
    fill()
}

/** One scene with its driver and a clock for the pointer events, which a finger and a wheel share. */
internal class ViewerScene(val scene: EdtImageComposeScene, val driver: SceneTestDriver, val state: KiteDocViewState) {
    private var clock = 1_000L

    /**
     * A drag from [from] to [to] in [steps] moves, 30 ms apart, that ends with the pointer held
     * still, so it carries no fling. It renders a frame after each move.
     */
    fun drag(from: Offset, to: Offset, steps: Int = 20, type: PointerType = PointerType.Touch) {
        clock += 1_000
        val held = if (type == PointerType.Mouse) PointerButtons(isPrimaryPressed = true) else null
        scene.sendPointerEvent(PointerEventType.Press, from, timeMillis = clock, type = type, buttons = held)
        driver.pumpFrames(1)
        for (step in 1..steps) {
            clock += 30
            scene.sendPointerEvent(PointerEventType.Move, from + (to - from) * (step.toFloat() / steps), timeMillis = clock, type = type, buttons = held)
            driver.pumpFrames(1)
        }
        clock += 500
        scene.sendPointerEvent(PointerEventType.Move, to, timeMillis = clock, type = type, buttons = held)
        scene.sendPointerEvent(PointerEventType.Release, to, timeMillis = clock + 10, type = type, buttons = if (held != null) PointerButtons() else null)
        driver.pumpFrames(2)
    }

    /** One wheel event at [at], a second after the last one, so it is a gesture of its own. */
    fun notch(delta: Offset, at: Offset) {
        clock += 1_000
        scene.sendPointerEvent(PointerEventType.Scroll, at, scrollDelta = delta, timeMillis = clock, type = PointerType.Mouse)
    }

    /** One flick of a trackpad at [at]: [parts] wheel events 16 ms apart that slow down, [total] in all. */
    fun flick(total: Offset, at: Offset, parts: Int = 40) {
        clock += 1_000
        val sum = parts * (parts + 1) / 2f
        for (part in parts downTo 1) {
            clock += 16
            scene.sendPointerEvent(PointerEventType.Scroll, at, scrollDelta = total * (part / sum), timeMillis = clock, type = PointerType.Mouse)
            driver.pumpFrames(1)
        }
    }

    /** A click of the mouse at [at], or a tap of a finger. */
    fun click(at: Offset, type: PointerType = PointerType.Mouse) {
        clock += 1_000
        val mouse = type == PointerType.Mouse
        scene.sendPointerEvent(PointerEventType.Press, at, timeMillis = clock, type = type, buttons = if (mouse) PointerButtons(isPrimaryPressed = true) else null)
        scene.sendPointerEvent(PointerEventType.Release, at, timeMillis = clock + 20, type = type, buttons = if (mouse) PointerButtons() else null)
    }

    fun pixels(frames: Int = 0): PixelMap = driver.pumpFrames(frames).toComposeImageBitmap().toPixelMap()

    /** Where the page in [slot] shows in the view, at the present zoom and pan. */
    fun placeOf(slot: Int): androidx.compose.ui.geometry.Rect = onTestUiThread {
        val page = state.pageAt(slot)!!
        state.displayRectToViewport(slot, io.github.yuroyami.kitepdf.core.KiteRectangle(0.0, 0.0, page.displayWidth, page.displayHeight))
            ?: throw AssertionError("page $slot has no place in the view")
    }
}

/** Shows [state] in a view of [width] by [height] px at density 1, and runs [block] once a page has a place. */
internal fun viewerScene(
    state: KiteDocViewState,
    width: Int,
    height: Int,
    layout: KiteDocLayout = KiteDocLayout.Default,
    zoomSpec: KiteZoomSpec = KiteZoomSpec(),
    userScrollEnabled: Boolean = true,
    direction: LayoutDirection = LayoutDirection.Ltr,
    block: ViewerScene.() -> Unit,
) = viewerSceneOf(state, width, height, direction, content = {
    KiteDocView(state = state, modifier = Modifier.fillMaxSize(), layout = layout, zoomSpec = zoomSpec, userScrollEnabled = userScrollEnabled)
}, block = block)

/** Runs [block] on a scene of [content], which shows [state], once a page of it has a place. */
internal fun viewerSceneOf(
    state: KiteDocViewState,
    width: Int,
    height: Int,
    direction: LayoutDirection = LayoutDirection.Ltr,
    content: @Composable () -> Unit,
    block: ViewerScene.() -> Unit,
) {
    // These scenes take gestures. Under the default dispatcher a gesture whose timeout ended on the timer thread
    // raced the next pointer event, which failed now and then with "Already resumed".
    EdtImageComposeScene(width = width, height = height, density = Density(1f), coroutineContext = TestUiDispatcher) {
        CompositionLocalProvider(LocalLayoutDirection provides direction) { content() }
    }.use { scene ->
        val driver = SceneTestDriver(scene)
        driver.pumpUntilState { state.pageGeometry.isNotEmpty() }
        driver.pumpFrames(3)
        ViewerScene(scene, driver, state).block()
    }
}
