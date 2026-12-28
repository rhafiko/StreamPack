# Android Audio Routing Implementation Plan

**Goal:** expose the actual streaming AudioRecord routing without opening a second recorder.

**Architecture:** A public, opt-in capture controller in the 2.6.1 core maintains the preferred input, the actual route, and a fail-closed latch. AudioSource binds/unbinds its own recorder and queries the controller after each read. Studio will map the controller to its existing AudioInput module; metering and preview capture hand-off are a separate lot.

**Tech Stack:** Kotlin 1.9.24, Android AudioRecord/AudioDeviceInfo, JUnit 4, StreamPack 2.6.1.

**Global constraints:** Keep upstream main untouched and the existing default behavior for callers that never opt in. Android API 23+ routing only. Never expose the recorder itself or open another one while broadcasting. No iOS changes.

- [x] Add JVM tests of requested/actual routing, lockout on loss, no implicit reset and explicit acknowledgement.
- [x] Implement the guard and run all guard tests.
- [x] Bind the existing recorder to the controller only for the patched source; publish actual route metadata and honor the guard before encoding every frame.
- [x] Compile changed Kotlin against the pinned upstream AAR and Android API.
- [ ] Full Android Gradle build and draft PR review against 2.6.1 base.
- [ ] After integration with Studio, verify actual Android hardware routes, silence on unplug, and reselect; then add PCM metering/idle capture hand-off.


## Adapter contract
`AudioCaptureControl.selectInput(AudioDeviceInfo?, acknowledgeLoss = false)` requests the actual StreamPack recorder route, never opens another recorder. `snapshot()` reports requested and actual connection IDs, active channels/sample rate, capture state and latched loss. `addRouteListener` delivers route transitions on capture/control threads; consumer dispatches on its own thread. Only an explicit selection should pass `acknowledgeLoss = true`. Null restores system default, while Studio resolves automatic external preference using its AudioManager inventory. A disconnected selected route remains silent until approved selection; buffers spanning a preference change are discarded. The API is for Studio's one active recorder and Android 23+. This first lot does not implement the idle/streaming level meter.

## Local verification
- Kotlin 1.9.24 compiled the changed AudioSource and two new classes against the published StreamPack 2.6.1 AAR, Android 14 API classes and AndroidX annotations.
- Six JUnit tests passed (including the red/green route-change generation test).
- No complete Android Gradle build, on-device USB/Bluetooth test, AAR publication or RTMP device validation yet.
