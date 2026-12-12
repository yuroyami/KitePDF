package io.github.yuroyami.kitepdf.devicetest

import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.github.yuroyami.kitepdf.epub.EpubDocument
import io.github.yuroyami.kitepdf.media.EpubMediaPlayer
import io.github.yuroyami.kiteplayer.KitePlayer
import io.github.yuroyami.kiteplayer.PlaybackStatus
import java.io.ByteArrayOutputStream
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.test.assertNotNull
import kotlin.test.fail
import kotlin.time.Duration.Companion.milliseconds
import org.junit.Rule
import org.junit.Test
import org.junit.rules.Timeout
import org.junit.runner.RunWith

/**
 * A media element of a book plays through kitepdf-media on the device's own player stack: FFmpeg
 * for the Android ABI and the device's audio output (#641). The host tests play to a silent output.
 */
@RunWith(AndroidJUnit4::class)
class MediaPlaybackDeviceTest {
    // A stuck test fails with the stack of the stuck thread, not by running into the CI job's time limit.
    @get:Rule
    val timeout: Timeout = Timeout.builder().withTimeout(120, TimeUnit.SECONDS).withLookingForStuckThread(true).build()

    @Test
    fun aVideoClipPlaysOutOfTheBook() =
        playsOutOfTheBook("""<video autoplay="autoplay" src="clip.mp4" width="64" height="48"></video>""", "clip.mp4")

    @Test
    fun anAudioClipPlaysOutOfTheBook() =
        playsOutOfTheBook("""<audio autoplay="autoplay" controls="controls" src="tone.mp3"></audio>""", "tone.mp3")

    /** Shows the element of [body] with [EpubMediaPlayer] and waits until its player has played half a second. */
    private fun playsOutOfTheBook(body: String, file: String) {
        val document = book(body, file)
        val media = document.pages.first().media.single()
        val created = AtomicReference<KitePlayer?>(null)
        ActivityScenario.launch(ComponentActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                activity.setContent {
                    // An autoplay element starts by itself, muted, as soon as it shows.
                    EpubMediaPlayer(
                        media = media,
                        document = document,
                        modifier = Modifier.size(160.dp, 120.dp),
                        newPlayer = { KitePlayer().also(created::set) },
                    )
                }
            }
            val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(30)
            while (true) {
                val player = created.get()
                val status = player?.state?.value?.status
                if (status == PlaybackStatus.Failed) fail("the player failed on $file: ${player.state.value}")
                val position = player?.progress?.value?.position
                if (status == PlaybackStatus.Playing && position != null && position >= 500.milliseconds) break
                if (System.nanoTime() > deadline) fail("$file did not play half a second in 30 s: status $status, position $position")
                Thread.sleep(50)
            }
            assertNotNull(created.get())
        }
    }

    /** A book of one chapter whose body is [body], with the test media file [file] beside it. */
    private fun book(body: String, file: String): EpubDocument {
        val bytes = InstrumentationRegistry.getInstrumentation().context.assets.open("media/$file").use { it.readBytes() }
        val type = if (file.endsWith(".mp4")) "video/mp4" else "audio/mpeg"
        val container = """<?xml version="1.0"?><container version="1.0" xmlns="urn:oasis:names:tc:opendocument:xmlns:container">""" +
            """<rootfiles><rootfile full-path="OEBPS/content.opf" media-type="application/oebps-package+xml"/></rootfiles></container>"""
        val opf = """<?xml version="1.0"?><package xmlns="http://www.idpf.org/2007/opf" version="3.0" unique-identifier="uid">""" +
            """<metadata xmlns:dc="http://purl.org/dc/elements/1.1/"><dc:identifier id="uid">device-test</dc:identifier></metadata>""" +
            """<manifest><item id="c1" href="chapter1.xhtml" media-type="application/xhtml+xml"/>""" +
            """<item id="m1" href="$file" media-type="$type"/></manifest><spine><itemref idref="c1"/></spine></package>"""
        val chapter = """<?xml version="1.0"?><html xmlns="http://www.w3.org/1999/xhtml"><body>$body</body></html>"""
        return EpubDocument.open(
            storedZip(
                linkedMapOf(
                    "mimetype" to "application/epub+zip".encodeToByteArray(),
                    "META-INF/container.xml" to container.encodeToByteArray(),
                    "OEBPS/content.opf" to opf.encodeToByteArray(),
                    "OEBPS/chapter1.xhtml" to chapter.encodeToByteArray(),
                    "OEBPS/$file" to bytes,
                ),
            ),
        )
    }

    /** A zip of [entries] in their order, every one stored, as an EPUB's mimetype must be. */
    private fun storedZip(entries: Map<String, ByteArray>): ByteArray {
        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { zip ->
            for ((name, bytes) in entries) {
                zip.putNextEntry(
                    ZipEntry(name).apply {
                        method = ZipEntry.STORED
                        size = bytes.size.toLong()
                        crc = CRC32().apply { update(bytes) }.value
                    },
                )
                zip.write(bytes)
                zip.closeEntry()
            }
        }
        return out.toByteArray()
    }
}
