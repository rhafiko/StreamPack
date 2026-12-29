package io.github.thibaultbee.streampack.audio

import android.media.AudioDeviceInfo
import android.media.AudioFormat
import android.media.AudioRecord
import android.os.Build
import android.util.Log
import androidx.annotation.RequiresApi
import java.io.Closeable
import java.nio.ByteBuffer
import java.util.concurrent.CopyOnWriteArraySet

/**
 * Opt-in control of the single StreamPack recorder in StreamTok Studio.
 * The encoder's AudioSource owns the streaming recorder. Preview metering
 * owns a separate recorder only while streaming is not requested; ownership
 * is explicitly handed off before the encoder starts.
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
    private val meterOperations = Any()
    private val guard = AudioRouteGuard()
    private val listeners = CopyOnWriteArraySet<(Snapshot) -> Unit>()
    private var recorder: AudioRecord? = null
    private var preferred: AudioDeviceInfo? = null
    private var lastPublished: Snapshot? = null
    private var idleRecorder: AudioRecord? = null
    private var levelMeter: PcmLevelMeter? = null
    private var levelListener: ((AudioLevels) -> Unit)? = null
    private val coordinator = MeterCaptureCoordinator { openIdleCapture() }

    fun startMetering(intervalMs: Int, listener: (AudioLevels) -> Unit) = synchronized(meterOperations) {
        synchronized(lock) {
            levelMeter = PcmLevelMeter(intervalMs)
            levelListener = listener
        }
        try {
            coordinator.startMetering()
        } catch (error: Exception) {
            synchronized(lock) {
                levelMeter = null
                levelListener = null
            }
            runCatching { coordinator.stopMetering() }
            throw error
        }
    }

    fun stopMetering() = synchronized(meterOperations) {
        synchronized(lock) {
            levelMeter = null
            levelListener = null
        }
        coordinator.stopMetering()
    }

    private fun openIdleCapture(): Closeable = IdleAudioCapture.open(
        preferred = synchronized(lock) { preferred },
        onAttach = { source ->
            synchronized(lock) {
                idleRecorder = source
                // A selection may have changed while AudioRecord was initialized.
                source.setPreferredDevice(preferred)
                resetCaptureLocked()
            }
            publish()
        },
        onDetach = { source ->
            synchronized(lock) {
                if (idleRecorder === source) {
                    idleRecorder = null
                    resetCaptureLocked()
                }
            }
            publish()
        },
        beginFrame = ::beginFrame,
        onFrame = { source, bytes, length, route ->
            val blocked = finishFrame(source, route)
            reportPcm(source, bytes, length, blocked)
        }
    )

    internal fun beforeStreamStart(source: AudioRecord) {
        if (synchronized(lock) { recorder === source }) {
            // Throws if the blocking preview reader cannot be stopped. Never
            // allow both recorders to start simultaneously.
            coordinator.beforeStreamStart()
            synchronized(lock) { resetCaptureLocked() }
        }
    }

    internal fun afterStreamStop(source: AudioRecord) {
        if (synchronized(lock) { recorder === source }) {
            synchronized(lock) { resetCaptureLocked() }
            // Meter failure after an otherwise successful RTMP stop must not
            // turn the stream stop into an error.
            runCatching { coordinator.afterStreamStop() }
                .onFailure { Log.w("AudioCaptureControl", "Preview meter could not resume", it) }
        }
    }

    internal fun reportPcm(source: AudioRecord, buffer: ByteBuffer, length: Int, blocked: Boolean) {
        val report = synchronized(lock) {
            if (source !== activeRecorderLocked()) return
            val listener = levelListener ?: return
            val meter = levelMeter ?: return
            val invalidFormat = source.audioFormat != AudioFormat.ENCODING_PCM_16BIT
            meter.offer(buffer, length, source.channelCount, blocked || invalidFormat, System.nanoTime())
                ?.let { listener to it }
        } ?: return
        runCatching { report.first(report.second) }
    }

    /**
     * Select a concrete input or null for the system default. External-first
     * automatic selection is made by Studio using its AudioManager inventory.
     */
    fun selectInput(device: AudioDeviceInfo?, acknowledgeLoss: Boolean = false): Boolean {
        if (device != null && !device.isSource) return false
        val accepted = synchronized(lock) {
            val targets = listOfNotNull(recorder, idleRecorder).distinct()
            val changed = mutableListOf<AudioRecord>()
            var applied = true
            for (target in targets) {
                if (!target.setPreferredDevice(device)) {
                    applied = false
                    break
                }
                changed.add(target)
            }
            if (!applied) {
                changed.forEach { it.setPreferredDevice(preferred) }
                false
            } else {
                preferred = device
                guard.select(device?.id, acknowledgeLoss)
                levelMeter?.reset()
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
            resetCaptureLocked()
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
            resetCaptureLocked()
        }
        publish()
    }

    internal fun captureChanged(source: AudioRecord) {
        synchronized(lock) {
            if (recorder !== source) return
            if (source.recordingState != AudioRecord.RECORDSTATE_RECORDING) resetCaptureLocked()
        }
        publish()
    }

    /** Capture a route-selection generation before each encoder input read. */
    internal fun beginFrame(source: AudioRecord): AudioRouteGuard.Frame? {
        val frame = synchronized(lock) {
            if (activeRecorderLocked() === source) guard.beginFrame(source.routedDevice?.id) else null
        }
        publish()
        return frame
    }

    /** A frame from before a route change must not enter the encoder. */
    internal fun finishFrame(source: AudioRecord, frame: AudioRouteGuard.Frame?): Boolean {
        val blocked = synchronized(lock) {
            if (activeRecorderLocked() !== source || frame == null) {
                frame != null
            } else {
                guard.finishFrame(frame, source.routedDevice?.id)
            }
        }
        publish()
        return blocked
    }

    private fun resetCaptureLocked() {
        guard.resetCapture()
        levelMeter?.reset()
    }

    private fun activeRecorderLocked(): AudioRecord? =
        if (recorder?.recordingState == AudioRecord.RECORDSTATE_RECORDING) recorder else idleRecorder

    private fun snapshotLocked(): Snapshot {
        val active = activeRecorderLocked()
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
