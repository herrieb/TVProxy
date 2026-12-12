package uk.berrie.tv.desktop

import uk.berrie.tv.data.Avail
import uk.berrie.tv.data.RecScreen
import uk.berrie.tv.data.Recording
import uk.berrie.tv.data.Source
import uk.berrie.tv.data.SplitRec
import uk.berrie.tv.data.SplitState
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** A recording as the desktop's second screen: offered without a stream, seek on the selected one, progress, end. */
class SplitRecordingDesktopTest {
    @Test
    fun `a recording is always free and the selected screen is seeked`() {
        val r = Recording(1, "PSV – Ajax", start = 1000.0, end = 4600.0, sources = listOf(Source("server", "https://tv/recordings/1/file")))
        val pick = SplitRec.picks(listOf(r), emptyList(), 2000.0).single()
        assertEquals(Avail.FREE, SplitRec.playable(pick).avail)
        assertEquals(1, SplitRec.seekTarget(SplitState(main = 1)) { it == 1 })
        val ended = SplitRec.end(RecScreen(1, positionS = 3000.0, durationS = 3600.0))
        assertTrue(SplitRec.progress(ended)!!.watched)
        assertFalse(SplitRec.replay(ended).ended)
    }
}
