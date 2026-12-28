package io.longday.openaction.ui.main

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.net.Uri
import android.os.IBinder
import android.text.InputType
import android.widget.EditText
import androidx.appcompat.app.AlertDialog
import io.longday.openaction.R
import io.longday.openaction.nas.NasDelivery
import io.longday.openaction.nas.NasSelection
import io.longday.openaction.nas.NasTransferService
import io.longday.openaction.nas.NasWifiScan
import io.longday.openaction.net.HttpClient
import java.io.IOException
import kotlin.coroutines.resume
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.job
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/** Files must not expose this action until the standalone Action 6 transfer is verified. */
internal class NasDeliveryDialog(private val context: Context) {
    suspend fun confirm(name: String): Boolean = suspendCancellableCoroutine { result ->
        val dialog = AlertDialog.Builder(context)
            .setTitle(R.string.nas_title)
            .setMessage("$name\n\n${context.getString(R.string.nas_notice)}")
            .setPositiveButton(R.string.nas_accept) { _, _ -> result.resume(true) }
            .setNegativeButton(R.string.cancel) { _, _ -> result.resume(false) }
            .setOnCancelListener { result.resume(false) }
            .show()
        result.invokeOnCancellation { dialog.dismiss() }
    }

    suspend fun choose(entries: List<NasWifiScan.Network>): NasSelection? {
        if (entries.isEmpty()) throw IOException("No supported camera networks")
        val entry = suspendCancellableCoroutine<NasWifiScan.Network?> { result ->
            val dialog = AlertDialog.Builder(context)
                .setTitle(R.string.nas_choose)
                .setItems(entries.map { it.ssid.decodeToString() }.toTypedArray()) { _, index ->
                    result.resume(entries[index])
                }
                .setNegativeButton(R.string.cancel) { _, _ -> result.resume(null) }
                .setOnCancelListener { result.resume(null) }
                .show()
            result.invokeOnCancellation { dialog.dismiss() }
        } ?: return null
        return suspendCancellableCoroutine { result ->
            val password = EditText(context).apply {
                inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
                isSaveEnabled = false
                setHint(R.string.nas_password)
            }
            val dialog = AlertDialog.Builder(context)
                .setTitle(entry.ssid.decodeToString())
                .setView(password)
                .setPositiveButton(R.string.nas_accept) { _, _ ->
                    val bytes = password.text.toString().encodeToByteArray()
                    password.text.clear()
                    result.resume(NasSelection(entry, bytes)) { _, selection, _ -> selection?.password?.fill(0) }
                }
                .setNegativeButton(R.string.cancel) { _, _ -> result.resume(null) }
                .setOnCancelListener { result.resume(null) }
                .setOnDismissListener { password.text.clear() }
                .show()
            result.invokeOnCancellation { dialog.dismiss() }
        }
    }

    /** Called from the Files lifecycle. Losing the screen must not cancel an accepted foreground job. */
    suspend fun receive(connection: ConnectionCoordinator, delivery: NasDelivery, http: HttpClient): Uri? =
        withContext(Dispatchers.Main.immediate) {
            if (!confirm(delivery.file.name)) return@withContext null
            val ready = CompletableDeferred<NasTransferService.Control>()
            val done = CompletableDeferred<Pair<Uri?, NasTransferService.Failure?>>()
            val binding = object : ServiceConnection {
                override fun onServiceConnected(name: ComponentName, binder: IBinder) {
                    ready.complete(binder as NasTransferService.Control)
                }
                override fun onServiceDisconnected(name: ComponentName) {
                    done.complete(null to NasTransferService.Failure.RECEIVER)
                }
            }
            val owner = currentCoroutineContext().job
            var active: NasTransferService.Control? = null
            val progress = AlertDialog.Builder(context)
                .setTitle(R.string.nas_title)
                .setMessage(R.string.nas_measuring)
                .setCancelable(false)
                .setNegativeButton(R.string.cancel) { _, _ -> active?.cancel() ?: owner.cancel() }
                .show()
            var bound = false
            try {
                bound = context.bindService(Intent(context, NasTransferService::class.java), binding, Context.BIND_AUTO_CREATE)
                if (!bound) throw IOException("Cannot bind receiver")
                val control = withTimeoutOrNull(5000) { ready.await() } ?: throw IOException("Receiver unavailable")
                connection.beginNas(control, delivery, http, { _, entries ->
                    if (!owner.isActive) return@beginNas null
                    // The chooser belongs to the screen, not to the longer-lived service.
                    val choice = async { choose(entries) }
                    try { choice.await() } finally { choice.cancel() }
                }) { uri, failure -> done.complete(uri to failure) }
                active = control
                progress.setMessage(context.getString(R.string.nas_connecting))
                delivery.onReceiving = { progress.setMessage(context.getString(R.string.nas_receiving)) }
                val (uri, failure) = done.await()
                val message = when {
                    uri == null -> R.string.nas_interrupted
                    failure != null -> R.string.nas_cleanup
                    else -> R.string.nas_saved
                }
                outcome(message)
                uri
            } catch (_: IOException) {
                outcome(R.string.nas_interrupted)
                null
            } catch (_: SecurityException) {
                outcome(R.string.nas_interrupted)
                null
            } catch (_: IllegalStateException) {
                // Another transfer owns the service or Android refused a foreground start.
                outcome(R.string.nas_interrupted)
                null
            } finally {
                delivery.onReceiving = null
                progress.dismiss()
                if (bound) context.unbindService(binding)
            }
        }

    private fun outcome(message: Int) {
        AlertDialog.Builder(context).setMessage(message).setPositiveButton(android.R.string.ok, null).show()
    }
}
