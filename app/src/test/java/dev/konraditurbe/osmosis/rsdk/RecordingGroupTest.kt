package dev.konraditurbe.osmosis.rsdk

import org.junit.Assert.assertEquals
import org.junit.Test

class RecordingGroupTest {
    private val links = CameraLinks<String>()
    private fun open(name: String, mode: String?, ready: Boolean = true): RecordingGroup.Target {
        val key = CameraLinks.Key(name, 1)
        links.open(key, name)
        links.get(key)!!.apply {
            if (mode != null) text = RsdkProtocol.ModeInfo(mode, "")
            if (ready) markConnected()
        }
        return RecordingGroup.Target(name, key)
    }

    @Test fun explicitCommandGoesToBothAndEachQueueResultIsVisible() {
        val targets = listOf(open("A", "VIDEO"), open("B", "Video"))
        val calls = mutableListOf<Pair<String, Boolean>>()
        val result = RecordingGroup.enqueue(links, targets, false, send = { peer, start ->
            calls += peer to start
            peer == "A"
        })
        assertEquals(listOf("A" to false, "B" to false), calls)
        assertEquals(listOf("A" to RecordingGroup.Outcome.QUEUED, "B" to RecordingGroup.Outcome.NOT_QUEUED), result)
    }

    @Test fun refusesPhotoUnknownAndNotReady() {
        val targets = listOf(open("A", "PHOTO"), open("B", null), open("C", "VIDEO", ready = false))
        val result = RecordingGroup.enqueue(links, targets, true, send = { _, _ -> error("Unexpected write") })
        assertEquals(listOf(RecordingGroup.Outcome.MODE, RecordingGroup.Outcome.MODE,
            RecordingGroup.Outcome.UNAVAILABLE), result.map { it.second })
    }

    @Test fun neverUsesReconnectedLinkAndDoesNotRetryQueueException() {
        val old = open("A", "VIDEO")
        val b = open("B", "VIDEO")
        links.close(old.key)
        open("A", "VIDEO")
        val calls = mutableListOf<String>()
        val cause = IllegalStateException("Write failed")
        val errors = mutableListOf<Throwable>()
        val result = RecordingGroup.enqueue(links, listOf(old, b), true, send = { peer, _ ->
            calls += peer
            throw cause
        }, onError = { errors += it })
        assertEquals(listOf(cause), errors)
        assertEquals(listOf("B"), calls)
        assertEquals(listOf(RecordingGroup.Outcome.UNAVAILABLE, RecordingGroup.Outcome.NOT_QUEUED),
            result.map { it.second })
    }
}
