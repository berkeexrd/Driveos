package com.driveos.feature.carapp

import android.content.pm.ApplicationInfo
import androidx.car.app.CarAppService
import androidx.car.app.Session
import androidx.car.app.validation.HostValidator

/**
 * Mode D entry point for Android Auto hosts (`:app`) and Android Automotive OS (`:automotive`).
 *
 * - Debuggable builds use [HostValidator.ALLOW_ALL_HOSTS_VALIDATOR] for Desktop Head Unit (DHU) testing.
 * - Release builds enforce [R.array.hosts_allowlist] via [HostValidator.Builder].
 */
class DriveOsCarAppService : CarAppService() {

    override fun createHostValidator(): HostValidator {
        val isDebuggable = (applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0
        return if (isDebuggable) {
            HostValidator.ALLOW_ALL_HOSTS_VALIDATOR
        } else {
            HostValidator.Builder(applicationContext)
                .addAllowedHosts(R.array.hosts_allowlist)
                .build()
        }
    }

    override fun onCreateSession(): Session =
        DriveOsCarSession(depsProvider = { CarAppDependencies.from(applicationContext) })
}
