package com.driveos.core.camera

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.hardware.camera2.CameraAccessException
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.os.Build
import android.util.Log
import androidx.core.content.ContextCompat
import com.driveos.core.model.CameraFeedConfig
import com.driveos.core.model.CameraFeedType

/** Hardware discovery + permission seam so [CameraRepositoryImpl] can be unit-tested cleanly. */
interface CameraHardwareScanner {
    fun discover(): List<CameraFeedConfig>
    fun hasCameraPermission(): Boolean
}

/**
 * Discovers external USB UVC cameras (`LENS_FACING_EXTERNAL`, API 28+) and integrated rear cameras
 * (`LENS_FACING_BACK`) via Android's Camera2 [CameraManager].
 *
 * Handles missing camera hardware, revoked permissions, and [CameraAccessException] gracefully.
 */
class Camera2Discovery(
    private val context: Context,
) : CameraHardwareScanner {

    override fun hasCameraPermission(): Boolean =
        ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED

    override fun discover(): List<CameraFeedConfig> {
        val manager = context.getSystemService(Context.CAMERA_SERVICE) as? CameraManager ?: return emptyList()
        val cameraIds = try {
            manager.cameraIdList
        } catch (e: CameraAccessException) {
            Log.w(TAG, "Unable to enumerate Camera2 devices: ${e.message}")
            return emptyList()
        } catch (e: SecurityException) {
            Log.w(TAG, "Camera2 enumeration denied: ${e.message}")
            return emptyList()
        } catch (e: RuntimeException) {
            Log.w(TAG, "Camera2 enumeration error: ${e.message}")
            return emptyList()
        }

        val externalFeeds = mutableListOf<CameraFeedConfig>()
        val backFeeds = mutableListOf<CameraFeedConfig>()

        for (id in cameraIds) {
            val facing = try {
                manager.getCameraCharacteristics(id).get(CameraCharacteristics.LENS_FACING)
            } catch (e: CameraAccessException) {
                Log.w(TAG, "Skipping camera $id: ${e.message}")
                null
            } catch (e: IllegalArgumentException) {
                Log.w(TAG, "Skipping invalid camera $id: ${e.message}")
                null
            } catch (e: SecurityException) {
                Log.w(TAG, "Skipping restricted camera $id: ${e.message}")
                null
            } ?: continue

            when {
                Build.VERSION.SDK_INT >= Build.VERSION_CODES.P &&
                    facing == CameraCharacteristics.LENS_FACING_EXTERNAL -> {
                    val idx = externalFeeds.size + 1
                    val label = if (idx == 1) {
                        context.getString(R.string.camera_label_usb_uvc)
                    } else {
                        context.getString(R.string.camera_label_usb_uvc_numbered, idx)
                    }
                    externalFeeds += CameraFeedConfig(
                        id = "usb-uvc-$id",
                        label = label,
                        type = CameraFeedType.USB_UVC_EXTERNAL,
                        cameraId = id,
                        rtspUrl = null,
                        isReverseCamera = true,
                        showGuidelines = true,
                    )
                }

                facing == CameraCharacteristics.LENS_FACING_BACK -> {
                    val idx = backFeeds.size + 1
                    val label = if (idx == 1) {
                        context.getString(R.string.camera_label_rear_dashcam)
                    } else {
                        context.getString(R.string.camera_label_rear_dashcam_numbered, idx)
                    }
                    backFeeds += CameraFeedConfig(
                        id = "device-back-$id",
                        label = label,
                        type = CameraFeedType.DEVICE_BACK,
                        cameraId = id,
                        rtspUrl = null,
                        isReverseCamera = false,
                        showGuidelines = false,
                    )
                }
            }
        }

        // Prefer external USB UVC reverse cameras first, then integrated rear dashcams.
        return externalFeeds + backFeeds
    }

    companion object {
        private const val TAG = "DriveOsCamera2Discovery"
    }
}
