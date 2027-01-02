package io.longday.openaction.core

import android.app.ActivityManager
import android.app.ActivityManager.RunningAppProcessInfo.IMPORTANCE_VISIBLE
import android.content.Context
import android.content.SharedPreferences
import android.os.Build
import androidx.core.content.edit
import io.longday.openaction.cameraPrefs
import io.sentry.Breadcrumb
import io.sentry.Sentry
import io.sentry.SentryAttribute
import io.sentry.SentryAttributes
import io.sentry.SentryEvent
import io.sentry.SentryLevel
import io.sentry.SentryLogEvent
import io.sentry.SentryLogLevel
import io.sentry.android.core.SentryAndroid
import io.sentry.logger.SentryLogParameters
import io.sentry.protocol.App
import io.sentry.protocol.Device
import io.sentry.protocol.Message
import io.sentry.protocol.OperatingSystem
import io.sentry.protocol.User
import java.io.File
import java.util.concurrent.Executors

/** What an error report may say. Everything else stays on the phone. */
internal enum class ReportEvent {
    SEARCH_STARTED, CAMERA_FOUND, CAMERA_CONNECTED, CAMERA_SWITCHED_OFF, CAMERA_SILENT, LINK_LOST,
    RECORDING_STARTED, RECORDING_ENDED, VIBRATION_ENDED, NOTICES_ENDED, PROCESS_ENDED,
}

/** A value is a number, a yes/no or a constant of the app, so no name, address or message can get in. */
internal enum class ReportField {
    AFTER_MS, CONNECTED_S, RECORDING, REASON, STATUS, RETRY, GIVEN_UP, SECONDS, COUNT, INTERVAL_S, LONGEST_GAP_MS, BATTERY_UNRESTRICTED, AGE_S;

    val key = name.lowercase()

    class Value private constructor(val field: ReportField, val content: Any) {
        companion object {
            fun of(field: ReportField, content: Any) = Value(field, content)
        }
    }

    infix fun of(value: Int) = Value.of(this, value)
    infix fun of(value: Boolean) = Value.of(this, value)
    infix fun of(value: Enum<*>) = Value.of(this, value.name)
}

internal enum class LinkEnd {
    BLUETOOTH_DISCONNECTED, NO_ANSWER, NOT_APPROVED, TIMEOUT, REJECTED, SERVICE_MISSING, GATT_STATUS, OTHER;

    companion object {
        fun of(reason: String) = when {
            reason == "Bluetooth disconnected" -> BLUETOOTH_DISCONNECTED
            "does not answer" in reason || "silent" in reason -> NO_ANSWER
            "approve" in reason || "Camera rejected" in reason -> NOT_APPROVED
            "status=" in reason -> GATT_STATUS
            "timeout" in reason -> TIMEOUT
            "rejected" in reason || "denied" in reason -> REJECTED
            "missing" in reason -> SERVICE_MISSING
            else -> OTHER
        }

        fun status(reason: String) = Regex("status=(\\d+)").find(reason)?.groupValues?.get(1)?.toIntOrNull()
    }
}

/** The names of Android's `ApplicationExitInfo` reasons, in its order. */
internal enum class ProcessEnd {
    UNKNOWN, EXIT_SELF, SIGNALED, LOW_MEMORY, CRASH, CRASH_NATIVE, ANR, INITIALIZATION_FAILURE, PERMISSION_CHANGE,
    EXCESSIVE_RESOURCE_USAGE, USER_REQUESTED, USER_STOPPED, DEPENDENCY_DIED, OTHER, FREEZER, PACKAGE_STATE_CHANGE, PACKAGE_UPDATED;

    /** Sentry reports crashes and hangs itself, and the rest are the owner's doing. */
    val unexpected get() = this in setOf(SIGNALED, LOW_MEMORY, CRASH_NATIVE, INITIALIZATION_FAILURE, EXCESSIVE_RESOURCE_USAGE,
        DEPENDENCY_DIED, OTHER, FREEZER)

    companion object {
        fun of(code: Int) = entries.getOrElse(code) { UNKNOWN }
    }
}

/**
 * Keeps the free plan, 5,000 problems a month for all phones, enough. Every occurrence still gets its log line.
 * Saved, so an app that crashes at every start is limited too.
 */
internal object ReportLimit {
    private const val DAY_MS = 24 * 60 * 60_000L
    /** Different problems from one phone in a day. */
    const val DAILY = 10
    /** Log lines from one phone in a day, about 80 recordings. */
    const val DAILY_LINES = 500

    data class Lines(val from: Long, val count: Int)

    /** The lines of the running day with one more, or null when it must not be sent. */
    fun line(sent: Lines, now: Long): Lines? = when {
        now - sent.from !in 0 until DAY_MS -> Lines(now, 1)
        sent.count >= DAILY_LINES -> null
        else -> sent.copy(count = sent.count + 1)
    }

    /** What was sent in the last day with [kind] added, or null when it must not be sent. */
    fun admit(sent: Map<String, Long>, kind: String, now: Long): Map<String, Long>? {
        val recent = sent.filterValues { now - it in 0 until DAY_MS }
        return if (kind in recent || recent.size >= DAILY) null else recent + (kind to now)
    }
}

/** Sends crashes and a fixed list of events to Sentry, only after the owner turns it on. */
internal object ErrorReports {
    private const val KEY_ENABLED = "send_error_reports"
    private const val KEY_EXIT = "reported_process_exit"
    private const val DSN = "https://949577487f01804dcabafcd7baaa55ab@o4512706394783744.ingest.us.sentry.io/4512706406383616"
    private const val CATEGORY = "open_action"
    private const val KEY_LINES = "report_lines"
    private const val KEY_LINES_FROM = "report_lines_from"

    @Volatile private var on = false
    private lateinit var prefs: SharedPreferences
    private val switching by lazy { Executors.newSingleThreadExecutor() }

    fun enabled(context: Context) = context.cameraPrefs.getBoolean(KEY_ENABLED, false)

    fun startIfEnabled(context: Context) {
        if (!enabled(context)) return
        start(context)
        switching.execute { reportExits(context) }
    }

    fun set(context: Context, enabled: Boolean) {
        val app = context.applicationContext
        app.cameraPrefs.edit {
            putBoolean(KEY_ENABLED, enabled)
            // Nothing from before the owner agreed.
            if (enabled) putLong(KEY_EXIT, System.currentTimeMillis())
        }
        switching.execute {
            if (enabled) start(app) else {
                on = false
                Sentry.close()
                cache(app).deleteRecursively()
            }
        }
    }

    private fun cache(context: Context) = File(context.cacheDir, "sentry")

    private fun start(context: Context) {
        runCatching {
            prefs = context.cameraPrefs
            SentryAndroid.init(context) { options ->
                options.dsn = DSN
                options.cacheDirPath = cache(context).path
                options.isSendDefaultPii = false
                options.isCollectAdditionalContext = false
                options.isEnableRootCheck = false
                options.isSendModules = false
                options.isAttachServerName = false
                // Each session carries a permanent number of this installation.
                options.isEnableAutoSessionTracking = false
                options.enableAllAutoBreadcrumbs(false)
                options.isEnableUserInteractionBreadcrumbs = false
                options.isAttachStacktrace = false
                options.logs.isEnabled = true
                options.setBeforeBreadcrumb { crumb, _ -> crumb.takeIf { it.category == CATEGORY } }
                options.setBeforeSend { event, _ -> if (admit(context, event)) onlyAllowed(event) else null }
                options.logs.setBeforeSend(::onlyAllowed)
            }
            on = true
        }.onFailure { FileLog.failure("Error reports: start", it) }
    }

    /** A step on the way. It is sent as a log line, and with the next problem. */
    fun note(event: ReportEvent, vararg values: ReportField.Value) {
        if (!on) return
        Sentry.addBreadcrumb(Breadcrumb().apply {
            category = CATEGORY
            message = event.name
            values.forEach { setData(it.field.key, it.content) }
        })
        log(SentryLogLevel.INFO, event, values)
    }

    /** Something the owner would call a failure. */
    fun problem(event: ReportEvent, vararg values: ReportField.Value) {
        if (!on) return
        log(SentryLogLevel.ERROR, event, values)
        val kind = listOfNotNull(event.name, values.find { it.field == ReportField.REASON }?.content?.toString())
        Sentry.captureEvent(SentryEvent().apply {
            level = SentryLevel.ERROR
            message = Message().apply { formatted = kind.joinToString(": ") }
            fingerprints = kind
            values.forEach { setTag(it.field.key, it.content.toString()) }
        })
    }

    /** What makes two reports the same problem. Sentry leaves the list of fingerprints empty for a crash. */
    fun kind(event: SentryEvent) = event.fingerprints.orEmpty().ifEmpty {
        event.exceptions.orEmpty().map { exception ->
            val place = exception.stacktrace?.frames?.lastOrNull { it.isInApp == true }
            "${exception.type} ${place?.module}.${place?.function}:${place?.lineno}"
        }
    }.joinToString()

    private fun admit(context: Context, event: SentryEvent): Boolean = synchronized(this) {
        val prefs = context.getSharedPreferences("error_report_limit", Context.MODE_PRIVATE)
        val sent = prefs.all.mapNotNull { (key, at) -> (at as? Long)?.let { key to it } }.toMap()
        // A new version reports again, to show whether the problem is gone.
        val next = ReportLimit.admit(sent, "${event.release} ${kind(event)}", System.currentTimeMillis()) ?: return false
        // The process may be about to end.
        prefs.edit(commit = true) {
            clear()
            next.forEach { (key, at) -> putLong(key, at) }
        }
        true
    }

    private fun log(level: SentryLogLevel, event: ReportEvent, values: Array<out ReportField.Value>) {
        synchronized(this) {
            val sent = ReportLimit.Lines(prefs.getLong(KEY_LINES_FROM, 0L), prefs.getInt(KEY_LINES, 0))
            val next = ReportLimit.line(sent, System.currentTimeMillis()) ?: return
            // Lines are rare, and the process may end right after one.
            prefs.edit(commit = true) {
                putLong(KEY_LINES_FROM, next.from)
                putInt(KEY_LINES, next.count)
            }
        }
        Sentry.logger().log(level, SentryLogParameters.create(SentryAttributes.of(
            *values.map { SentryAttribute.named(it.field.key, it.content) }.toTypedArray())), event.name)
    }

    private val fields = ReportField.entries.mapTo(mutableSetOf()) { it.key }

    /** Sentry adds details of the phone by itself, and a message of an exception may quote a file name or an address. */
    fun onlyAllowed(event: SentryEvent): SentryEvent {
        // Without an address in the report, Sentry finds the city by the address it came from.
        event.user = User().apply { ipAddress = "0.0.0.0" }
        event.request = null
        event.serverName = null
        event.extras = null
        event.exceptions?.forEach { it.value = null }
        event.tags?.keys?.filter { it !in fields }?.forEach(event::removeTag)
        event.breadcrumbs = event.breadcrumbs?.filter { it.category == CATEGORY }
        val contexts = event.contexts
        val device = contexts.device
        val os = contexts.operatingSystem
        val app = contexts.app
        contexts.keys().toList().filter { it != "trace" }.forEach { contexts.remove(it) }
        device?.let { contexts.setDevice(Device().apply {
            manufacturer = it.manufacturer
            brand = it.brand
            model = it.model
            isSimulator = it.isSimulator
        }) }
        os?.let { contexts.setOperatingSystem(OperatingSystem().apply {
            name = it.name
            version = it.version
        }) }
        app?.let { contexts.setApp(App().apply {
            appVersion = it.appVersion
            appBuild = it.appBuild
            inForeground = it.inForeground
        }) }
        return event
    }

    private val logAttributes = setOf("sentry.release", "sentry.environment", "sentry.sdk.name", "sentry.sdk.version",
        "os.name", "os.version", "device.brand", "device.model")

    fun onlyAllowed(log: SentryLogEvent): SentryLogEvent {
        log.attributes = log.attributes?.filterKeys { it in logAttributes || it in fields }
        return log
    }

    private fun reportExits(context: Context) {
        if (Build.VERSION.SDK_INT < 30) return
        runCatching {
            val prefs = context.cameraPrefs
            val seen = prefs.getLong(KEY_EXIT, 0L)
            val exits = context.getSystemService(ActivityManager::class.java).getHistoricalProcessExitReasons(null, 0, 0)
                .filter { it.timestamp > seen }.sortedBy { it.timestamp }
            for (exit in exits) {
                val reason = ProcessEnd.of(exit.reason)
                val values = arrayOf(ReportField.REASON of reason, ReportField.STATUS of exit.status,
                    ReportField.AGE_S of ((System.currentTimeMillis() - exit.timestamp) / 1000).toInt())
                // Android ends an idle process all the time.
                if (reason.unexpected && exit.importance <= IMPORTANCE_VISIBLE) problem(ReportEvent.PROCESS_ENDED, *values)
                else note(ReportEvent.PROCESS_ENDED, *values)
            }
            exits.lastOrNull()?.let { prefs.edit { putLong(KEY_EXIT, it.timestamp) } }
        }.onFailure { FileLog.failure("Error reports: read exit reasons", it) }
    }
}
