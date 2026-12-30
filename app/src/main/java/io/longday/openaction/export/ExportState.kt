package io.longday.openaction.export

import android.content.Context
import io.longday.openaction.R
import io.longday.openaction.export.FileProgress.Stage

/** One original on its way from the camera to the finished files. */
internal data class FileProgress(
    /** The location on the camera, then the address on the phone. */
    val key: String,
    val name: String,
    val bytes: Long,
    val stage: Stage = Stage.WAITING,
    val done: Long = 0,
    /** The scenario changes this file after the copy. */
    val processes: Boolean = false,
    /** The share of [bytes] that is processed. */
    val processed: Long = 0,
) {
    enum class Stage(val label: Int) {
        WAITING(R.string.export_file_waiting),
        MOVING(R.string.export_file_moving),
        MOVED(R.string.export_file_moved),
        /** Processed again when a later recording shows where it was made. */
        POSTPONED(R.string.export_file_postponed),
        PROCESSING(R.string.export_file_processing),
        DONE(R.string.export_file_done),
        DAMAGED(R.string.export_file_damaged),
        UNPROCESSED(R.string.export_file_unprocessed),
        LEFT(R.string.export_file_left),
    }
}

/** What the export does now and, after it ends, what it did. */
internal data class ExportState(
    val phase: Phase = Phase.OFF,
    val plan: ExportPlan? = null,
    /** The camera has no recordings at all. */
    val empty: Boolean = false,
    /** The camera has nothing that was not exported before. */
    val nothingNew: Boolean = false,
    /** Listed by the camera, but without a usable size. */
    val unreadable: Int = 0,
    /** The camera has files that it did not list. */
    val incomplete: Boolean = false,
    val failure: Failure? = null,
    /** All recordings on the camera, then those not exported before. */
    val listed: Int = 0,
    val fresh: Int = 0,
    val file: String? = null,
    val index: Int = 0,
    val count: Int = 0,
    val doneBytes: Long = 0,
    val totalBytes: Long = 0,
    /** Zero until the speed is known. */
    val leftMs: Long = 0,
    /** Bytes per second over the last seconds. Null until it is measured. */
    val speed: Long? = null,
    /** Originals of this run: left by earlier runs, then the chosen ones. */
    val files: List<FileProgress> = emptyList(),
    /** The original being processed, also while others are copied. */
    val processing: String? = null,
    val processIndex: Int = 0,
    /** Grows while the transfer adds files. */
    val processCount: Int = 0,
    val moved: Int = 0,
    /** The copy did not match the camera's file. */
    val damaged: Int = 0,
    /** Moved, but the camera did not confirm the deletion. */
    val kept: Int = 0,
    val left: Int = 0,
    val processed: Int = 0,
    val withoutLocation: Int = 0,
    val estimated: Int = 0,
    val unprocessed: Int = 0,
) {
    enum class Phase { OFF, READING, PLANNED, TRANSFER, LIMIT, PROCESSING, STOPPING }

    enum class Failure(val message: Int) {
        CONNECTION(R.string.export_fail_connection),
        STORAGE(R.string.export_fail_storage),
        RECORDING(R.string.export_fail_recording),
    }

    /** Processing of the whole run, including files that are still on the camera. */
    class Work(val doneFiles: Int, val files: Int, val doneBytes: Long, val bytes: Long)

    /** Null when no file needs processing. */
    fun work(): Work? {
        val own = files.filter { it.processes && it.stage != Stage.DAMAGED && it.stage != Stage.LEFT }
        if (own.isEmpty()) return null
        val (ended, others) = own.partition { it.stage == Stage.DONE || it.stage == Stage.UNPROCESSED }
        return Work(ended.size, own.size, ended.sumOf { it.bytes } + others.sumOf { it.processed }, own.sumOf { it.bytes })
    }

    fun mark(key: String, change: (FileProgress) -> FileProgress) =
        copy(files = files.map { if (it.key == key) change(it) else it })

    fun describe(context: Context): String = when (phase) {
        Phase.OFF -> result(context)
        Phase.READING -> context.getString(R.string.export_reading)
        Phase.PLANNED -> context.getString(R.string.export_choose)
        Phase.TRANSFER -> context.getString(R.string.export_moving, file.orEmpty(), index, count)
        Phase.LIMIT -> context.getString(R.string.export_limit_reached)
        Phase.PROCESSING -> context.getString(R.string.export_processing, processing.orEmpty(), processIndex, processCount)
        Phase.STOPPING -> context.getString(R.string.export_stopping)
    }

    private fun result(context: Context) = buildList {
        failure?.let { add(context.getString(it.message)) }
        if (empty) add(context.getString(R.string.export_empty_camera))
        if (nothingNew) add(context.getString(R.string.export_nothing))
        if (incomplete) add(context.getString(R.string.export_incomplete))
        for ((message, value) in listOf(
            R.string.export_moved to moved,
            R.string.export_kept to kept,
            R.string.export_damaged to damaged,
            R.string.export_left to left,
            R.string.export_unreadable to unreadable,
            R.string.export_processed to processed,
            R.string.export_estimated to estimated,
            R.string.export_without_location to withoutLocation,
            R.string.export_unprocessed to unprocessed,
        )) if (value > 0) add(context.getString(message, value))
    }.joinToString("\n")
}
