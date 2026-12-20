package dev.konraditurbe.osmosis.camera

/**
 * How far the camera has got in answering one list query, read off its `0x00/0x27` frames in
 * arrival order by [answerState]. It decides when that query's transfer may be released.
 *
 *  - [SILENT]: nothing under this counter yet.
 *  - [WAITING]: `4A 03` state frames and no data. An Action 6 answered its card this way, 15 state
 *    frames across two queries and never a chunk, while the same pass listed 45 internal files
 *    (issue #53). A drone raises this frame before its data and waits for a `4A 02` proceed.
 *  - [EMPTY]: a `4A 04` and no data, the answer of a store with nothing mounted (Nano, Xtra).
 *  - [STREAMING]: data chunks, the last one not in yet.
 *  - [DONE]: the chunk flagged final arrived, or every record the header declared is in.
 *
 * A state frame is not an end marker. An Action 6 raises one before a store's data on most older
 * pages, and the read that took it for "this answer is closed" returned the internal store with 31
 * of 45 records, and then with none, on the same run that finally listed its card (issue #53).
 */
internal enum class Answer { SILENT, WAITING, EMPTY, STREAMING, DONE }

/**
 * When to release one list query's transfer, decided once per collect step. Each store's query has
 * its own: [ctr] is the request counter, 1 for the SD query and 2 for the internal one.
 *
 * The release is the `4A 04` frame this file called the "trigger" and sent on a timer, one step
 * after the SD query whatever had come back, and never for the internal one. In Mimo it belongs to
 * a transfer: it carries that query's counter and goes out once its data is in
 * (`mimo_nano_delete.pcap`: query 2.42 s, data 2.47 s, release 2.66 s), and only then is the next
 * store asked.
 *
 * [next] keeps the old timing when the answer is already there, so nothing changes for a store that
 * answers at once: the release never goes out before [minStep]. Past that it waits for the answer
 * to finish. A stream that loses its final chunk is released after [quietSteps] steps without a new
 * record, a camera that only raises state frames is told to proceed once and given [proceedWait]
 * steps to start sending, and one that says nothing at all is released at [maxSteps].
 *
 * [hold] false is for a store with nothing older to give (never populated, or past its end marker):
 * it is released on [minStep] whatever it says, which is the timing every store had before.
 *
 * The proceed was first sent on the drone's precedent. An Action 6 then delivered its card's list
 * after it on every older page (issue #53); whether the data would have come without it is not known.
 */
internal class ListTransfer(
    val ctr: Int,
    private val minStep: Int,
    private val quietSteps: Int,
    private val proceedWait: Int,
    private val maxSteps: Int,
    private val hold: Boolean = true,
) {
    enum class Action { WAIT, PROCEED, RELEASE }

    var released = false
        private set
    private var proceededAt = -1
    private var lastRecords = -1
    private var quiet = 0

    /** [step] counts collect steps since the query went out; [records] is this store's records in so far. */
    fun next(step: Int, answer: Answer, records: Int): Action {
        if (released) return Action.WAIT
        quiet = if (records == lastRecords) quiet + 1 else 0
        lastRecords = records
        if (hold && answer == Answer.WAITING && proceededAt < 0) {
            proceededAt = step
            return Action.PROCEED
        }
        val due = !hold || when (answer) {
            Answer.DONE, Answer.EMPTY -> true
            Answer.STREAMING -> quiet >= quietSteps
            Answer.WAITING -> step - proceededAt >= proceedWait
            Answer.SILENT -> step >= maxSteps
        }
        if (step < minStep || !due) return Action.WAIT
        released = true
        return Action.RELEASE
    }

    companion object {
        /**
         * Keep-alive ticks (200 ms each) the path count must sit still before an inline manifest stream
         * is taken as finished, when the camera has not sent its end frame. Was 2: a 400 ms pause
         * between the SD and internal answers, or inside one, returned a page missing its tail.
         */
        const val STREAM_QUIET_TICKS = 5

        /**
         * Limits on holding a list transfer open before releasing it ([ListTransfer]), in collect steps.
         * A batch is a ~800 ms receive (first load, fresh-session page, SD retry), a tick the
         * keep-alive's 200 ms (inline page).
         *
         * PROCEED_WAIT: how long a camera gets to start sending after a proceed, ~3 s. An Action 6
         * took up to that to deliver a card page after its state frame (issue #53).
         *
         * SILENT: how long a store that says nothing at all is waited on. The internal values are the
         * old loops' own patience for a silent second store (three batches, or the quiet rule's
         * seven-odd ticks), so a single-store body pays nothing new.
         */
        private const val PROCEED_WAIT_BATCHES = 4
        private const val PROCEED_WAIT_TICKS = 15
        private const val SD_SILENT_BATCHES = 4
        private const val SD_SILENT_TICKS = 15
        private const val INTERNAL_SILENT_BATCHES = 3
        private const val INTERNAL_SILENT_TICKS = 6

        /** A store's transfer for the batch-paced paths (~800 ms a step). */
        fun byBatch(ctr: Int, hold: Boolean = true) = ListTransfer(
            ctr, minStep = 1, quietSteps = 1, proceedWait = PROCEED_WAIT_BATCHES,
            maxSteps = if (ctr == ListWire.SD_QUERY_CTR) SD_SILENT_BATCHES else INTERNAL_SILENT_BATCHES, hold = hold)

        /** A store's transfer for the inline page, stepped on the keep-alive's 200 ms tick. */
        fun byTick(ctr: Int, hold: Boolean = true) = ListTransfer(
            ctr, minStep = 1, quietSteps = STREAM_QUIET_TICKS, proceedWait = PROCEED_WAIT_TICKS,
            maxSteps = if (ctr == ListWire.SD_QUERY_CTR) SD_SILENT_TICKS else INTERNAL_SILENT_TICKS, hold = hold)
    }
}
