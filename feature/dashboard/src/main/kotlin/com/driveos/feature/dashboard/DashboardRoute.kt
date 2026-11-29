package com.driveos.feature.dashboard

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.drawable.Drawable
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.core.app.ActivityCompat
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.driveos.core.adaptive.AdaptiveLayoutHost
import com.driveos.core.designsystem.component.DriveButton
import com.driveos.core.designsystem.component.DriveButtonStyle
import com.driveos.core.designsystem.icon.DriveGlyph
import com.driveos.core.designsystem.theme.DriveTheme
import com.driveos.core.model.ImportMode
import com.driveos.core.model.VehicleInputAction
import com.driveos.core.projection.ui.ProjectionReceiverScreen
import com.driveos.core.projection.ui.ProjectionSourceScreen
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Entry point of the adaptive dashboard (all 5 layout modes, 7 dock destinations, customization engine,
 * live camera viewer, Mode B projection source/sink, voice assistant, smart notification filter,
 * third-party widgets, rotary/D-pad focus routing, SAF backup export/import, and launcher app grid).
 *
 * Public signature preserved for `:app` (`MainActivity` & `AppProjectionModule`).
 */
@Composable
fun DashboardRoute(modifier: Modifier = Modifier) {
    val viewModel: DashboardViewModel = hiltViewModel()
    val projectionHostViewModel: ProjectionHostViewModel = hiltViewModel()
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val focusManager = LocalFocusManager.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val coroutineScope = rememberCoroutineScope()
    val requestMediaProjectionConsent = LocalMediaProjectionRequester.current
    val projectionAutoOpenSignal = LocalProjectionAutoOpenSignal.current

    // Live runtime permission snapshot + in-app permission requester (avoids forcing users into Xiaomi App Info).
    var permissionsState by remember(context) { mutableStateOf(AppPermissionsState.from(context)) }
    val requestedOnce = remember { mutableSetOf<String>() }
    var pendingVoiceAfterMic by remember { mutableStateOf(false) }

    val runtimePermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestMultiplePermissions(),
    ) {
        val updated = AppPermissionsState.from(context)
        permissionsState = updated
        viewModel.onResume()
        if (pendingVoiceAfterMic) {
            pendingVoiceAfterMic = false
            if (updated.microphoneGranted) {
                viewModel.onEvent(DashboardEvent.TriggerVoice)
            }
        }
    }

    val requestPermissionGroup: (PermissionGroup) -> Unit = { group ->
        val current = AppPermissionsState.from(context)
        permissionsState = current
        val toRequest = AppPermissionsState.permissionsFor(group, current)
        if (toRequest.isNotEmpty()) {
            val activity = context.findActivity()
            val allPermanentlyDenied = activity != null && toRequest.all { perm ->
                perm in requestedOnce && !ActivityCompat.shouldShowRequestPermissionRationale(activity, perm)
            }
            if (allPermanentlyDenied) {
                openAppDetailsSettings(context)
                viewModel.onEvent(
                    DashboardEvent.ReportBackupMessage(context.getString(R.string.perm_banner_open_settings)),
                )
            } else {
                requestedOnce.addAll(toRequest)
                runtimePermissionLauncher.launch(toRequest)
            }
        }
    }

    // Auto-open Mode B Projection Source when USB AOA accessory attach intent arrives.
    LaunchedEffect(projectionAutoOpenSignal, viewModel) {
        projectionAutoOpenSignal.collect { count ->
            if (count > 0) {
                viewModel.onEvent(DashboardEvent.OpenProjection(ProjectionOverlayMode.SOURCE))
            }
        }
    }

    // Refresh permissions / notification listener / cameras / plugins whenever returning from Android Settings.
    DisposableEffect(lifecycleOwner, viewModel, context) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                permissionsState = AppPermissionsState.from(context)
                viewModel.onResume()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    // Route semantic focus / rotary actions from VehicleInputDispatcher to Compose FocusManager.
    LaunchedEffect(viewModel, focusManager) {
        viewModel.inputActions.collect { action ->
            when (action) {
                VehicleInputAction.FocusNext -> focusManager.moveFocus(FocusDirection.Next)
                VehicleInputAction.FocusPrevious -> focusManager.moveFocus(FocusDirection.Previous)
                VehicleInputAction.FocusUp -> focusManager.moveFocus(FocusDirection.Up)
                VehicleInputAction.FocusDown -> focusManager.moveFocus(FocusDirection.Down)
                VehicleInputAction.FocusLeft -> focusManager.moveFocus(FocusDirection.Left)
                VehicleInputAction.FocusRight -> focusManager.moveFocus(FocusDirection.Right)
                is VehicleInputAction.Rotary -> {
                    val dir = if (action.delta >= 0) FocusDirection.Next else FocusDirection.Previous
                    repeat(kotlin.math.abs(action.delta).coerceAtMost(8)) {
                        focusManager.moveFocus(dir)
                    }
                }
                else -> Unit
            }
        }
    }

    // SAF JSON Profile Export (`CreateDocument`) & Import (`OpenDocument`).
    var pendingImportMode by remember { mutableStateOf(ImportMode.MERGE) }
    val exportLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("application/json"),
    ) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        coroutineScope.launch {
            runCatching {
                val json = viewModel.exportProfilesJson()
                withContext(Dispatchers.IO) {
                    context.contentResolver.openOutputStream(uri)?.use { stream ->
                        stream.write(json.toByteArray(Charsets.UTF_8))
                    } ?: error("Cannot open output stream")
                }
            }.onSuccess {
                viewModel.onEvent(
                    DashboardEvent.ReportBackupMessage(context.getString(R.string.banner_profiles_exported)),
                )
            }.onFailure { err ->
                viewModel.onEvent(
                    DashboardEvent.ReportBackupMessage(
                        context.getString(
                            R.string.banner_export_failed,
                            err.message ?: context.getString(R.string.common_unknown),
                        ),
                    ),
                )
            }
        }
    }
    val importLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument(),
    ) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        coroutineScope.launch {
            runCatching {
                withContext(Dispatchers.IO) {
                    context.contentResolver.openInputStream(uri)?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }
                        ?: error("Cannot read selected file")
                }
            }.onSuccess { json ->
                viewModel.onEvent(DashboardEvent.ImportProfiles(json, pendingImportMode))
            }.onFailure { err ->
                viewModel.onEvent(
                    DashboardEvent.ReportBackupMessage(
                        context.getString(
                            R.string.banner_import_failed_reason,
                            err.message ?: context.getString(R.string.common_unknown),
                        ),
                    ),
                )
            }
        }
    }

    // Real installed launcher apps queried from PackageManager (loaded off main thread).
    var installedApps by remember { mutableStateOf<List<LauncherAppItem>>(emptyList()) }
    LaunchedEffect(context) {
        installedApps = withContext(Dispatchers.IO) { queryLauncherApps(context) }
    }

    Box(modifier = modifier.fillMaxSize()) {
        AdaptiveLayoutHost(modifier = Modifier.fillMaxSize()) { layoutInfo ->
            DashboardScreen(
                uiState = uiState,
                layoutInfo = layoutInfo,
                onEvent = { event ->
                    if (event == DashboardEvent.TriggerVoice && !permissionsState.microphoneGranted) {
                        pendingVoiceAfterMic = true
                        requestPermissionGroup(PermissionGroup.MICROPHONE)
                    } else {
                        viewModel.onEvent(event)
                    }
                },
                installedApps = installedApps,
                permissions = permissionsState,
                onRequestPermissions = requestPermissionGroup,
                onOpenAppSettings = { openAppDetailsSettings(context) },
                onLaunchApp = { pkg ->
                    runCatching {
                        val launch = context.packageManager.getLaunchIntentForPackage(pkg)
                        if (launch != null) {
                            launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                            if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.N &&
                                uiState.overlay.splitScreenExternalNav
                            ) {
                                launch.addFlags(Intent.FLAG_ACTIVITY_LAUNCH_ADJACENT)
                            }
                            context.startActivity(launch)
                        } else {
                            viewModel.onEvent(
                                DashboardEvent.ReportBackupMessage(
                                    context.getString(R.string.banner_app_launch_failed, pkg),
                                ),
                            )
                        }
                    }
                },
                onOpenNotificationAccess = { openNotificationListenerSettings(context) },
                onRequestExportProfiles = {
                    exportLauncher.launch("driveos-profiles-backup.json")
                },
                onRequestImportProfiles = { mode ->
                    pendingImportMode = mode
                    importLauncher.launch(arrayOf("application/json", "text/plain", "*/*"))
                },
            )
        }

        // Full-screen Mode B Projection Overlay (Source B1/B2 or Head-Unit Receiver Sink).
        val projectionMode = uiState.overlay.activeProjectionMode
        if (projectionMode != null) {
            DriveTheme(
                themeSettings = uiState.theme,
                isNight = uiState.isNight,
                performancePolicy = uiState.performancePolicy,
                liteMode = uiState.isLiteMode,
            ) {
                Box(modifier = Modifier.fillMaxSize()) {
                    when (projectionMode) {
                        ProjectionOverlayMode.SOURCE -> ProjectionSourceScreen(
                            controller = projectionHostViewModel.controller,
                            onRequestMediaProjectionConsent = requestMediaProjectionConsent,
                            modifier = Modifier.fillMaxSize(),
                        )
                        ProjectionOverlayMode.RECEIVER -> ProjectionReceiverScreen(
                            receiver = projectionHostViewModel.receiver,
                            modifier = Modifier.fillMaxSize(),
                        )
                    }
                    DriveButton(
                        text = stringResource(R.string.projection_close),
                        glyph = DriveGlyph.CLOSE,
                        style = DriveButtonStyle.SECONDARY,
                        onClick = { viewModel.onEvent(DashboardEvent.CloseProjection) },
                        modifier = Modifier
                            .align(Alignment.TopEnd)
                            .padding(20.dp),
                    )
                }
            }
        }
    }
}

internal fun queryLauncherApps(context: Context): List<LauncherAppItem> = runCatching {
    val pm = context.packageManager
    val selfPkg = context.packageName
    val mainIntent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
    pm.queryIntentActivities(mainIntent, 0)
        .mapNotNull { info ->
            val pkg = info.activityInfo?.packageName ?: return@mapNotNull null
            if (pkg == selfPkg) return@mapNotNull null
            val label = info.loadLabel(pm)?.toString().orEmpty().ifBlank { pkg }
            val icon = runCatching { info.loadIcon(pm)?.toSmallBitmap(96)?.asImageBitmap() }.getOrNull()
            LauncherAppItem(packageName = pkg, label = label, icon = icon)
        }
        .distinctBy { it.packageName }
        .sortedBy { it.label.lowercase() }
}.getOrDefault(emptyList())

private fun Drawable.toSmallBitmap(sizePx: Int): Bitmap {
    val bmp = Bitmap.createBitmap(sizePx, sizePx, Bitmap.Config.ARGB_8888)
    val canvas = Canvas(bmp)
    setBounds(0, 0, sizePx, sizePx)
    draw(canvas)
    return bmp
}
