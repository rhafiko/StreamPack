package io.github.thibaultbee.streampack.audio

import android.media.AudioDeviceInfo
import android.media.AudioRecord
import android.os.Build
import androidx.annotation.RequiresApi
import java.io.Closeable
import java.util.concurrent.CopyOnWriteArraySet

/**
 * Opt-in control of the single StreamPack recorder in StreamTok Studio.
 * No recorder is created here. The encoder's AudioSource remains its sole owner.
 *
 * Device IDs are valid only for the current hardware connection. An application must
 * resolve its persisted selection with AudioManager before selecting it here.
 * A successful request is not proof of routing: inspect [snapshot] or listen for
 * the actual device. No user acknowledgement means a lost route remains muted.
 */
@RequiresApi(Build.VERSION_CODES.M)
object AudioCaptureControl {
    data class Snapshot(
        val requestedDeviceId: Int?,
        val actualDeviceId: Int?,
        val activeChannels: Int,
        val sampleRate: Int,
        val recording: Boolean,
        val routeBlocked: Boolean,
        val lostDeviceId: Int?
    )

    private val lock = Any()
    private val guard = AudioRouteGuard()
    private val listeners = CopyOnWriteArraySet<(Snapshot) -> Unit>()
    private var recorder: AudioRecord? = null
    private var preferred: AudioDeviceInfo? = null
    private var lastPublished: Snapshot? = null

    /**
     * Select a concrete input or null for the system default. External-first
     * automatic selection is made by Studio using its AudioManager inventory.
     */
    fun selectInput(device: AudioDeviceInfo?, acknowledgeLoss: Boolean = false): Boolean {
        if (device != null && !device.isSource) return false
        val accepted = synchronized(lock) {
            val active = recorder
            if (active != null && !active.setPreferredDevice(device)) {
                false
            } else {
                preferred = device
                guard.select(device?.id, acknowledgeLoss)
                true
            }
        }
        publish()
        return accepted
    }

    /** The actual route is null when the recorder is not recording. */
    fun snapshot(): Snapshot = synchronized(lock) { snapshotLocked() }

    /**
     * Observers run on the capture/control thread and must not block. UI consumers
     * should marshal notifications to their own thread.
     */
    fun addRouteListener(listener: (Snapshot) -> Unit): Closeable {
        listeners.add(listener)
        return Closeable { listeners.remove(listener) }
    }

    internal fun bind(source: AudioRecord) {
        synchronized(lock) {
            recorder = source
            guard.resetCapture()
            // A missing device may be rejected. The guard still requires the
            // requested actual route before any audio is allowed through.
            preferred?.let { source.setPreferredDevice(it) }
        }
        publish()
    }

    internal fun detach(source: AudioRecord) {
        synchronized(lock) {
            if (recorder !== source) return
            recorder = null
            guard.resetCapture()
        }
        publish()
    }

    internal fun captureChanged(source: AudioRecord) {
        synchronized(lock) {
            if (recorder !== source) return
            if (source.recordingState != AudioRecord.RECORDSTATE_RECORDING) guard.resetCapture()
        }
        publish()
    }

    /** Capture a route-selection generation before each encoder input read. */
    internal fun beginFrame(source: AudioRecord): AudioRouteGuard.Frame? {
        val frame = synchronized(lock) {
            if (recorder === source) guard.beginFrame(source.routedDevice?.id) else null
        }
        publish()
        return frame
    }

    /** A frame from before a route change must not enter the encoder. */
    internal fun finishFrame(source: AudioRecord, frame: AudioRouteGuard.Frame?): Boolean {
        val blocked = synchronized(lock) {
            if (recorder !== source || frame == null) {
                frame != null
            } else {
                guard.finishFrame(frame, source.routedDevice?.id)
            }
        }
        publish()
        return blocked
    }

    private fun snapshotLocked(): Snapshot {
        val active = recorder
        val recording = active?.recordingState == AudioRecord.RECORDSTATE_RECORDING
        val actual = if (recording) active?.routedDevice?.id else null
        val expected = guard.requestedDeviceId
        return Snapshot(
            requestedDeviceId = expected,
            actualDeviceId = actual,
            activeChannels = if (recording) active?.channelCount ?: 0 else 0,
            sampleRate = if (recording) active?.sampleRate ?: 0 else 0,
            recording = recording,
            routeBlocked = guard.lostDeviceId != null || (expected != null && expected != actual),
            lostDeviceId = guard.lostDeviceId
        )
    }

    private fun publish() {
        val changed = synchronized(lock) {
            val current = snapshotLocked()
            if (current == lastPublished) null else current.also { lastPublished = it }
        } ?: return
        listeners.forEach { listener ->
            // A consumer's exception must never interrupt the media encoder.
            runCatching { listener(changed) }
        }
    }
}
