package io.longday.openaction.export

import android.content.Context
import io.longday.openaction.R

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
    val failure: Failure? = null,
    val file: String? = null,
    val index: Int = 0,
    val count: Int = 0,
    val doneBytes: Long = 0,
    val totalBytes: Long = 0,
    /** Zero until the speed is known. */
    val leftMs: Long = 0,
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
    }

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
