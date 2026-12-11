package com.example.myremote.host

import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.util.DisplayMetrics
import android.util.Log
import android.view.WindowManager
import androidx.core.app.NotificationCompat
import com.example.myremote.core.FirebaseRemoteManager
import java.io.ByteArrayOutputStream
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

class RemoteScreenService : Service() {

    companion object {
        private const val TAG = "RemoteScreenService"
        private const val NOTIFICATION_ID = 1001
        private const val CHANNEL_ID = "remote_screen_channel"

        const val ACTION_STOP = "com.example.myremote.host.ACTION_STOP"
        const val EXTRA_RESULT_CODE = "extra_result_code"
        const val EXTRA_RESULT_DATA = "extra_result_data"

        @Volatile
        var isServiceRunning = false
            private set

        @Volatile
        var isScreenBlurred = false
    }

    private var mediaProjection: MediaProjection? = null
    private var virtualDisplay: VirtualDisplay? = null
    private var imageReader: ImageReader? = null
    private var httpServer: RemoteHttpServer? = null

    private var screenWidth = 720
    private var screenHeight = 1280
    private var screenDensity = 320

    @Volatile
    private var latestFrameJpeg: ByteArray? = null
    private val frameIdCounter = AtomicLong(0L)
    @Volatile
    private var currentFrameId = 0L

    private val isCapturing = AtomicBoolean(false)
    private val handler = Handler(Looper.getMainLooper())

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        isServiceRunning = true
        createNotificationChannel()
        getScreenMetrics()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopSelf()
            return START_NOT_STICKY
        }

        val notification = createNotification()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(NOTIFICATION_ID, notification, android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION)
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }

        val resultCode = intent?.getIntExtra(EXTRA_RESULT_CODE, 0) ?: 0
        val resultData = intent?.getParcelableExtra<Intent>(EXTRA_RESULT_DATA)

        if (resultCode != 0 && resultData != null) {
            startScreenCapture(resultCode, resultData)
            startLocationUpdates()

            val roomCode = FirebaseRemoteManager.getOrCreateRoomCode(this)
            FirebaseRemoteManager.startHostSession(this, roomCode) { cmd, x, y, x2, y2 ->
                handleFirebaseCommand(cmd, x, y, x2, y2)
            }

            httpServer?.stop()
            httpServer = RemoteHttpServer(
                context = this,
                port = 8080,
                frameProvider = { latestFrameJpeg },
                frameIdProvider = { currentFrameId }
            )
            httpServer?.start()
        }

        return START_STICKY
    }

    private var locationManager: android.location.LocationManager? = null
    private var locationListener: android.location.LocationListener? = null

    private fun startLocationUpdates() {
        try {
            locationManager = getSystemService(Context.LOCATION_SERVICE) as android.location.LocationManager
            locationListener = object : android.location.LocationListener {
                override fun onLocationChanged(location: android.location.Location) {
                    val roomCode = FirebaseRemoteManager.currentRoomCode
                    if (roomCode.isNotEmpty()) {
                        val speedKmh = location.speed * 3.6f
                        FirebaseRemoteManager.publishLocation(roomCode, location.latitude, location.longitude, speedKmh, location.bearing)
                    }
                }
                override fun onProviderEnabled(provider: String) {}
                override fun onProviderDisabled(provider: String) {}
            }
            if (androidx.core.content.ContextCompat.checkSelfPermission(this, android.Manifest.permission.ACCESS_FINE_LOCATION) == android.content.pm.PackageManager.PERMISSION_GRANTED) {
                // Optimized for walking / movement tracking (every 2 seconds or 2 meters)
                locationManager?.requestLocationUpdates(android.location.LocationManager.GPS_PROVIDER, 2000L, 2f, locationListener!!)
                locationManager?.requestLocationUpdates(android.location.LocationManager.NETWORK_PROVIDER, 5000L, 5f, locationListener!!)

                val lastKnown = locationManager?.getLastKnownLocation(android.location.LocationManager.GPS_PROVIDER)
                    ?: locationManager?.getLastKnownLocation(android.location.LocationManager.NETWORK_PROVIDER)
                if (lastKnown != null) {
                    val roomCode = FirebaseRemoteManager.currentRoomCode
                    if (roomCode.isNotEmpty()) {
                        val speedKmh = lastKnown.speed * 3.6f
                        FirebaseRemoteManager.publishLocation(roomCode, lastKnown.latitude, lastKnown.longitude, speedKmh, lastKnown.bearing)
                    }
                }
            }
        } catch (e: Exception) {
            Log.e(TAG, "Error starting location updates", e)
        }
    }

    private fun stopLocationUpdates() {
        try {
            if (locationManager != null && locationListener != null) {
                locationManager?.removeUpdates(locationListener!!)
            }
        } catch (_: Exception) {}
        locationManager = null
        locationListener = null
    }

    private fun getScreenMetrics() {
        val windowManager = getSystemService(Context.WINDOW_SERVICE) as WindowManager
        val metrics = DisplayMetrics()
        @Suppress("DEPRECATION")
        windowManager.defaultDisplay.getRealMetrics(metrics)

        screenDensity = metrics.densityDpi
        val rawWidth = metrics.widthPixels
        val rawHeight = metrics.heightPixels

        val maxDimension = 960
        if (rawWidth > rawHeight) {
            screenWidth = maxDimension
            screenHeight = (maxDimension * (rawHeight.toFloat() / rawWidth)).toInt()
        } else {
            screenHeight = maxDimension
            screenWidth = (maxDimension * (rawWidth.toFloat() / rawHeight)).toInt()
        }
        screenWidth = (screenWidth / 2) * 2
        screenHeight = (screenHeight / 2) * 2
    }

    @SuppressLint("WrongConstant")
    private fun startScreenCapture(resultCode: Int, resultData: Intent) {
        val mpManager = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        mediaProjection = mpManager.getMediaProjection(resultCode, resultData)

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            mediaProjection?.registerCallback(object : MediaProjection.Callback() {
                override fun onStop() {
                    stopSelf()
                }
            }, handler)
        }

        imageReader = ImageReader.newInstance(screenWidth, screenHeight, PixelFormat.RGBA_8888, 2)

        virtualDisplay = mediaProjection?.createVirtualDisplay(
            "RemoteScreenHost",
            screenWidth,
            screenHeight,
            screenDensity,
            DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
            imageReader?.surface,
            null,
            handler
        )

        imageReader?.setOnImageAvailableListener({ reader ->
            if (isCapturing.compareAndSet(false, true)) {
                processNextFrame(reader)
            }
        }, handler)
    }

    private fun processNextFrame(reader: ImageReader) {
        val image = try {
            reader.acquireLatestImage()
        } catch (e: Exception) {
            null
        }

        if (image == null) {
            isCapturing.set(false)
            return
        }

        try {
            val planes = image.planes
            val buffer = planes[0].buffer
            val pixelStride = planes[0].pixelStride
            val rowStride = planes[0].rowStride
            val rowPadding = rowStride - pixelStride * screenWidth

            val bitmap = Bitmap.createBitmap(
                screenWidth + rowPadding / pixelStride,
                screenHeight,
                Bitmap.Config.ARGB_8888
            )
            bitmap.copyPixelsFromBuffer(buffer)

            val croppedBitmap = if (rowPadding > 0) {
                Bitmap.createBitmap(bitmap, 0, 0, screenWidth, screenHeight)
            } else {
                bitmap
            }

            val finalBitmap = if (isScreenBlurred) {
                blurBitmap(croppedBitmap)
            } else {
                croppedBitmap
            }

            val baos = ByteArrayOutputStream()
            finalBitmap.compress(Bitmap.CompressFormat.JPEG, 82, baos)
            val jpegBytes = baos.toByteArray()

            latestFrameJpeg = jpegBytes
            currentFrameId = frameIdCounter.incrementAndGet()

            val roomCode = FirebaseRemoteManager.currentRoomCode
            if (roomCode.isNotEmpty()) {
                FirebaseRemoteManager.publishFrame(roomCode, jpegBytes)
            }

            if (finalBitmap != croppedBitmap) finalBitmap.recycle()
            if (croppedBitmap != bitmap) croppedBitmap.recycle()
            bitmap.recycle()
        } catch (e: Exception) {
            Log.e(TAG, "Error processing frame", e)
        } finally {
            image.close()
            isCapturing.set(false)
        }
    }

    private fun blurBitmap(original: Bitmap): Bitmap {
        val width = (original.width * 0.12f).toInt().coerceAtLeast(1)
        val height = (original.height * 0.12f).toInt().coerceAtLeast(1)
        val small = Bitmap.createScaledBitmap(original, width, height, true)
        val blurred = Bitmap.createScaledBitmap(small, original.width, original.height, true)
        small.recycle()
        return blurred
    }

    private fun handleFirebaseCommand(cmd: String, x: Float?, y: Float?, x2: Float?, y2: Float?) {
        handler.post {
            val accessibility = RemoteAccessibilityService.instance
            when (cmd) {
                "blur_on" -> isScreenBlurred = true
                "blur_off" -> isScreenBlurred = false
                "blur_toggle" -> isScreenBlurred = !isScreenBlurred
                "screen_off" -> {
                    if (accessibility == null || !accessibility.lockScreen()) {
                        val dpm = getSystemService(Context.DEVICE_POLICY_SERVICE) as android.app.admin.DevicePolicyManager
                        val compName = android.content.ComponentName(this, RemoteDeviceAdminReceiver::class.java)
                        if (dpm.isAdminActive(compName)) {
                            dpm.lockNow()
                        }
                    }
                }
                "screen_on" -> {
                    val wakeIntent = Intent(this, WakeActivity::class.java).apply {
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                    }
                    startActivity(wakeIntent)
                }
                "power_menu" -> accessibility?.openPowerMenu()
                "back" -> accessibility?.pressBack()
                "home" -> accessibility?.pressHome()
                "recents" -> accessibility?.pressRecents()
                "flashlight_on" -> {
                    try {
                        val cameraManager = getSystemService(Context.CAMERA_SERVICE) as android.hardware.camera2.CameraManager
                        cameraManager.setTorchMode(cameraManager.cameraIdList[0], true)
                    } catch (_: Exception) {}
                }
                "flashlight_off" -> {
                    try {
                        val cameraManager = getSystemService(Context.CAMERA_SERVICE) as android.hardware.camera2.CameraManager
                        cameraManager.setTorchMode(cameraManager.cameraIdList[0], false)
                    } catch (_: Exception) {}
                }
                "vibrate" -> {
                    try {
                        val vibrator = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                            (getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as android.os.VibratorManager).defaultVibrator
                        } else {
                            @Suppress("DEPRECATION")
                            getSystemService(Context.VIBRATOR_SERVICE) as android.os.Vibrator
                        }
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                            vibrator.vibrate(android.os.VibrationEffect.createOneShot(2000, android.os.VibrationEffect.DEFAULT_AMPLITUDE))
                        } else {
                            @Suppress("DEPRECATION")
                            vibrator.vibrate(2000)
                        }
                    } catch (_: Exception) {}
                }
                "volume_up" -> {
                    try {
                        val am = getSystemService(Context.AUDIO_SERVICE) as android.media.AudioManager
                        am.adjustStreamVolume(android.media.AudioManager.STREAM_MUSIC, android.media.AudioManager.ADJUST_RAISE, android.media.AudioManager.FLAG_SHOW_UI)
                    } catch (_: Exception) {}
                }
                "volume_down" -> {
                    try {
                        val am = getSystemService(Context.AUDIO_SERVICE) as android.media.AudioManager
                        am.adjustStreamVolume(android.media.AudioManager.STREAM_MUSIC, android.media.AudioManager.ADJUST_LOWER, android.media.AudioManager.FLAG_SHOW_UI)
                    } catch (_: Exception) {}
                }
                "play_siren" -> {
                    try {
                        val audioManager = getSystemService(Context.AUDIO_SERVICE) as android.media.AudioManager
                        val maxVol = audioManager.getStreamMaxVolume(android.media.AudioManager.STREAM_ALARM)
                        audioManager.setStreamVolume(android.media.AudioManager.STREAM_ALARM, maxVol, 0)
                        val alarmUri = android.media.RingtoneManager.getDefaultUri(android.media.RingtoneManager.TYPE_ALARM)
                            ?: android.media.RingtoneManager.getDefaultUri(android.media.RingtoneManager.TYPE_RINGTONE)
                        val ringtone = android.media.RingtoneManager.getRingtone(this, alarmUri)
                        ringtone.play()
                        handler.postDelayed({
                            if (ringtone.isPlaying) ringtone.stop()
                        }, 6000)
                    } catch (_: Exception) {}
                }
                "wifi_settings" -> {
                    try {
                        val intent = Intent(android.provider.Settings.ACTION_WIFI_SETTINGS).apply {
                            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                        }
                        startActivity(intent)
                    } catch (_: Exception) {}
                }
                "bluetooth_settings" -> {
                    try {
                        val intent = Intent(android.provider.Settings.ACTION_BLUETOOTH_SETTINGS).apply {
                            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                        }
                        startActivity(intent)
                    } catch (_: Exception) {}
                }
                "camera_front" -> startCameraStream(android.hardware.camera2.CameraCharacteristics.LENS_FACING_FRONT)
                "camera_back" -> startCameraStream(android.hardware.camera2.CameraCharacteristics.LENS_FACING_BACK)
                "camera_off" -> stopCameraStream()
                "tap" -> {
                    if (x != null && y != null) accessibility?.performTap(x, y)
                }
                "swipe" -> {
                    if (x != null && y != null && x2 != null && y2 != null) {
                        accessibility?.performSwipe(x, y, x2, y2)
                    }
                }
            }
        }
    }

    private var cameraDevice: android.hardware.camera2.CameraDevice? = null
    private var cameraImageReader: ImageReader? = null
    private var isCameraStreaming = false

    private fun startCameraStream(facing: Int) {
        try {
            stopCameraStream()
            val manager = getSystemService(Context.CAMERA_SERVICE) as android.hardware.camera2.CameraManager
            val cameraId = manager.cameraIdList.firstOrNull { 
                manager.getCameraCharacteristics(it).get(android.hardware.camera2.CameraCharacteristics.LENS_FACING) == facing 
            } ?: manager.cameraIdList.firstOrNull() ?: return

            if (androidx.core.content.ContextCompat.checkSelfPermission(this, android.Manifest.permission.CAMERA) != android.content.pm.PackageManager.PERMISSION_GRANTED) {
                return
            }

            @SuppressLint("MissingPermission")
            manager.openCamera(cameraId, object : android.hardware.camera2.CameraDevice.StateCallback() {
                override fun onOpened(camera: android.hardware.camera2.CameraDevice) {
                    cameraDevice = camera
                    isCameraStreaming = true
                    setupCameraCaptureSession(camera)
                }
                override fun onDisconnected(camera: android.hardware.camera2.CameraDevice) {
                    camera.close()
                    cameraDevice = null
                }
                override fun onError(camera: android.hardware.camera2.CameraDevice, error: Int) {
                    camera.close()
                    cameraDevice = null
                }
            }, handler)
        } catch (e: Exception) {
            Log.e(TAG, "Error starting camera stream", e)
        }
    }

    private fun setupCameraCaptureSession(camera: android.hardware.camera2.CameraDevice) {
        try {
            cameraImageReader = ImageReader.newInstance(640, 480, PixelFormat.RGBA_8888, 2)
            cameraImageReader?.setOnImageAvailableListener({ reader ->
                val image = reader.acquireLatestImage() ?: return@setOnImageAvailableListener
                try {
                    val planes = image.planes
                    val buffer = planes[0].buffer
                    val pixelStride = planes[0].pixelStride
                    val rowStride = planes[0].rowStride
                    val rowPadding = rowStride - pixelStride * 640

                    val bitmap = Bitmap.createBitmap(
                        640 + rowPadding / pixelStride,
                        480,
                        Bitmap.Config.ARGB_8888
                    )
                    bitmap.copyPixelsFromBuffer(buffer)

                    val baos = ByteArrayOutputStream()
                    bitmap.compress(Bitmap.CompressFormat.JPEG, 85, baos)
                    val jpegBytes = baos.toByteArray()
                    bitmap.recycle()

                    latestFrameJpeg = jpegBytes
                    currentFrameId = frameIdCounter.incrementAndGet()
                    val roomCode = FirebaseRemoteManager.currentRoomCode
                    if (roomCode.isNotEmpty() && isCameraStreaming) {
                        FirebaseRemoteManager.publishFrame(roomCode, jpegBytes)
                    }
                } catch (_: Exception) {} finally {
                    image.close()
                }
            }, handler)

            val surface = cameraImageReader!!.surface
            @Suppress("DEPRECATION")
            camera.createCaptureSession(listOf(surface), object : android.hardware.camera2.CameraCaptureSession.StateCallback() {
                override fun onConfigured(session: android.hardware.camera2.CameraCaptureSession) {
                    if (!isCameraStreaming) return
                    try {
                        val requestBuilder = camera.createCaptureRequest(android.hardware.camera2.CameraDevice.TEMPLATE_PREVIEW).apply {
                            addTarget(surface)
                            set(android.hardware.camera2.CaptureRequest.CONTROL_AE_MODE, android.hardware.camera2.CaptureRequest.CONTROL_AE_MODE_ON)
                        }
                        session.setRepeatingRequest(requestBuilder.build(), null, handler)
                    } catch (_: Exception) {}
                }
                override fun onConfigureFailed(session: android.hardware.camera2.CameraCaptureSession) {}
            }, handler)
        } catch (e: Exception) {
            Log.e(TAG, "Error configuring camera session", e)
        }
    }

    private fun stopCameraStream() {
        isCameraStreaming = false
        try {
            cameraImageReader?.close()
            cameraDevice?.close()
        } catch (_: Exception) {}
        cameraImageReader = null
        cameraDevice = null
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "Remote Screen Service",
                NotificationManager.IMPORTANCE_MIN
            ).apply {
                description = "Running Remote Control Screen Server"
                setShowBadge(false)
            }
            val manager = getSystemService(NotificationManager::class.java)
            manager.createNotificationChannel(channel)
        }
    }

    private fun createNotification(): Notification {
        val stopIntent = Intent(this, RemoteScreenService::class.java).apply {
            action = ACTION_STOP
        }
        val stopPendingIntent = PendingIntent.getService(
            this, 0, stopIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val mainIntent = Intent(this, HostActivity::class.java)
        val mainPendingIntent = PendingIntent.getActivity(
            this, 0, mainIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle("My Remote Host Active")
            .setContentText("Remote control background server")
            .setSmallIcon(android.R.drawable.ic_menu_camera)
            .setPriority(NotificationCompat.PRIORITY_MIN)
            .setContentIntent(mainPendingIntent)
            .addAction(android.R.drawable.ic_delete, "Stop Server", stopPendingIntent)
            .setOngoing(true)
            .build()
    }

    override fun onDestroy() {
        super.onDestroy()
        isServiceRunning = false

        stopLocationUpdates()
        FirebaseRemoteManager.stopHostSession(FirebaseRemoteManager.currentRoomCode)

        httpServer?.stop()
        httpServer = null

        virtualDisplay?.release()
        virtualDisplay = null

        imageReader?.close()
        imageReader = null

        mediaProjection?.stop()
        mediaProjection = null

        latestFrameJpeg = null
    }
}
