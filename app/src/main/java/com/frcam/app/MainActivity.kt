package com.frcam.app

import android.Manifest
import android.app.PictureInPictureParams
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.wifi.WifiManager
import android.os.Build
import android.os.Bundle
import android.widget.Toast
import android.util.Rational
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import com.frcam.app.data.AppSettings
import com.frcam.app.media.CameraMediaEngine
import com.frcam.app.model.CameraBrand
import com.frcam.app.model.CameraConfig
import com.frcam.app.model.GridLayoutMode
import com.frcam.app.ui.screens.AddEditCameraSheet
import com.frcam.app.ui.screens.AppSettingsDialog
import com.frcam.app.ui.screens.CameraDashboardScreen
import com.frcam.app.ui.screens.LanDiscoveryDialog
import com.frcam.app.ui.screens.MediaGalleryDialog
import com.frcam.app.ui.screens.MotionEventsHistoryDialog
import com.frcam.app.ui.screens.RingCloudLoginDialog
import com.frcam.app.ui.screens.SingleCameraDetailScreen
import com.frcam.app.ui.theme.FrCamTheme
import com.frcam.app.viewmodel.CameraViewModel
import com.frcam.app.wear.PhoneWearSyncEngine
import com.google.android.gms.tasks.Tasks
import com.google.android.gms.wearable.MessageClient
import com.google.android.gms.wearable.Wearable
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {

    private val viewModel: CameraViewModel by viewModels()
    private var multicastLock: WifiManager.MulticastLock? = null
    private val isInPipModeState = mutableStateOf(false)
    private var wearMessageListener: MessageClient.OnMessageReceivedListener? = null

    override fun onStart() {
        super.onStart()
        acquireWifiMulticastLock()
        // Solo iniciar el bridge de Wear OS si realmente hay un reloj conectado
        lifecycleScope.launch(Dispatchers.IO) {
            try {
                val nodes = Tasks.await(Wearable.getNodeClient(this@MainActivity).connectedNodes)
                if (nodes.isNotEmpty()) {
                    com.frcam.app.wear.FrCamPhoneBridgeService.start(this@MainActivity)
                }
            } catch (_: Exception) {}
        }
        PhoneWearSyncEngine.onToggleMotion = { id, enabled, recordMode ->
            viewModel.toggleMotionDetection(id, enabled, recordMode)
        }
        wearMessageListener = PhoneWearSyncEngine.registerListener(this) {
            viewModel.cameras.value
        }
    }

    override fun onStop() {
        wearMessageListener?.let { PhoneWearSyncEngine.unregisterListener(this, it) }
        wearMessageListener = null
        releaseWifiMulticastLock()
        super.onStop()
    }

    override fun onPictureInPictureModeChanged(isInPictureInPictureMode: Boolean, newConfig: android.content.res.Configuration) {
        super.onPictureInPictureModeChanged(isInPictureInPictureMode, newConfig)
        isInPipModeState.value = isInPictureInPictureMode
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()

        AppSettings.init(this)
        com.frcam.app.data.MotionEventStore.init(this)
        lifecycleScope.launch(Dispatchers.IO) {
            CameraMediaEngine.cleanupOldCacheFiles(applicationContext)
        }

        handleNotificationIntent(intent)

        setContent {
            FrCamTheme {
                // Runtime Permissions (Microphone for Intercom, Notifications for Motion Alerts, Location/Nearby for Wi-Fi Camera Discovery)
                val permissionsToRequest = remember {
                    val list = mutableListOf(
                        Manifest.permission.RECORD_AUDIO,
                        Manifest.permission.ACCESS_FINE_LOCATION
                    )
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                        list.add(Manifest.permission.BLUETOOTH_SCAN)
                        list.add(Manifest.permission.BLUETOOTH_CONNECT)
                    }
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                        list.add(Manifest.permission.POST_NOTIFICATIONS)
                        list.add(Manifest.permission.NEARBY_WIFI_DEVICES)
                    }
                    list.toTypedArray()
                }
                val multiplePermissionLauncher = rememberLauncherForActivityResult(
                    contract = ActivityResultContracts.RequestMultiplePermissions()
                ) {}
                LaunchedEffect(Unit) {
                    val missing = permissionsToRequest.filter {
                        ContextCompat.checkSelfPermission(this@MainActivity, it) != PackageManager.PERMISSION_GRANTED
                    }
                    if (missing.isNotEmpty()) {
                        multiplePermissionLauncher.launch(missing.toTypedArray())
                    }
                }

                // Zero-Touch: reescanea la red Wi-Fi apenas se abre la app para detectar
                // cámaras nuevas o movidas de IP sin que el usuario tenga que abrir el buscador.
                LaunchedEffect(Unit) {
                    kotlinx.coroutines.delay(1500L)
                    if (AppSettings.autoRescanOnLaunch &&
                        ContextCompat.checkSelfPermission(this@MainActivity, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED
                    ) {
                        viewModel.startLanDiscovery()
                    }
                }

                val cameras by viewModel.cameras.collectAsState()

                LaunchedEffect(cameras, AppSettings.backgroundSurveillanceEnabled) {
                    val hasMotion = AppSettings.backgroundSurveillanceEnabled && cameras.any { it.motionDetectionEnabled }
                    val hasSchedule = cameras.any { it.autoRecordMode == com.frcam.app.data.AutoRecordMode.SCHEDULE }
                    if (hasMotion || hasSchedule) {
                        com.frcam.app.service.CameraSurveillanceService.startOrUpdate(this@MainActivity)
                    } else {
                        com.frcam.app.service.CameraSurveillanceService.stop(this@MainActivity)
                    }
                }
                val gridMode by viewModel.gridMode.collectAsState()
                val selectedCameraId by viewModel.selectedCameraId.collectAsState()
                val isScanningLan by viewModel.isScanningLan.collectAsState()
                val scanProgress by viewModel.scanProgress.collectAsState()
                val scanStatusText by viewModel.scanStatusText.collectAsState()
                val discoveredDevices by viewModel.discoveredDevices.collectAsState()
                val waitingCameraAps by viewModel.waitingCameraAps.collectAsState()
                val isScanningWaiting by viewModel.isScanningWaitingCameras.collectAsState()
                val isProvisioning by viewModel.isProvisioningCamera.collectAsState()
                val provisioningStatus by viewModel.provisioningStatusMessage.collectAsState()
                val ptzFeedback by viewModel.ptzFeedback.collectAsState()
                val diagnosticResult by viewModel.diagnosticResult.collectAsState()
                val isTestingConnection by viewModel.isTestingConnection.collectAsState()

                val ringRefreshToken by viewModel.ringRefreshToken.collectAsState()
                val isLoggingInRing by viewModel.isLoggingInRing.collectAsState()
                val ringStatusMessage by viewModel.ringStatusMessage.collectAsState()
                val ringNeedsTwoFactor by viewModel.ringNeedsTwoFactor.collectAsState()
                val ringDiscoveredDevices by viewModel.ringDiscoveredDevices.collectAsState()

                val deviceInfo by viewModel.deviceInfo.collectAsState()
                val accessLogs by viewModel.accessLogs.collectAsState()
                val wifiScanList by viewModel.wifiScanList.collectAsState()
                val isScanningWifi by viewModel.isScanningWifi.collectAsState()
                val adminStatusMessage by viewModel.adminStatusMessage.collectAsState()
                val motionEvents by CameraMediaEngine.motionEvents.collectAsState()

                var showAddEditSheet by remember { mutableStateOf(false) }
                var editingCamera by remember { mutableStateOf<CameraConfig?>(null) }
                var showScannerDialog by remember { mutableStateOf(false) }
                var showRingDialog by remember { mutableStateOf(false) }
                var showMotionHistoryDialog by remember { mutableStateOf(false) }
                var showSettingsDialog by remember { mutableStateOf(false) }
                var showGalleryDialog by remember { mutableStateOf(false) }
                var initialStartInFullscreen by remember { mutableStateOf(false) }

                val activeDetailCamera = cameras.find { it.id == selectedCameraId }

                LaunchedEffect(activeDetailCamera?.id) {
                    if (activeDetailCamera != null) {
                        viewModel.recordCameraStreamAccess(activeDetailCamera)
                    }
                }

                if (activeDetailCamera != null) {
                    BackHandler {
                        viewModel.selectCamera(null)
                    }
                    SingleCameraDetailScreen(
                        camera = activeDetailCamera,
                        isInPipMode = isInPipModeState.value,
                        startInFullscreen = initialStartInFullscreen,
                        ptzFeedback = ptzFeedback,
                        deviceInfo = deviceInfo,
                        accessLogs = accessLogs,
                        wifiScanList = wifiScanList,
                        isScanningWifi = isScanningWifi,
                        adminStatusMessage = adminStatusMessage,
                        onBack = { viewModel.selectCamera(null) },
                        onEdit = { cam ->
                            viewModel.clearDiagnostic()
                            editingCamera = cam
                            showAddEditSheet = true
                        },
                        onDelete = { id ->
                            viewModel.deleteCamera(id)
                        },
                        onToggleMotionAlert = { enabled ->
                            viewModel.toggleMotionDetection(activeDetailCamera.id, enabled)
                        },
                        onPtzCommand = { dir ->
                            viewModel.sendPtzCommand(activeDetailCamera, dir)
                        },
                        onV380AuxCommand = { aux ->
                            viewModel.sendV380AuxCommand(activeDetailCamera, aux)
                        },
                        onGotoPreset = { preset ->
                            viewModel.gotoPreset(activeDetailCamera, preset)
                        },
                        onEnterPipMode = {
                            enterCameraPipMode()
                        },
                        onOpenAdmin = {
                            viewModel.loadCameraAdministration(activeDetailCamera)
                        },
                        onSyncTime = {
                            viewModel.syncDeviceTime(activeDetailCamera)
                        },
                        onUpdatePassword = { newPass ->
                            viewModel.updateCameraPassword(activeDetailCamera, newPass)
                        },
                        onUpdateWifi = { ssid, pass ->
                            viewModel.updateWifiSettings(activeDetailCamera, ssid, pass)
                        },
                        onScanWifi = {
                            viewModel.scanNearbyWifi(activeDetailCamera)
                        },
                        onUpdateIp = { isDhcp, ip, mask, gw, dns ->
                            viewModel.updateIpSettings(activeDetailCamera, isDhcp, ip, mask, gw, dns)
                        },
                        onToggleVoicePrompts = { enabled ->
                            viewModel.toggleVoicePrompts(activeDetailCamera, enabled)
                        },
                        onToggleMotionTracking = { enabled ->
                            viewModel.toggleMotionTracking(activeDetailCamera, enabled)
                        },
                        onTogglePtzPatrol = { active ->
                            viewModel.togglePtzPatrol(activeDetailCamera, active)
                        },
                        onFormatSdCard = {
                            viewModel.formatCameraSdCard(activeDetailCamera)
                        },
                        onReboot = {
                            viewModel.rebootCamera(activeDetailCamera)
                        },
                        onFactoryReset = {
                            viewModel.factoryResetCamera(activeDetailCamera)
                        },
                        onUpdateCamera = { updatedCam ->
                            viewModel.addOrUpdateCamera(updatedCam)
                        },
                        onAutoRepairStream = { cb ->
                            viewModel.autoRepairCameraStream(activeDetailCamera, cb)
                        }
                    )
                } else {
                    CameraDashboardScreen(
                        cameras = cameras,
                        gridMode = gridMode,
                        localPhoneIp = viewModel.localPhoneIp,
                        onToggleGridMode = {
                            val next = when (gridMode) {
                                GridLayoutMode.SINGLE -> GridLayoutMode.GRID_2X2
                                GridLayoutMode.GRID_2X2 -> GridLayoutMode.GRID_3X3
                                GridLayoutMode.GRID_3X3 -> GridLayoutMode.SINGLE
                            }
                            viewModel.setGridMode(next)
                        },
                        onOpenScanner = {
                            showScannerDialog = true
                            viewModel.startLanDiscovery()
                        },
                        onOpenRingLogin = {
                            showRingDialog = true
                        },
                        onOpenMotionHistory = {
                            showMotionHistoryDialog = true
                        },
                        onOpenSettings = {
                            showSettingsDialog = true
                        },
                        onOpenGallery = {
                            showGalleryDialog = true
                        },
                        onSyncToWatch = {
                            PhoneWearSyncEngine.syncCamerasToWatch(this@MainActivity, cameras)
                            Toast.makeText(this@MainActivity, "Sincronizando ${cameras.size} cámaras con tu reloj...", Toast.LENGTH_SHORT).show()
                        },
                        onAddCamera = { preselectedBrand: CameraBrand? ->
                            viewModel.clearDiagnostic()
                            val defaultBrand = preselectedBrand ?: CameraBrand.V380_PRO
                            val subnetPrefix = viewModel.localPhoneIp?.substringBeforeLast(".") ?: "192.168.1"
                            editingCamera = CameraConfig(
                                name = "Cámara ${defaultBrand.displayName}",
                                brand = defaultBrand,
                                connectionMode = defaultBrand.defaultConnectionMode,
                                host = if (defaultBrand == CameraBrand.V380_PRO) "" else "$subnetPrefix.",
                                rtspPort = defaultBrand.defaultRtspPort,
                                httpPort = defaultBrand.defaultHttpPort,
                                onvifPort = defaultBrand.defaultOnvifPort,
                                username = defaultBrand.defaultUsername,
                                mainStreamPath = defaultBrand.defaultMainPath,
                                subStreamPath = defaultBrand.defaultSubPath,
                                protocol = defaultBrand.defaultProtocol,
                                ptzType = defaultBrand.defaultPtzType
                            )
                            showAddEditSheet = true
                        },
                        onSelectCamera = { cam ->
                            initialStartInFullscreen = false
                            viewModel.selectCamera(cam.id)
                        },
                        onOpenFullscreen = { cam ->
                            initialStartInFullscreen = true
                            viewModel.selectCamera(cam.id)
                        },
                        onEditCamera = { cam ->
                            viewModel.clearDiagnostic()
                            editingCamera = cam
                            showAddEditSheet = true
                        },
                        onDeleteCamera = { cam ->
                            viewModel.deleteCamera(cam.id)
                        },
                        onToggleLiveDashboard = { cam, active ->
                            viewModel.toggleLiveDashboard(cam, active)
                        },
                        onToggleMotion = { cam, enabled ->
                            viewModel.toggleMotionDetection(cam.id, enabled)
                            if (enabled && AppSettings.backgroundSurveillanceEnabled) {
                                com.frcam.app.service.CameraSurveillanceService.startOrUpdate(this@MainActivity)
                            }
                        },
                        onExportCameras = { ctx, uri, callback ->
                            viewModel.exportCamerasToUri(ctx, uri, callback)
                        },
                        onImportCameras = { ctx, uri, callback ->
                            viewModel.importCamerasFromUri(ctx, uri, callback)
                        },
                        onUpdateCamera = { updatedCam ->
                            viewModel.addOrUpdateCamera(updatedCam)
                        },
                        onArmAll = { armed ->
                            viewModel.armAllCameras(armed)
                        },
                        onSetGroupLive = { grp, active ->
                            viewModel.setGroupLivePreview(grp, active)
                        }
                    )
                }

                if (showAddEditSheet) {
                    AddEditCameraSheet(
                        initialCamera = editingCamera,
                        isTestingConnection = isTestingConnection,
                        diagnosticResult = diagnosticResult,
                        onTestConnection = { cfg, onResolved ->
                            viewModel.testCameraConnection(cfg, onResolved)
                        },
                        onSave = { updated ->
                            viewModel.addOrUpdateCamera(updated)
                        },
                        onDelete = { camId ->
                            viewModel.deleteCamera(camId)
                            showAddEditSheet = false
                            editingCamera = null
                        },
                        onDismiss = {
                            showAddEditSheet = false
                            editingCamera = null
                        }
                    )
                }

                if (showScannerDialog) {
                    LanDiscoveryDialog(
                        localPhoneIp = viewModel.localPhoneIp,
                        isScanning = isScanningLan,
                        scanProgress = scanProgress,
                        scanStatusText = scanStatusText,
                        discoveredDevices = discoveredDevices,
                        existingCameraIps = cameras.map { it.host }.toSet(),
                        onAddDiscoveredCameras = { list, targetGroup, defaultUser, defaultPass ->
                            val configs = list.map { dev ->
                                val isVerified = dev.verificationStatus == com.frcam.app.model.DiscoveryVerificationStatus.VERIFIED
                                val resolvedUser = when {
                                    isVerified && dev.verifiedUsername.isNotBlank() -> dev.verifiedUsername
                                    defaultUser.isNotBlank() -> defaultUser
                                    else -> dev.detectedBrand.defaultUsername
                                }
                                val resolvedPass = when {
                                    isVerified && dev.verifiedPassword.isNotBlank() -> dev.verifiedPassword
                                    else -> defaultPass
                                }
                                viewModel.buildConfigFromDiscovered(
                                    dev,
                                    username = resolvedUser,
                                    password = resolvedPass,
                                    groupName = targetGroup
                                )
                            }
                            viewModel.addMultipleCameras(configs)
                        },
                        onReverifyWithCredentials = { user, pass, onDone ->
                            viewModel.reverifyDiscoveredWithCredentials(user, pass, onDone)
                        },
                        onStartScan = { viewModel.startLanDiscovery() },
                        onSelectDevice = { discovered ->
                            showScannerDialog = false
                            viewModel.clearDiagnostic()
                            val isVerified = discovered.verificationStatus == com.frcam.app.model.DiscoveryVerificationStatus.VERIFIED
                            editingCamera = viewModel.buildConfigFromDiscovered(
                                device = discovered,
                                username = if (isVerified && discovered.verifiedUsername.isNotBlank()) discovered.verifiedUsername else discovered.detectedBrand.defaultUsername,
                                password = if (isVerified) discovered.verifiedPassword else ""
                            )
                            showAddEditSheet = true
                        },
                        waitingCameraAps = waitingCameraAps,
                        isScanningWaiting = isScanningWaiting,
                        isProvisioning = isProvisioning,
                        provisioningStatus = provisioningStatus,
                        onScanWaitingCameras = { viewModel.scanWaitingCameras(this@MainActivity) },
                        onProvisionWaitingCamera = { ap, ssid, pass ->
                            viewModel.provisionWaitingCamera(ap, ssid, pass) { newCam ->
                                showScannerDialog = false
                            }
                        },
                        onAddWaitingCameraDirect = { ap ->
                            viewModel.addWaitingCameraDirect(ap) { newCam ->
                                showScannerDialog = false
                            }
                        },
                        onOpenManualAdd = { brand ->
                            showScannerDialog = false
                            viewModel.clearDiagnostic()
                            val subnetPrefix = viewModel.localPhoneIp?.substringBeforeLast(".") ?: "192.168.1"
                            editingCamera = CameraConfig(
                                name = "Cámara ${brand.displayName}",
                                brand = brand,
                                connectionMode = brand.defaultConnectionMode,
                                host = if (brand == CameraBrand.V380_PRO) "" else "$subnetPrefix.",
                                rtspPort = brand.defaultRtspPort,
                                httpPort = brand.defaultHttpPort,
                                onvifPort = brand.defaultOnvifPort,
                                username = brand.defaultUsername,
                                mainStreamPath = brand.defaultMainPath,
                                subStreamPath = brand.defaultSubPath,
                                protocol = brand.defaultProtocol,
                                ptzType = brand.defaultPtzType
                            )
                            showAddEditSheet = true
                        },
                        onAddBleCamera = { bleCamConfig ->
                            showScannerDialog = false
                            viewModel.clearDiagnostic()
                            editingCamera = bleCamConfig
                            showAddEditSheet = true
                        },
                        onDismiss = {
                            showScannerDialog = false
                            viewModel.clearProvisioningStatus()
                        }
                    )
                }

                if (showRingDialog) {
                    RingCloudLoginDialog(
                        savedRefreshToken = ringRefreshToken,
                        isLoggingIn = isLoggingInRing,
                        statusMessage = ringStatusMessage,
                        needsTwoFactor = ringNeedsTwoFactor,
                        discoveredDevices = ringDiscoveredDevices,
                        onAuthenticate = { email, pass, code, token ->
                            viewModel.authenticateRingAccount(email, pass, code, token)
                        },
                        onImportDevice = { dev, bridgeHost ->
                            viewModel.importRingDevice(dev, bridgeHost)
                            showRingDialog = false
                        },
                        onDismiss = {
                            showRingDialog = false
                        }
                    )
                }

                if (showMotionHistoryDialog) {
                    com.frcam.app.ui.screens.EventsGalleryDialog(
                        onDismiss = { showMotionHistoryDialog = false },
                        onSelectCamera = { camId: String ->
                            viewModel.selectCamera(camId)
                        }
                    )
                }

                if (showSettingsDialog) {
                    AppSettingsDialog(
                        cameras = cameras,
                        onUpdateCamera = { updatedCam -> viewModel.addOrUpdateCamera(updatedCam) },
                        onDismiss = { showSettingsDialog = false }
                    )
                }

                if (showGalleryDialog) {
                    MediaGalleryDialog(
                        onDismiss = { showGalleryDialog = false }
                    )
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleNotificationIntent(intent)
    }

    private fun handleNotificationIntent(intent: Intent?) {
        val targetCamId = intent?.getStringExtra("open_camera_id")
        if (!targetCamId.isNullOrBlank()) {
            viewModel.selectCamera(targetCamId)
        }
    }

    private fun enterCameraPipMode() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val params = PictureInPictureParams.Builder()
                .setAspectRatio(Rational(16, 9))
                .build()
            enterPictureInPictureMode(params)
        }
    }

    private fun acquireWifiMulticastLock() {
        try {
            if (multicastLock?.isHeld == true) return
            val wifiManager = applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
            multicastLock = wifiManager?.createMulticastLock("FrCamOnvifDiscoveryLock")?.apply {
                setReferenceCounted(false)
                acquire()
            }
        } catch (_: Exception) {
        }
    }

    private fun releaseWifiMulticastLock() {
        try {
            if (multicastLock?.isHeld == true) {
                multicastLock?.release()
            }
        } catch (_: Exception) {
        }
    }

    override fun onDestroy() {
        releaseWifiMulticastLock()
        super.onDestroy()
    }
}
