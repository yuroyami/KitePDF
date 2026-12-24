package io.github.yuroyami.kitepdf.media

import androidx.compose.foundation.layout.size
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.ComposeTimeoutException
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.runComposeUiTest
import androidx.compose.ui.unit.dp
import io.github.yuroyami.kitepdf.media.MediaBooks.book
import io.github.yuroyami.kitepdf.media.MediaBooks.firstPage
import io.github.yuroyami.kitepdf.media.MediaBooks.fixture
import io.github.yuroyami.kiteplayer.KitePlayer
import io.github.yuroyami.kiteplayer.PlaybackStatus
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.runBlocking
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertTrue

/**
 * A tap on an element that has ended seeks to its start and plays. The seek takes a moment, and the
 * element can leave the page in it, which closes the player (#1242).
 */
@OptIn(ExperimentalTestApi::class)
class RestartSceneTest {

    private val players = ArrayList<KitePlayer>()

    @AfterTest
    fun closePlayers() = runBlocking { players.forEach { it.closeAndAwait() } }

    private val clip = """<video src="clip.mp4" width="160" height="120" controls="controls"></video>"""

    /**
     * Plays the clip to its end on a player whose seeks from there on run [seek], then runs [then],
     * whose `leave` takes the element away.
     */
    private fun atTheEnd(seek: suspend () -> Unit, then: androidx.compose.ui.test.ComposeUiTest.(player: KitePlayer, leave: () -> Unit) -> Unit) = runComposeUiTest {
        val doc = book(clip, files = mapOf("clip.mp4" to fixture("clip.mp4")))
        val media = firstPage(doc).media.single()
        var shown by mutableStateOf(true)
        // The player may seek by itself while it opens.
        val ended = AtomicBoolean()
        setContent {
            if (shown) EpubMediaPlayer(media, doc, Modifier.size(320.dp, 240.dp), newPlayer = { SilentPlayers.seeking { if (ended.get()) seek() }.also { players += it } })
        }
        onNodeWithContentDescription("Play").performClick()
        try {
            waitUntil(timeoutMillis = 30_000) { players.singleOrNull()?.state?.value?.status == PlaybackStatus.Ended }
        } catch (failure: ComposeTimeoutException) {
            throw AssertionError("the clip did not end: ${players.map { it.state.value }}", failure)
        }
        ended.set(true)
        waitUntil(timeoutMillis = 10_000) { onAllNodesWithContentDescription("Video").fetchSemanticsNodes().isNotEmpty() }
        then(players.single()) { shown = false }
    }

    @Test
    fun an_element_that_leaves_while_its_restart_seeks_ends_quietly() {
        val seeks = AtomicInteger()
        val gate = CompletableDeferred<Unit>()
        atTheEnd({ if (seeks.incrementAndGet() >= 1) gate.await() }) { player, leave ->
            onNodeWithContentDescription("Video").performClick()
            waitUntil(timeoutMillis = 10_000) { seeks.get() > 0 }
            leave()
            waitForIdle()
            gate.complete(Unit)
            // An exception in the scope of the element fails this test here or at its end.
            repeat(20) {
                Thread.sleep(10)
                waitForIdle()
            }
            assertTrue(!player.state.value.status.isActive, "the player of an element that left plays: ${player.state.value.status}")
        }
    }

    @Test
    fun a_source_that_refuses_the_seek_still_gets_the_play() {
        val seeks = AtomicInteger()
        atTheEnd({ if (seeks.incrementAndGet() == 1) error("this source cannot seek") }) { player, _ ->
            onNodeWithContentDescription("Video").performClick()
            waitUntil(timeoutMillis = 10_000) { seeks.get() > 0 }
            waitUntil(timeoutMillis = 10_000) { player.state.value.status != PlaybackStatus.Ended }
        }
    }
}
