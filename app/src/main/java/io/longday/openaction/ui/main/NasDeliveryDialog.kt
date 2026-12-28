package io.longday.openaction.ui.main

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.net.Uri
import android.os.IBinder
import android.text.InputType
import android.widget.ArrayAdapter
import android.widget.EditText
import android.widget.ListView
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import io.longday.openaction.R
import io.longday.openaction.nas.NasDelivery
import io.longday.openaction.nas.NasSelection
import io.longday.openaction.nas.NasTransferService
import io.longday.openaction.nas.NasWifiScan
import io.longday.openaction.nas.phoneFirst
import io.longday.openaction.net.HttpClient
import java.io.IOException
import kotlin.coroutines.resume
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.job
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Camera delivery to this phone: setup, a separate confirmation to send, progress and the outcome.
 * Not offered in Files: downloads the phone starts use the camera connection directly, without SMB.
 */
internal class NasDeliveryDialog(private val context: Context) {
    private suspend fun ask(title: Int, message: String, accept: Int): Boolean = suspendCancellableCoroutine { result ->
        val dialog = AlertDialog.Builder(context)
            .setTitle(title)
            .setMessage(message)
            .setPositiveButton(accept) { _, _ -> result.resume(true) }
            .setNegativeButton(R.string.cancel) { _, _ -> result.resume(false) }
            .setOnCancelListener { result.resume(false) }
            .show()
        // A stray tap must not discard a finished camera setup.
        dialog.setCanceledOnTouchOutside(false)
        result.invokeOnCancellation { dialog.dismiss() }
    }

    private suspend fun choose(found: List<NasWifiScan.Network>): NasSelection? {
        val phone = context.currentSsid()
        val entries = found.phoneFirst(phone)
        val listed = entries.first().ssid.decodeToString() == phone
        val entry = suspendCancellableCoroutine<NasWifiScan.Network?> { result ->
            // An alert cannot show both a message and items, so the hint is the list header.
            val padding = (24 * context.resources.displayMetrics.density).toInt()
            val hint = TextView(context).apply {
                text = if (listed || phone == null) context.getString(R.string.nas_same_lan)
                    else context.getString(R.string.nas_not_listed, phone)
                setPadding(padding, padding / 2, padding, padding / 2)
            }
            val names = entries.mapIndexed { index, network ->
                val name = network.ssid.decodeToString()
                if (listed && index == 0) context.getString(R.string.nas_phone_network, name) else name
            }
            val list = ListView(context).apply {
                addHeaderView(hint, null, false)
                adapter = ArrayAdapter(context, android.R.layout.simple_list_item_1, names)
            }
            val dialog = AlertDialog.Builder(context)
                .setTitle(R.string.nas_choose)
                .setView(list)
                .setNegativeButton(R.string.cancel) { _, _ -> result.resume(null) }
                .setOnCancelListener { result.resume(null) }
                .show()
            dialog.setCanceledOnTouchOutside(false)
            list.setOnItemClickListener { _, _, position, _ ->
                list.onItemClickListener = null
                dialog.dismiss()
                result.resume(entries[position - list.headerViewsCount])
            }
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
                .setPositiveButton(R.string.nas_connect) { _, _ ->
                    val bytes = password.text.toString().encodeToByteArray()
                    password.text.clear()
                    result.resume(NasSelection(entry, bytes)) { _, selection, _ -> selection?.password?.fill(0) }
                }
                .setNegativeButton(R.string.cancel) { _, _ -> result.resume(null) }
                .setOnCancelListener { result.resume(null) }
                .setOnDismissListener { password.text.clear() }
                .show()
            dialog.setCanceledOnTouchOutside(false)
            result.invokeOnCancellation { dialog.dismiss() }
        }
    }

    /** Called from the Files lifecycle. Losing the screen must not cancel an accepted foreground job. */
    suspend fun receive(
        connection: ConnectionCoordinator, delivery: NasDelivery, http: HttpClient, prepare: (ArrayList<Uri>) -> Unit,
    ) {
        withContext(Dispatchers.Main.immediate) {
            val name = delivery.file.name
            if (!ask(R.string.nas_title, "$name\n\n${context.getString(R.string.nas_notice)}", R.string.nas_setup)) {
                return@withContext
            }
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
                .setNegativeButton(R.string.cancel, null)
                .show()
            fun step(message: Int) = progress.setMessage(context.getString(message))
            // Stay visible until the camera is restored. The default listener would dismiss.
            progress.getButton(AlertDialog.BUTTON_NEGATIVE).setOnClickListener {
                it.isEnabled = false
                delivery.onReceiving = null
                step(R.string.nas_stopping)
                active?.cancel() ?: owner.cancel()
            }
            // Service callbacks run on its own scope, but these dialogs belong to the screen.
            suspend fun <T> onScreen(next: Int, declined: T, dialog: suspend () -> T): T {
                if (!owner.isActive) return declined
                val answer = async { dialog() }
                val value = try { answer.await() } finally { answer.cancel() }
                step(if (value == declined) R.string.nas_stopping else next)
                return value
            }
            var bound = false
            try {
                bound = context.bindService(Intent(context, NasTransferService::class.java), binding, Context.BIND_AUTO_CREATE)
                if (!bound) throw IOException("Cannot bind receiver")
                val control = withTimeoutOrNull(5000) { ready.await() } ?: throw IOException("Receiver unavailable")
                connection.beginNas(control, delivery, http,
                    choose = { entries -> onScreen(R.string.nas_joining, null) { choose(entries) } },
                    confirmSend = {
                        onScreen(R.string.nas_receiving, false) {
                            ask(R.string.nas_ready, context.getString(R.string.nas_ready_notice, name), R.string.nas_send)
                        }
                    },
                ) { uri, failure -> done.complete(uri to failure) }
                active = control
                step(R.string.nas_connecting)
                delivery.onReceiving = { step(R.string.nas_receiving) }
                val (uri, failure) = done.await()
                if (uri == null) interrupted(failure)
                else AlertDialog.Builder(context)
                    .setMessage(if (failure != null) R.string.nas_cleanup else R.string.nas_saved)
                    .setPositiveButton(android.R.string.ok, null)
                    .setNeutralButton(R.string.gallery_prepare) { _, _ -> prepare(arrayListOf(uri)) }
                    .show()
            } catch (_: IOException) {
                interrupted(null)
            } catch (_: SecurityException) {
                interrupted(null)
            } catch (e: IllegalStateException) {
                // CancellationException extends this and must still end a closed screen.
                if (e is CancellationException) throw e
                // Another transfer owns the service or Android refused a foreground start.
                interrupted(null)
            } finally {
                delivery.onReceiving = null
                progress.dismiss()
                if (bound) context.unbindService(binding)
            }
        }
    }

    private fun interrupted(failure: NasTransferService.Failure?) {
        val reason = when (failure) {
            NasTransferService.Failure.NETWORK -> R.string.nas_fail_network
            NasTransferService.Failure.RECEIVER -> R.string.nas_fail_receiver
            NasTransferService.Failure.STORAGE -> R.string.nas_fail_storage
            NasTransferService.Failure.CAMERA -> R.string.nas_fail_camera
            NasTransferService.Failure.SCAN -> R.string.nas_fail_scan
            NasTransferService.Failure.JOIN -> R.string.nas_fail_join
            NasTransferService.Failure.EXPIRED -> R.string.nas_fail_expired
            NasTransferService.Failure.CANCELLED, null -> null
        }
        val retry = context.getString(R.string.nas_interrupted)
        AlertDialog.Builder(context)
            .setMessage(reason?.let { "${context.getString(it)}\n\n$retry" } ?: retry)
            .setPositiveButton(android.R.string.ok, null)
            .show()
    }
}
