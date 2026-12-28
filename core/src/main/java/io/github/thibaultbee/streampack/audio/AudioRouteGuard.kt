package io.github.thibaultbee.streampack.audio

/**
 * Pure state machine for one audio capture. Access is serialized by AudioCaptureControl.
 * A desired route is never considered applied until the recorder reports it.
 */
internal class AudioRouteGuard {
    private var preferredId: Int? = null
    private var routeConfirmed = false
    private var generation = 0L

    data class Frame(val generation: Long, val blocked: Boolean)
    var lostDeviceId: Int? = null
        private set

    val requestedDeviceId: Int?
        get() = preferredId

    fun select(deviceId: Int?, acknowledgeLoss: Boolean) {
        if (preferredId != deviceId || acknowledgeLoss) {
            routeConfirmed = false
            generation++
        }
        preferredId = deviceId
        if (acknowledgeLoss) lostDeviceId = null
    }

    fun resetCapture() {
        routeConfirmed = false
        generation++
    }

    fun beginFrame(actualDeviceId: Int?): Frame =
        Frame(generation, shouldSilence(actualDeviceId))

    fun finishFrame(frame: Frame, actualDeviceId: Int?): Boolean {
        val blocked = shouldSilence(actualDeviceId)
        return frame.blocked || frame.generation != generation || blocked
    }

    fun shouldSilence(actualDeviceId: Int?): Boolean {
        if (lostDeviceId != null) return true
        val expected = preferredId ?: return false
        if (actualDeviceId == expected) {
            routeConfirmed = true
            return false
        }
        if (routeConfirmed) lostDeviceId = expected
        return true
    }
}
