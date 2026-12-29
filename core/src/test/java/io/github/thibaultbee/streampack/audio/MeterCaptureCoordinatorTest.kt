package io.github.thibaultbee.streampack.audio

import java.io.Closeable
import org.junit.Assert.*
import org.junit.Test

class MeterCaptureCoordinatorTest {
    @Test fun releasesIdleCaptureBeforeStreamAndResumesOnlyWithSubscribers() {
        val log = mutableListOf<String>()
        val c = MeterCaptureCoordinator {
            log.add("idle:start")
            Closeable { log.add("idle:stop") }
        }
        c.startMetering()
        c.beforeStreamStart()
        log.add("stream:start")
        c.startMetering()
        log.add("stream:stop")
        c.afterStreamStop()
        c.stopMetering()
        assertEquals(listOf("idle:start","idle:stop","stream:start","stream:stop","idle:start","idle:stop"), log)
    }

    @Test fun stoppingMeterWhileStreamingNeverOpensAnIdleRecorder() {
        var starts = 0
        val c = MeterCaptureCoordinator { starts++; Closeable {} }
        c.beforeStreamStart()
        c.startMetering()
        c.stopMetering()
        c.afterStreamStop()
        assertEquals(0, starts)
    }

    @Test fun failedIdleShutdownRefusesHandoff() {
        val c = MeterCaptureCoordinator { Closeable { error("idle stop timed out") } }
        c.startMetering()
        assertThrows(IllegalStateException::class.java) { c.beforeStreamStart() }
    }
}
