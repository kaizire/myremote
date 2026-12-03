package com.example.myremote

import android.app.Activity
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.util.DisplayMetrics
import android.util.Log
import android.view.WindowManager
import androidx.core.app.NotificationCompat
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.util.concurrent.atomic.AtomicBoolean

class RemoteScreenService : Service() {

    private var mediaProjection: MediaProjection? = null
    private var virtualDisplay: VirtualDisplay? = null
    private var imageReader: ImageReader? = null
    private var httpServer: RemoteHttpServer? = null

    @Volatile
    private var latestJpegFrame: ByteArray? = null
    @Volatile
    private var frameId: Long = 0
    private var captureThread: HandlerThread? = null
    private val encoding = AtomicBoolean(false)
    private var lastEncodeNs = 0L
    private var lastSample = 0
    private var paddedBitmap: Bitmap? = null
    private var tightBitmap: Bitmap? = null
    private var frameCanvas: Canvas? = null
    private val jpegBuffer = ByteArrayOutputStream(96 * 1024)

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        createNotificationChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val action = intent?.action
        if (action == ACTION_STOP) {
            stopSelf()
            return START_NOT_STICKY
        }

        val resultCode = intent?.getIntExtra(EXTRA_RESULT_CODE, Activity.RESULT_CANCELED) ?: Activity.RESULT_CANCELED
        val resultData = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            intent?.getParcelableExtra(EXTRA_RESULT_DATA, Intent::class.java)
        } else {
            @Suppress("DEPRECATION")
            intent?.getParcelableExtra(EXTRA_RESULT_DATA)
        }

        if (resultCode == Activity.RESULT_OK && resultData != null) {
            startForegroundServiceNotification()
            startScreenCapture(resultCode, resultData)
            startHttpServer()
            
            // Start Firebase Online Host Session
            FirebaseRemoteManager.init(this)
            val roomCode = FirebaseRemoteManager.getOrCreateRoomCode(this)
            FirebaseRemoteManager.startHostSession(this, roomCode) { cmd, x, y, x2, y2 ->
                handleFirebaseCommand(cmd, x, y, x2, y2)
            }
            
            isServiceRunning = true
        } else {
            stopSelf()
        }

        return START_STICKY
    }

    private fun startForegroundServiceNotification() {
        val ipAddress = NetworkUtils.getIpAddress(this)
        val stopIntent = Intent(this, RemoteScreenService::class.java).apply {
            action = ACTION_STOP
        }
        val stopPendingIntent = PendingIntent.getService(
            this, 0, stopIntent, PendingIntent.FLAG_IMMUTABLE
        )

        val mainIntent = Intent(this, MainActivity::class.java)
        val mainPendingIntent = PendingIntent.getActivity(
            this, 0, mainIntent, PendingIntent.FLAG_IMMUTABLE
        )

        val notification: Notification = NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle("My Remote Server Active")
            .setContentText("Connect at http://$ipAddress:8080")
            .setSmallIcon(R.mipmap.ic_launcher)
            .setContentIntent(mainPendingIntent)
            .addAction(android.R.drawable.ic_menu_close_clear_cancel, "Stop Server", stopPendingIntent)
            .setOngoing(true)
            .build()

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val serviceType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION
            } else {
                0
            }
            startForeground(NOTIFICATION_ID, notification, serviceType)
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
    }

    private fun startScreenCapture(resultCode: Int, resultData: Intent) {
        val mpManager = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        mediaProjection = mpManager.getMediaProjection(resultCode, resultData)

        val windowManager = getSystemService(Context.WINDOW_SERVICE) as WindowManager
        val metrics = DisplayMetrics()
        @Suppress("DEPRECATION")
        windowManager.defaultDisplay.getRealMetrics(metrics)

        val targetWidth = minOf(metrics.widthPixels, 640).coerceAtLeast(1)
        val scale = targetWidth.toFloat() / metrics.widthPixels.coerceAtLeast(1)
        val width = targetWidth
        val height = (metrics.heightPixels * scale).toInt().coerceAtLeast(1)
        val density = metrics.densityDpi

        imageReader = ImageReader.newInstance(width, height, PixelFormat.RGBA_8888, 2)
        val thread = HandlerThread("remote-capture").also { it.start() }
        captureThread = thread
        val captureHandler = Handler(thread.looper)
        virtualDisplay = mediaProjection?.createVirtualDisplay(
            "MyRemoteScreen",
            width,
            height,
            density,
            DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
            imageReader?.surface,
            null,
            captureHandler
        )

        imageReader?.setOnImageAvailableListener({ reader ->
            val image = reader.acquireLatestImage() ?: return@setOnImageAvailableListener
            if (!encoding.compareAndSet(false, true)) {
                image.close()
                return@setOnImageAvailableListener
            }
            try {
                val planes = image.planes
                val buffer: ByteBuffer = planes[0].buffer
                val pixelStride = planes[0].pixelStride
                val rowStride = planes[0].rowStride
                val rowPadding = rowStride - pixelStride * width
                val paddedWidth = width + rowPadding / pixelStride

                var padded = paddedBitmap
                if (padded == null || padded.width != paddedWidth || padded.height != height) {
                    padded?.recycle()
                    padded = Bitmap.createBitmap(paddedWidth, height, Bitmap.Config.ARGB_8888)
                    paddedBitmap = padded
                }
                buffer.rewind()
                padded.copyPixelsFromBuffer(buffer)

                val frame = if (rowPadding == 0) {
                    padded
                } else {
                    var tight = tightBitmap
                    if (tight == null || tight.width != width || tight.height != height) {
                        tight?.recycle()
                        tight = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
                        tightBitmap = tight
                        frameCanvas = Canvas(tight)
                    }
                    frameCanvas?.drawBitmap(padded, 0f, 0f, null)
                    tight
                }

                val sample = sampleFrame(frame)
                val now = System.nanoTime()
                if (sample == lastSample) return@setOnImageAvailableListener
                if (now - lastEncodeNs < 40_000_000L) return@setOnImageAvailableListener
                lastSample = sample
                lastEncodeNs = now

                val jpegBytes = encodeFrame(frame)
                latestJpegFrame = jpegBytes
                frameId++

                val roomCode = FirebaseRemoteManager.currentRoomCode
                if (roomCode.isNotEmpty()) {
                    FirebaseRemoteManager.publishFrame(roomCode, jpegBytes)
                }
            } catch (e: Exception) {
                Log.e(TAG, "Error processing frame", e)
            } finally {
                image.close()
                encoding.set(false)
            }
        }, captureHandler)
    }

    private fun sampleFrame(bitmap: Bitmap): Int {
        val w = bitmap.width
        val h = bitmap.height
        if (w <= 0 || h <= 0) return 0
        var hash = 17
        val stepX = (w / 20).coerceAtLeast(1)
        val stepY = (h / 28).coerceAtLeast(1)
        var y = stepY / 2
        while (y < h) {
            var x = stepX / 2
            while (x < w) {
                hash = 31 * hash + bitmap.getPixel(x, y)
                x += stepX
            }
            y += stepY
        }
        return hash
    }

    private fun encodeFrame(bitmap: Bitmap): ByteArray {
        jpegBuffer.reset()
        bitmap.compress(Bitmap.CompressFormat.JPEG, 48, jpegBuffer)
        if (jpegBuffer.size() > 80_000) {
            jpegBuffer.reset()
            bitmap.compress(Bitmap.CompressFormat.JPEG, 34, jpegBuffer)
        }
        return jpegBuffer.toByteArray()
    }

    private fun startHttpServer() {
        httpServer = RemoteHttpServer(this, 8080, { latestJpegFrame }, { frameId })
        httpServer?.start()
    }

    private fun handleFirebaseCommand(cmd: String, x: Float?, y: Float?, x2: Float?, y2: Float?) {
        val windowManager = getSystemService(Context.WINDOW_SERVICE) as WindowManager
        val metrics = DisplayMetrics()
        @Suppress("DEPRECATION")
        windowManager.defaultDisplay.getRealMetrics(metrics)

        when (cmd) {
            "screen_off" -> {
                val success = RemoteAccessibilityService.instance?.lockScreen() ?: false
                if (!success) {
                    val dpm = getSystemService(Context.DEVICE_POLICY_SERVICE) as android.app.admin.DevicePolicyManager
                    val compName = android.content.ComponentName(this, RemoteDeviceAdminReceiver::class.java)
                    if (dpm.isAdminActive(compName)) {
                        dpm.lockNow()
                    }
                }
            }
            "screen_on" -> {
                val intent = Intent(this, WakeActivity::class.java).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT)
                }
                startActivity(intent)
            }
            "power_menu" -> RemoteAccessibilityService.instance?.openPowerMenu()
            "back" -> RemoteAccessibilityService.instance?.pressBack()
            "home" -> RemoteAccessibilityService.instance?.pressHome()
            "recents" -> RemoteAccessibilityService.instance?.pressRecents()
            "tap" -> {
                if (x != null && y != null) {
                    RemoteAccessibilityService.instance?.tap(x, y, metrics.widthPixels, metrics.heightPixels)
                }
            }
            "swipe" -> {
                if (x != null && y != null && x2 != null && y2 != null) {
                    RemoteAccessibilityService.instance?.swipe(x, y, x2, y2, 120, metrics.widthPixels, metrics.heightPixels)
                }
            }
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        isServiceRunning = false
        FirebaseRemoteManager.stopHostSession(FirebaseRemoteManager.currentRoomCode)
        httpServer?.stop()
        virtualDisplay?.release()
        imageReader?.setOnImageAvailableListener(null, null)
        imageReader?.close()
        captureThread?.quitSafely()
        captureThread = null
        paddedBitmap?.recycle()
        tightBitmap?.recycle()
        paddedBitmap = null
        tightBitmap = null
        frameCanvas = null
        mediaProjection?.stop()
        Log.d(TAG, "Service destroyed")
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "My Remote Service Channel",
                NotificationManager.IMPORTANCE_LOW
            )
            val manager = getSystemService(NotificationManager::class.java)
            manager?.createNotificationChannel(channel)
        }
    }

    companion object {
        const val CHANNEL_ID = "MyRemoteScreenServiceChannel"
        const val NOTIFICATION_ID = 1001
        const val EXTRA_RESULT_CODE = "EXTRA_RESULT_CODE"
        const val EXTRA_RESULT_DATA = "EXTRA_RESULT_DATA"
        const val ACTION_STOP = "ACTION_STOP"
        const val TAG = "RemoteScreenService"

        @Volatile
        var isServiceRunning = false
    }
}
