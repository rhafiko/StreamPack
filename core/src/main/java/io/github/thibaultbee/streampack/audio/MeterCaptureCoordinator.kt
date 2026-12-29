package io.github.thibaultbee.streampack.audio

import java.io.Closeable

/**
 * Serializes recorder ownership. A failed preview close forbids stream startup;
 * the caller can retry the close, but must never start two recorders together.
 */
internal class MeterCaptureCoordinator(private val openIdle: () -> Closeable) {
    private var wanted = false
    private var streamRequested = false
    private var idle: Closeable? = null

    @Synchronized fun startMetering() {
        wanted = true
        reconcile()
    }

    @Synchronized fun stopMetering() {
        wanted = false
        reconcile()
    }

    @Synchronized fun beforeStreamStart() {
        streamRequested = true
        reconcile()
    }

    @Synchronized fun afterStreamStop() {
        streamRequested = false
        reconcile()
    }

    private fun reconcile() {
        if (streamRequested || !wanted) {
            // Keep the reference until close succeeds, so a failure can be retried.
            idle?.close()
            idle = null
        } else if (idle == null) {
            idle = openIdle()
        }
    }
}
