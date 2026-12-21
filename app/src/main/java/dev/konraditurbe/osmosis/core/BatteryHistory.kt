package dev.konraditurbe.osmosis.core

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import android.os.BatteryManager
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import java.util.concurrent.Executors

/** Only persist received measurements, never re-stamp a cached camera status. */
internal object BatteryHistory {
    private val io = Executors.newSingleThreadExecutor()
    private val writeFailures = BoundedFailureLog(15_000)
    private val latestSlots = LinkedHashMap<String, Long>()
    private var helper: SQLiteOpenHelper? = null
    private var lastPrune = 0L
    private val main = Handler(Looper.getMainLooper())

    private fun db(context: Context): SQLiteDatabase {
        val current = helper ?: object : SQLiteOpenHelper(context, "battery_history.db", null, 1) {
            override fun onCreate(db: SQLiteDatabase) {
                db.execSQL("CREATE TABLE samples (source TEXT NOT NULL, ts INTEGER NOT NULL, slot INTEGER NOT NULL, level INTEGER, PRIMARY KEY(source, slot))")
                db.execSQL("CREATE INDEX history_by_source_time ON samples(source, ts)")
                db.execSQL("CREATE INDEX history_by_time ON samples(ts)")
            }
            override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit
        }.also { helper = it }
        return current.writableDatabase
    }

    fun phone(context: Context) {
        val level = context.getSystemService(BatteryManager::class.java)
            ?.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)
        if (level != null && level in 0..100) record(context, BatterySeries.PHONE, level)
    }

    fun record(context: Context, source: String, level: Int?, now: Long = System.currentTimeMillis()) {
        if (level != null && level !in 0..100) return
        sample(context, source, level?.toLong(), now)
    }

    fun recordStorage(context: Context, address: String, freeMb: Long) {
        sample(context, BatterySeries.storage(address), freeMb, System.currentTimeMillis())
    }

    private fun sample(context: Context, source: String, level: Long?, now: Long) {
        if (level != null) synchronized(latestSlots) {
            val slot = BatterySeries.slot(now)
            if (latestSlots[source] == slot) return
            if (latestSlots.size >= 128 && source !in latestSlots) latestSlots.remove(latestSlots.keys.first())
            latestSlots[source] = slot
        }
        val app = context.applicationContext
        io.execute {
            runCatching {
                val db = db(app)
                val values = ContentValues().apply {
                    put("source", source)
                    put("ts", now)
                    // Gap markers are independent of the sample in the same ten-second bucket.
                    put("slot", if (level == null) -now else BatterySeries.slot(now))
                    if (level == null) putNull("level") else put("level", level)
                }
                db.insertWithOnConflict("samples", null, values, SQLiteDatabase.CONFLICT_IGNORE)
                if (lastPrune == 0L || now - lastPrune >= 3_600_000L) {
                    db.delete("samples", "ts < ?", arrayOf((now - BatterySeries.RETENTION).toString()))
                    // Bound persistent storage even across many different paired camera addresses.
                    db.execSQL("DELETE FROM samples WHERE rowid IN (SELECT rowid FROM samples ORDER BY ts DESC, rowid DESC LIMIT -1 OFFSET 300000)")
                    lastPrune = now
                }
                writeFailures.succeeded()
            }.onFailure {
                if (writeFailures.shouldLog(SystemClock.elapsedRealtime())) FileLog.failure("Battery history: write", it)
            }
        }
    }

    data class Storage(val at: Long, val latest: Long, val change: Long?, val min: Long, val max: Long)

    fun loadStorage(context: Context, source: String, end: Long, window: Long, receive: (Result<Storage?>) -> Unit) {
        val app = context.applicationContext
        io.execute {
            val result = runCatching {
                // Summarize raw readings, not the downsampled points used by the battery chart.
                db(app).rawQuery("""
                    WITH readings AS (SELECT ts, level FROM samples
                        WHERE source = ? AND ts BETWEEN ? AND ? AND level IS NOT NULL)
                    SELECT COUNT(*), MAX(ts), MIN(level), MAX(level),
                        (SELECT level FROM readings ORDER BY ts LIMIT 1),
                        (SELECT level FROM readings ORDER BY ts DESC LIMIT 1) FROM readings
                """.trimIndent(), arrayOf(source, (end - window).toString(), end.toString())).use { row ->
                    row.moveToFirst()
                    val count = row.getInt(0)
                    if (count == 0) return@use null
                    val last = row.getLong(5)
                    Storage(row.getLong(1), last, if (count > 1) last - row.getLong(4) else null,
                        row.getLong(2), row.getLong(3))
                }
            }.onFailure { FileLog.failure("SD history: load", it) }
            main.post { receive(result) }
        }
    }
    fun load(context: Context, source: String, end: Long, window: Long, receive: (List<List<BatterySeries.Point>>?) -> Unit) {
        val app = context.applicationContext
        io.execute {
            val snapshot = runCatching {
                db(app).query("samples", arrayOf("ts", "level"), "source = ? AND ts BETWEEN ? AND ?",
                    arrayOf(source, (end - window).toString(), end.toString()), null, null, "ts ASC, rowid ASC").use { rows ->
                    BatterySeries.chart(sequence {
                        while (rows.moveToNext()) yield(BatterySeries.Point(rows.getLong(0),
                            if (rows.isNull(1)) null else rows.getInt(1)))
                    }, end, window)
                }
            }.onFailure { FileLog.failure("Battery history: load", it) }.getOrNull()
            main.post { receive(snapshot) }
        }
    }
}
