package io.github.thibaultbee.streampack.audio

import android.media.AudioDeviceInfo
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.Build
import androidx.annotation.RequiresApi
import java.io.Closeable
import java.nio.ByteBuffer

/** Preview-only recorder; its close is synchronous before RTMP takes ownership. */
@RequiresApi(Build.VERSION_CODES.M)
internal class IdleAudioCapture private constructor(
    private val record: AudioRecord,
    private val bufferSize: Int,
    private val onDetach: (AudioRecord) -> Unit
) : Closeable {
    @Volatile private var running = true
    private var reader: Thread? = null
    private var closed = false

    private fun startReader(onFrame: (AudioRecord, ByteBuffer, Int, AudioRouteGuard.Frame?) -> Unit,
                            beginFrame: (AudioRecord) -> AudioRouteGuard.Frame?) {
        reader = Thread({
            val buffer = ByteBuffer.allocateDirect(bufferSize)
            try {
                while (running) {
                    buffer.clear()
                    val route = beginFrame(record)
                    val bytes = record.read(buffer, buffer.capacity())
                    if (!running || bytes < 0) break
                    if (bytes > 0) onFrame(record, buffer, bytes, route)
                }
            } finally {
                running = false
                runCatching {
                    if (record.recordingState == AudioRecord.RECORDSTATE_RECORDING) record.stop()
                }
            }
        }, "StreamTokAudioPreview").also { it.start() }
    }

    override fun close() {
        if (closed) return
        running = false
        // Stop unblocks blocking AudioRecord.read. Do not release or hand off
        // until its reader actually terminates.
        runCatching { if (record.recordingState == AudioRecord.RECORDSTATE_RECORDING) record.stop() }
        reader?.join(1500)
        check(reader?.isAlive != true) { "Preview audio capture did not stop; RTMP start refused" }
        onDetach(record)
        record.release()
        closed = true
    }

    companion object {
        fun open(
            preferred: AudioDeviceInfo?,
            onAttach: (AudioRecord) -> Unit,
            onDetach: (AudioRecord) -> Unit,
            beginFrame: (AudioRecord) -> AudioRouteGuard.Frame?,
            onFrame: (AudioRecord, ByteBuffer, Int, AudioRouteGuard.Frame?) -> Unit
        ): IdleAudioCapture {
            var failure: Exception? = null
            for (channels in listOf(AudioFormat.CHANNEL_IN_STEREO, AudioFormat.CHANNEL_IN_MONO)) {
                var record: AudioRecord? = null
                try {
                    val bufferSize = AudioRecord.getMinBufferSize(44100, channels, AudioFormat.ENCODING_PCM_16BIT)
                    require(bufferSize > 0) { "Unsupported preview audio format" }
                    val size = maxOf(bufferSize, 4096)
                    val instance = AudioRecord(MediaRecorder.AudioSource.DEFAULT, 44100, channels,
                        AudioFormat.ENCODING_PCM_16BIT, size)
                    record = instance
                    check(instance.state == AudioRecord.STATE_INITIALIZED) { "Preview recorder initialization failed" }
                    if (preferred != null) check(instance.setPreferredDevice(preferred)) { "Preview input rejected" }
                    instance.startRecording()
                    check(instance.recordingState == AudioRecord.RECORDSTATE_RECORDING) { "Preview recording failed" }
                    onAttach(instance)
                    return IdleAudioCapture(instance, size, onDetach).also { it.startReader(onFrame, beginFrame) }
                } catch (error: Exception) {
                    failure = error
                    record?.let {
                        onDetach(it)
                        runCatching { if (it.recordingState == AudioRecord.RECORDSTATE_RECORDING) it.stop() }
                        it.release()
                    }
                }
            }
            throw IllegalStateException("Unable to start preview audio capture", failure)
        }
    }
}
