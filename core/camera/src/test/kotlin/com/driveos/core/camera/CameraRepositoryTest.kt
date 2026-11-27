package com.driveos.core.camera

import com.driveos.core.model.CameraFeedConfig
import com.driveos.core.model.CameraFeedState
import com.driveos.core.model.CameraFeedType
import com.driveos.core.model.DrivingState
import com.driveos.core.model.DrivingStateRepository
import com.driveos.core.model.Gear
import com.driveos.core.model.LocationAvailability
import com.driveos.core.model.SpeedSource
import com.driveos.core.model.UxRestrictions
import com.driveos.core.model.VehicleRepository
import com.driveos.core.model.VehicleState
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.junit.After
import org.junit.Test

class CameraRepositoryTest {

    private val testScope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)

    @After
    fun tearDown() {
        testScope.cancel()
    }

    @Test
    fun rtspUrlValidatorAcceptsValidRtspAndRtspsAndMasksCredentials() {
        val plain = RtspUrlValidator.validate("rtsp://192.168.1.50:554/stream1")
        assertThat(plain).isInstanceOf(RtspUrlValidator.ValidationResult.Valid::class.java)
        val validPlain = plain as RtspUrlValidator.ValidationResult.Valid
        assertThat(validPlain.normalizedUrl).isEqualTo("rtsp://192.168.1.50:554/stream1")
        assertThat(validPlain.maskedUrl).isEqualTo("rtsp://192.168.1.50:554/stream1")

        val withCreds = RtspUrlValidator.validate("RTSPS://admin:superSecret123@cam.local:322/h264?tcp=1")
        assertThat(withCreds).isInstanceOf(RtspUrlValidator.ValidationResult.Valid::class.java)
        val validCreds = withCreds as RtspUrlValidator.ValidationResult.Valid
        assertThat(validCreds.normalizedUrl).isEqualTo("rtsps://admin:superSecret123@cam.local:322/h264?tcp=1")
        assertThat(validCreds.maskedUrl).isEqualTo("rtsps://***@cam.local:322/h264?tcp=1")
        assertThat(validCreds.maskedUrl).doesNotContain("superSecret123")
        assertThat(validCreds.maskedUrl).doesNotContain("admin")

        val ipv6 = RtspUrlValidator.validate("rtsp://[::1]:8554/live")
        assertThat(ipv6).isInstanceOf(RtspUrlValidator.ValidationResult.Valid::class.java)
    }

    @Test
    fun rtspUrlValidatorRejectsBlankMalformedAndUnsafeSchemes() {
        val invalidUrls = listOf(
            "",
            "   ",
            "javascript:alert(1)",
            "file:///etc/passwd",
            "http://192.168.1.50/stream",
            "https://192.168.1.50/stream",
            "rtsp://",
            "rtsp:///nohost",
            "rtsp://192.168.1.50:99999/live",
            "rtsp://192.168.1.50:0/live",
            "rtsp://192.168.1.50/has space",
        )
        for (url in invalidUrls) {
            assertThat(RtspUrlValidator.validate(url))
                .isInstanceOf(RtspUrlValidator.ValidationResult.Invalid::class.java)
        }
    }

    @Test
    fun movingAndUnknownLockoutDashcamButAllowReverseCamera() {
        val scanner = FakeCameraScanner(
            feeds = listOf(
                CameraFeedConfig(
                    id = "usb-uvc-0",
                    label = "USB UVC Camera",
                    type = CameraFeedType.USB_UVC_EXTERNAL,
                    cameraId = "0",
                    isReverseCamera = true,
                    showGuidelines = true,
                ),
                CameraFeedConfig(
                    id = "device-back-1",
                    label = "Rear Dashcam",
                    type = CameraFeedType.DEVICE_BACK,
                    cameraId = "1",
                    isReverseCamera = false,
                    showGuidelines = false,
                ),
            ),
            permissionGranted = true,
        )
        val vehicleRepo = FakeVehicleRepo()
        val drivingRepo = FakeDrivingStateRepo(DrivingState.PARKED)
        val repo = CameraRepositoryImpl(scanner, InMemoryRtspFeedStore(), vehicleRepo, drivingRepo, testScope)

        // Select non-reverse dashcam while PARKED -> allowed
        repo.selectFeed("device-back-1")
        repo.reportStreamState(CameraFeedState.Streaming(1280, 720, 30f))
        assertThat(repo.feedState.value).isEqualTo(CameraFeedState.Streaming(1280, 720, 30f))

        // Transition to MOVING -> locked immediately
        drivingRepo.setDrivingState(DrivingState.MOVING)
        assertThat(repo.feedState.value).isInstanceOf(CameraFeedState.LockedWhileMoving::class.java)

        // Transition to UNKNOWN -> also treated as moving (locked)
        drivingRepo.setDrivingState(DrivingState.UNKNOWN)
        assertThat(repo.feedState.value).isInstanceOf(CameraFeedState.LockedWhileMoving::class.java)

        // Switch to reverse camera while MOVING -> safety-exempt bypass allowed
        drivingRepo.setDrivingState(DrivingState.MOVING)
        repo.selectFeed("usb-uvc-0")
        repo.reportStreamState(CameraFeedState.Streaming(1280, 720, 30f))
        assertThat(repo.feedState.value).isEqualTo(CameraFeedState.Streaming(1280, 720, 30f))
    }

    @Test
    fun gearReverseAutoTriggersReverseCameraAndRestoresPreviousFeed() {
        val scanner = FakeCameraScanner(
            feeds = listOf(
                CameraFeedConfig(
                    id = "device-back-1",
                    label = "Rear Dashcam",
                    type = CameraFeedType.DEVICE_BACK,
                    cameraId = "1",
                    isReverseCamera = false,
                ),
                CameraFeedConfig(
                    id = "usb-uvc-2",
                    label = "USB UVC Camera",
                    type = CameraFeedType.USB_UVC_EXTERNAL,
                    cameraId = "2",
                    isReverseCamera = true,
                ),
            ),
            permissionGranted = true,
        )
        val vehicleRepo = FakeVehicleRepo(gear = Gear.D)
        val drivingRepo = FakeDrivingStateRepo(DrivingState.MOVING)
        val repo = CameraRepositoryImpl(scanner, InMemoryRtspFeedStore(), vehicleRepo, drivingRepo, testScope)

        repo.selectFeed("device-back-1")
        assertThat(repo.activeFeed.value?.id).isEqualTo("device-back-1")
        assertThat(repo.reverseAutoTriggered.value).isFalse()

        // Shift into Reverse -> auto-triggers reverse camera
        vehicleRepo.setGear(Gear.R)
        assertThat(repo.reverseAutoTriggered.value).isTrue()
        assertThat(repo.activeFeed.value?.id).isEqualTo("usb-uvc-2")
        assertThat(repo.feedState.value).isNotInstanceOf(CameraFeedState.LockedWhileMoving::class.java)

        // Shift back to Drive -> clears reverse auto-trigger and restores previous feed
        vehicleRepo.setGear(Gear.D)
        assertThat(repo.reverseAutoTriggered.value).isFalse()
        assertThat(repo.activeFeed.value?.id).isEqualTo("device-back-1")
        assertThat(repo.feedState.value).isInstanceOf(CameraFeedState.LockedWhileMoving::class.java)
    }

    @Test
    fun addUpdateRemoveRtspFeedsAndToggleGuidelinesPersistInStore() {
        val store = InMemoryRtspFeedStore()
        val scanner = FakeCameraScanner(feeds = emptyList(), permissionGranted = true)
        val repo = CameraRepositoryImpl(scanner, store, FakeVehicleRepo(), FakeDrivingStateRepo(DrivingState.PARKED), testScope)

        // Initially no feeds -> honest Unavailable state
        assertThat(repo.availableFeeds.value).isEmpty()
        assertThat(repo.feedState.value).isInstanceOf(CameraFeedState.Unavailable::class.java)

        // Reject invalid URL
        val bad = repo.addOrUpdateRtspFeed("Bad", "javascript:alert(1)", isReverseCamera = false)
        assertThat(bad.isFailure).isTrue()
        assertThat(repo.availableFeeds.value).isEmpty()

        // Add valid RTSP reverse feed
        val added = repo.addOrUpdateRtspFeed("Backup Wi-Fi", "rtsp://192.168.1.99:554/rear", isReverseCamera = true)
        assertThat(added.isSuccess).isTrue()
        val cfg = added.getOrThrow()
        assertThat(cfg.label).isEqualTo("Backup Wi-Fi")
        assertThat(cfg.isReverseCamera).isTrue()
        assertThat(cfg.showGuidelines).isTrue()
        assertThat(repo.availableFeeds.value).hasSize(1)
        assertThat(repo.activeFeed.value?.id).isEqualTo(cfg.id)

        // Toggle guidelines off and confirm persisted
        repo.toggleGuidelines()
        assertThat(repo.activeFeed.value?.showGuidelines).isFalse()
        assertThat(store.load().single().showGuidelines).isFalse()

        // Serialization round-trip check
        val serialized = SharedPrefsRtspFeedStore.serialize(store.load())
        val deserialized = SharedPrefsRtspFeedStore.deserialize(serialized)
        assertThat(deserialized).isEqualTo(store.load())

        // Remove RTSP feed -> back to Unavailable
        repo.removeRtspFeed(cfg.id)
        assertThat(repo.availableFeeds.value).isEmpty()
        assertThat(repo.activeFeed.value).isNull()
        assertThat(repo.feedState.value).isInstanceOf(CameraFeedState.Unavailable::class.java)
    }

    @Test
    fun missingCameraPermissionEmitsUnavailableForCamera2Feeds() {
        val scanner = FakeCameraScanner(
            feeds = listOf(
                CameraFeedConfig(
                    id = "usb-uvc-0",
                    label = "USB UVC Camera",
                    type = CameraFeedType.USB_UVC_EXTERNAL,
                    cameraId = "0",
                    isReverseCamera = true,
                ),
            ),
            permissionGranted = false,
        )
        val repo = CameraRepositoryImpl(
            scanner = scanner,
            rtspStore = InMemoryRtspFeedStore(),
            vehicleRepository = FakeVehicleRepo(),
            drivingStateRepository = FakeDrivingStateRepo(DrivingState.PARKED),
            appScope = testScope,
        )

        assertThat(repo.feedState.value).isInstanceOf(CameraFeedState.Unavailable::class.java)
        assertThat((repo.feedState.value as CameraFeedState.Unavailable).reason).contains("permission")

        // Grant permission and refresh -> transitions out of Unavailable
        scanner.permissionGranted = true
        repo.refreshCameras()
        assertThat(repo.feedState.value).isEqualTo(CameraFeedState.Connecting)
    }

    private class FakeCameraScanner(
        var feeds: List<CameraFeedConfig>,
        var permissionGranted: Boolean,
    ) : CameraHardwareScanner {
        override fun discover(): List<CameraFeedConfig> = feeds
        override fun hasCameraPermission(): Boolean = permissionGranted
    }

    private class InMemoryRtspFeedStore : RtspFeedStore {
        private var stored: List<CameraFeedConfig> = emptyList()
        override fun load(): List<CameraFeedConfig> = stored
        override fun save(feeds: List<CameraFeedConfig>) {
            stored = feeds
        }
    }

    private class FakeVehicleRepo(gear: Gear = Gear.P) : VehicleRepository {
        private val _vehicleState = MutableStateFlow(
            VehicleState(
                speedKph = 0f,
                speedSource = SpeedSource.GPS,
                gear = gear,
                gearInferred = false,
                headingDeg = 0f,
                location = null,
                accuracyM = null,
                timestampMs = 1L,
            ),
        )
        override val vehicleState: StateFlow<VehicleState> = _vehicleState
        override val locationAvailability: StateFlow<LocationAvailability> =
            MutableStateFlow(LocationAvailability.AVAILABLE)

        override fun onPermissionsChanged() = Unit

        fun setGear(gear: Gear) {
            _vehicleState.value = _vehicleState.value.copy(gear = gear)
        }
    }

    private class FakeDrivingStateRepo(initial: DrivingState) : DrivingStateRepository {
        private val _driving = MutableStateFlow(initial)
        private val _ux = MutableStateFlow(UxRestrictions.forState(initial))
        override val drivingState: StateFlow<DrivingState> = _driving
        override val uxRestrictions: StateFlow<UxRestrictions> = _ux

        fun setDrivingState(state: DrivingState) {
            _driving.value = state
            _ux.value = UxRestrictions.forState(state)
        }
    }
}
