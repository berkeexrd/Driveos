package com.driveos.app

import android.app.Application
import android.app.NotificationManager
import android.content.ComponentName
import android.content.pm.ActivityInfo
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import androidx.test.core.app.ApplicationProvider
import com.driveos.app.di.AppProjectionModule
import com.driveos.app.nav.NavigationForegroundService
import com.google.common.truth.Truth.assertThat
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * Host Robolectric verification of `:app` wiring, manifest contracts (ADR-003/ADR-107/COMPLIANCE),
 * [AppProjectionModule], and [NavigationForegroundService] intents & notification channel.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class AppWiringTest {

    @Test
    fun projectionContentProviderBindingIsNonNull() {
        val provider = AppProjectionModule.provideProjectionContentProvider()
        assertThat(provider).isNotNull()
    }

    @Test
    fun mainActivityManifestHandlesAllConfigChangesWithoutRecreation() {
        val context = ApplicationProvider.getApplicationContext<Application>()
        val info = context.packageManager.getActivityInfo(
            ComponentName(context, MainActivity::class.java),
            PackageManager.GET_META_DATA,
        )
        val requiredFlags = ActivityInfo.CONFIG_ORIENTATION or
            ActivityInfo.CONFIG_SCREEN_SIZE or
            ActivityInfo.CONFIG_SCREEN_LAYOUT or
            ActivityInfo.CONFIG_SMALLEST_SCREEN_SIZE or
            ActivityInfo.CONFIG_DENSITY or
            ActivityInfo.CONFIG_KEYBOARD or
            ActivityInfo.CONFIG_KEYBOARD_HIDDEN or
            ActivityInfo.CONFIG_NAVIGATION or
            ActivityInfo.CONFIG_UI_MODE or
            ActivityInfo.CONFIG_FONT_SCALE or
            ActivityInfo.CONFIG_LAYOUT_DIRECTION or
            ActivityInfo.CONFIG_LOCALE

        assertThat(info.configChanges and requiredFlags).isEqualTo(requiredFlags)
        assertThat(info.exported).isTrue()
        assertThat(info.launchMode).isEqualTo(ActivityInfo.LAUNCH_SINGLE_TASK)
    }

    @Test
    fun applicationManifestEnforcesLowMemoryAndPrivacyDefaults() {
        val context = ApplicationProvider.getApplicationContext<Application>()
        val appInfo = context.applicationInfo
        assertThat(appInfo.flags and ApplicationInfo.FLAG_LARGE_HEAP).isEqualTo(0)
        assertThat(appInfo.flags and ApplicationInfo.FLAG_ALLOW_BACKUP).isEqualTo(0)
    }

    @Test
    fun navigationForegroundServiceManifestIsPrivateLocationFgs() {
        val context = ApplicationProvider.getApplicationContext<Application>()
        val serviceInfo = context.packageManager.getServiceInfo(
            ComponentName(context, NavigationForegroundService::class.java),
            0,
        )
        assertThat(serviceInfo.exported).isFalse()
        assertThat(serviceInfo.foregroundServiceType and ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION)
            .isEqualTo(ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION)
    }

    @Test
    fun navigationForegroundServiceStartAndStopDispatchExpectedIntents() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val shadowApp = shadowOf(app)

        NavigationForegroundService.start(app)
        val started = shadowApp.nextStartedService
        assertThat(started).isNotNull()
        assertThat(started.component?.className).isEqualTo(NavigationForegroundService::class.java.name)

        NavigationForegroundService.stop(app)
        val stopped = shadowApp.nextStoppedService
        assertThat(stopped).isNotNull()
        assertThat(stopped.component?.className).isEqualTo(NavigationForegroundService::class.java.name)
    }

    @Test
    fun navigationForegroundServiceOnCreateRegistersLowImportanceChannel() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val controller = Robolectric.buildService(NavigationForegroundService::class.java)
        controller.create()

        val nm = app.getSystemService(NotificationManager::class.java)
        val channel = nm.getNotificationChannel("driveos_navigation")
        assertThat(channel).isNotNull()
        assertThat(channel.importance).isEqualTo(NotificationManager.IMPORTANCE_LOW)
        assertThat(channel.canShowBadge()).isFalse()

        controller.destroy()
    }
}
