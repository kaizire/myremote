package com.example.myremote.host

import android.app.admin.DevicePolicyManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.util.Log
import com.example.myremote.core.ConnectedDevice
import java.io.BufferedOutputStream
import java.io.BufferedReader
import java.io.InputStreamReader
import java.io.OutputStream
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors

class RemoteHttpServer(
    private val context: Context,
    private val port: Int = 8080,
    private val frameProvider: () -> ByteArray?,
    private val frameIdProvider: () -> Long = { 0L }
) {
    private var serverSocket: ServerSocket? = null
    @Volatile
    private var isRunning = false
    private val threadPool = Executors.newFixedThreadPool(10)

    private val devicesMap = ConcurrentHashMap<String, ConnectedDevice>()

    fun start() {
        if (isRunning) return
        try {
            serverSocket = ServerSocket(port)
            isRunning = true
            instance = this
            Log.d(TAG, "Server started on port $port")
            threadPool.execute {
                while (isRunning && !serverSocket!!.isClosed) {
                    try {
                        val client = serverSocket!!.accept()
                        threadPool.execute { handleClient(client) }
                    } catch (e: Exception) {
                        if (isRunning) Log.e(TAG, "Accept error", e)
                    }
                }
            }
        } catch (e: Exception) {
            Log.e(TAG, "Server start error", e)
        }
    }

    fun stop() {
        isRunning = false
        if (instance == this) {
            instance = null
        }
        try {
            serverSocket?.close()
        } catch (e: Exception) {
            e.printStackTrace()
        }
        threadPool.shutdownNow()
    }

    fun getConnectedDevices(): List<ConnectedDevice> {
        val now = System.currentTimeMillis()
        return devicesMap.values.filter { (now - it.lastActiveTime) < 120_000 || it.isBlocked }.toList()
    }

    fun setDeviceBlocked(ip: String, blocked: Boolean) {
        val device = devicesMap[ip]
        if (device != null) {
            device.isBlocked = blocked
        } else {
            devicesMap[ip] = ConnectedDevice(
                ipAddress = ip,
                userAgent = "Manually Blocked",
                deviceType = "Unknown",
                isBlocked = blocked
            )
        }
    }

    private fun updateDeviceActivity(ip: String, userAgent: String) {
        val now = System.currentTimeMillis()
        val device = devicesMap[ip]
        if (device != null) {
            device.lastActiveTime = now
            device.requestCount += 1
        } else {
            val deviceType = parseDeviceType(userAgent)
            devicesMap[ip] = ConnectedDevice(
                ipAddress = ip,
                userAgent = userAgent,
                deviceType = deviceType,
                firstConnectedTime = now,
                lastActiveTime = now,
                requestCount = 1
            )
        }
    }

    private fun parseDeviceType(userAgent: String): String {
        return when {
            userAgent.contains("Android", ignoreCase = true) -> "Android Phone"
            userAgent.contains("iPhone", ignoreCase = true) -> "iPhone"
            userAgent.contains("iPad", ignoreCase = true) -> "iPad"
            userAgent.contains("Windows", ignoreCase = true) -> "Windows PC"
            userAgent.contains("Macintosh", ignoreCase = true) || userAgent.contains("Mac OS", ignoreCase = true) -> "Mac PC"
            userAgent.contains("Linux", ignoreCase = true) -> "Linux PC"
            else -> "Web Client"
        }
    }

    private fun handleClient(socket: Socket) {
        try {
            val clientIp = socket.inetAddress?.hostAddress ?: "127.0.0.1"

            socket.tcpNoDelay = true
            socket.keepAlive = true
            socket.use { client ->
                val input = BufferedReader(InputStreamReader(client.getInputStream()))
                val output = client.getOutputStream()

                val requestLine = input.readLine() ?: return
                var userAgent = "Web Client"

                var headerLine: String?
                while (input.readLine().also { headerLine = it } != null && headerLine!!.isNotEmpty()) {
                    if (headerLine!!.startsWith("User-Agent:", ignoreCase = true)) {
                        userAgent = headerLine!!.substringAfter(":").trim()
                    }
                }

                val device = devicesMap[clientIp]
                if (device != null && device.isBlocked) {
                    serve403(output, "Access Blocked by Host Admin")
                    return
                }

                updateDeviceActivity(clientIp, userAgent)

                val parts = requestLine.split(" ")
                if (parts.size < 2) return
                val uriStr = parts[1]
                val uri = Uri.parse(uriStr)
                val path = uri.path ?: "/"

                when {
                    path == "/" -> serveWebPage(output)
                    path == "/stream" -> serveMjpegStream(output, clientIp)
                    path == "/frame.jpg" -> serveSingleFrame(output)
                    path == "/latest.jpg" -> serveLatestFrame(output, uri.getQueryParameter("since")?.toLongOrNull() ?: -1L)
                    path == "/api/status" -> serveStatus(output)
                    path == "/api/devices" -> serveDevicesList(output)
                    path.startsWith("/api/command") -> handleCommand(uri, output)
                    else -> serve404(output)
                }
            }
        } catch (e: Exception) {
            Log.e(TAG, "Client error", e)
        }
    }

    private fun serveStatus(output: OutputStream) {
        val json = """{"status":"online","service":"MyRemoteHost","serverTime":${System.currentTimeMillis()}}"""
        val response = "HTTP/1.1 200 OK\r\n" +
            "Content-Type: application/json\r\n" +
            "Access-Control-Allow-Origin: *\r\n" +
            "Content-Length: ${json.length}\r\n" +
            "Connection: close\r\n\r\n" + json
        output.write(response.toByteArray())
        output.flush()
    }

    private fun serveDevicesList(output: OutputStream) {
        val devices = getConnectedDevices()
        val jsonList = devices.joinToString(",") { d ->
            """{"ip":"${d.ipAddress}","type":"${d.deviceType}","blocked":${d.isBlocked},"lastActive":${d.lastActiveTime}}"""
        }
        val json = """{"count":${devices.size},"devices":[$jsonList]}"""
        val response = "HTTP/1.1 200 OK\r\n" +
            "Content-Type: application/json\r\n" +
            "Access-Control-Allow-Origin: *\r\n" +
            "Content-Length: ${json.length}\r\n" +
            "Connection: close\r\n\r\n" + json
        output.write(response.toByteArray())
        output.flush()
    }

    private fun serveSingleFrame(output: OutputStream) {
        val frame = frameProvider()
        if (frame != null && frame.isNotEmpty()) {
            val headers = "HTTP/1.1 200 OK\r\n" +
                "Content-Type: image/jpeg\r\n" +
                "Content-Length: ${frame.size}\r\n" +
                "Access-Control-Allow-Origin: *\r\n" +
                "Cache-Control: no-cache, no-store, must-revalidate\r\n" +
                "Connection: close\r\n\r\n"
            output.write(headers.toByteArray())
            output.write(frame)
            output.flush()
        } else {
            serve503(output, "No frame available yet. Is screen sharing active?")
        }
    }

    private fun serveLatestFrame(output: OutputStream, clientFrameId: Long) {
        val startTime = System.currentTimeMillis()
        var currentFrameId = frameIdProvider()
        while (currentFrameId <= clientFrameId && isRunning && (System.currentTimeMillis() - startTime) < 2500) {
            try {
                Thread.sleep(30)
            } catch (_: InterruptedException) {
                break
            }
            currentFrameId = frameIdProvider()
        }

        val frame = frameProvider()
        if (frame != null && frame.isNotEmpty()) {
            val headers = "HTTP/1.1 200 OK\r\n" +
                "Content-Type: image/jpeg\r\n" +
                "Content-Length: ${frame.size}\r\n" +
                "X-Frame-Id: $currentFrameId\r\n" +
                "Access-Control-Allow-Origin: *\r\n" +
                "Cache-Control: no-cache, no-store, must-revalidate\r\n" +
                "Connection: close\r\n\r\n"
            output.write(headers.toByteArray())
            output.write(frame)
            output.flush()
        } else {
            serve503(output, "No frame available yet")
        }
    }

    private fun serveMjpegStream(output: OutputStream, clientIp: String) {
        val bufferedOutput = BufferedOutputStream(output)
        val boundary = "mjpegframeboundary"

        val header = "HTTP/1.1 200 OK\r\n" +
            "Content-Type: multipart/x-mixed-replace; boundary=$boundary\r\n" +
            "Cache-Control: no-cache, no-store, must-revalidate\r\n" +
            "Pragma: no-cache\r\n" +
            "Access-Control-Allow-Origin: *\r\n" +
            "Connection: close\r\n\r\n"

        bufferedOutput.write(header.toByteArray())
        bufferedOutput.flush()

        var lastFrameId = -1L

        while (isRunning) {
            try {
                val dev = devicesMap[clientIp]
                if (dev != null && dev.isBlocked) {
                    break
                }
                updateDeviceActivity(clientIp, dev?.userAgent ?: "Web Client Stream")

                val currentFrameId = frameIdProvider()
                if (currentFrameId != lastFrameId) {
                    val frame = frameProvider()
                    if (frame != null && frame.isNotEmpty()) {
                        val partHeader = "--$boundary\r\n" +
                            "Content-Type: image/jpeg\r\n" +
                            "Content-Length: ${frame.size}\r\n\r\n"

                        bufferedOutput.write(partHeader.toByteArray())
                        bufferedOutput.write(frame)
                        bufferedOutput.write("\r\n".toByteArray())
                        bufferedOutput.flush()

                        lastFrameId = currentFrameId
                    }
                }
                Thread.sleep(40)
            } catch (e: Exception) {
                break
            }
        }
    }

    private fun handleCommand(uri: Uri, output: OutputStream) {
        val cmd = uri.getQueryParameter("cmd") ?: ""
        var success = false
        var msg = "Unknown command"

        when (cmd) {
            "screen_off" -> {
                val accessibility = RemoteAccessibilityService.instance
                if (accessibility != null && accessibility.lockScreen()) {
                    success = true
                    msg = "Screen locked via Accessibility"
                } else {
                    val dpm = context.getSystemService(Context.DEVICE_POLICY_SERVICE) as DevicePolicyManager
                    val compName = ComponentName(context, RemoteDeviceAdminReceiver::class.java)
                    if (dpm.isAdminActive(compName)) {
                        dpm.lockNow()
                        success = true
                        msg = "Screen locked via Device Admin"
                    } else {
                        msg = "Permission required: Enable Accessibility Service or Device Admin"
                    }
                }
            }

            "screen_on" -> {
                try {
                    val wakeIntent = Intent(context, WakeActivity::class.java).apply {
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                    }
                    context.startActivity(wakeIntent)

                    val powerManager = context.getSystemService(Context.POWER_SERVICE) as PowerManager
                    @Suppress("DEPRECATION")
                    val wakeLock = powerManager.newWakeLock(
                        PowerManager.FULL_WAKE_LOCK or
                        PowerManager.ACQUIRE_CAUSES_WAKEUP or
                        PowerManager.ON_AFTER_RELEASE,
                        "MyRemoteHost:CommandWakeLock"
                    )
                    wakeLock.acquire(3000)

                    success = true
                    msg = "Screen woke up successfully"
                } catch (e: Exception) {
                    msg = "Failed to wake up: ${e.message}"
                }
            }

            "power_menu" -> {
                val accessibility = RemoteAccessibilityService.instance
                if (accessibility != null && accessibility.openPowerMenu()) {
                    success = true
                    msg = "Power menu opened"
                } else {
                    msg = "Enable Accessibility Service to open Power Menu"
                }
            }

            "blur_on" -> {
                RemoteScreenService.isScreenBlurred = true
                success = true
                msg = "Privacy Screen Blur turned ON"
            }

            "blur_off" -> {
                RemoteScreenService.isScreenBlurred = false
                success = true
                msg = "Privacy Screen Blur turned OFF"
            }

            "blur_toggle" -> {
                RemoteScreenService.isScreenBlurred = !RemoteScreenService.isScreenBlurred
                success = true
                msg = "Privacy Screen Blur set to ${RemoteScreenService.isScreenBlurred}"
            }

            "back" -> {
                val accessibility = RemoteAccessibilityService.instance
                if (accessibility != null && accessibility.pressBack()) {
                    success = true
                    msg = "Back pressed"
                } else {
                    msg = "Enable Accessibility Service"
                }
            }

            "home" -> {
                val accessibility = RemoteAccessibilityService.instance
                if (accessibility != null && accessibility.pressHome()) {
                    success = true
                    msg = "Home pressed"
                } else {
                    msg = "Enable Accessibility Service"
                }
            }

            "recents" -> {
                val accessibility = RemoteAccessibilityService.instance
                if (accessibility != null && accessibility.pressRecents()) {
                    success = true
                    msg = "Recents pressed"
                } else {
                    msg = "Enable Accessibility Service"
                }
            }

            "flashlight_on" -> {
                try {
                    val cameraManager = context.getSystemService(Context.CAMERA_SERVICE) as android.hardware.camera2.CameraManager
                    val cameraId = cameraManager.cameraIdList[0]
                    cameraManager.setTorchMode(cameraId, true)
                    success = true
                    msg = "Flashlight turned ON"
                } catch (e: Exception) {
                    msg = "Flashlight error: ${e.message}"
                }
            }

            "flashlight_off" -> {
                try {
                    val cameraManager = context.getSystemService(Context.CAMERA_SERVICE) as android.hardware.camera2.CameraManager
                    val cameraId = cameraManager.cameraIdList[0]
                    cameraManager.setTorchMode(cameraId, false)
                    success = true
                    msg = "Flashlight turned OFF"
                } catch (e: Exception) {
                    msg = "Flashlight error: ${e.message}"
                }
            }

            "vibrate" -> {
                try {
                    val vibrator = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                        val vm = context.getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as android.os.VibratorManager
                        vm.defaultVibrator
                    } else {
                        @Suppress("DEPRECATION")
                        context.getSystemService(Context.VIBRATOR_SERVICE) as android.os.Vibrator
                    }
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                        vibrator.vibrate(android.os.VibrationEffect.createOneShot(2000, android.os.VibrationEffect.DEFAULT_AMPLITUDE))
                    } else {
                        @Suppress("DEPRECATION")
                        vibrator.vibrate(2000)
                    }
                    success = true
                    msg = "Phone vibrating..."
                } catch (e: Exception) {
                    msg = "Vibrate error: ${e.message}"
                }
            }

            "volume_up" -> {
                try {
                    val am = context.getSystemService(Context.AUDIO_SERVICE) as android.media.AudioManager
                    am.adjustStreamVolume(android.media.AudioManager.STREAM_MUSIC, android.media.AudioManager.ADJUST_RAISE, android.media.AudioManager.FLAG_SHOW_UI)
                    success = true
                    msg = "Volume increased"
                } catch (e: Exception) {
                    msg = "Volume error: ${e.message}"
                }
            }

            "volume_down" -> {
                try {
                    val am = context.getSystemService(Context.AUDIO_SERVICE) as android.media.AudioManager
                    am.adjustStreamVolume(android.media.AudioManager.STREAM_MUSIC, android.media.AudioManager.ADJUST_LOWER, android.media.AudioManager.FLAG_SHOW_UI)
                    success = true
                    msg = "Volume decreased"
                } catch (e: Exception) {
                    msg = "Volume error: ${e.message}"
                }
            }

            "tap" -> {
                val x = uri.getQueryParameter("x")?.toFloatOrNull() ?: 0.5f
                val y = uri.getQueryParameter("y")?.toFloatOrNull() ?: 0.5f
                val accessibility = RemoteAccessibilityService.instance
                if (accessibility != null && accessibility.performTap(x, y)) {
                    success = true
                    msg = "Tap executed at ($x, $y)"
                } else {
                    msg = "Enable Accessibility Service to perform touch taps"
                }
            }

            "swipe" -> {
                val x1 = uri.getQueryParameter("x1")?.toFloatOrNull() ?: 0.5f
                val y1 = uri.getQueryParameter("y1")?.toFloatOrNull() ?: 0.8f
                val x2 = uri.getQueryParameter("x2")?.toFloatOrNull() ?: 0.5f
                val y2 = uri.getQueryParameter("y2")?.toFloatOrNull() ?: 0.2f
                val accessibility = RemoteAccessibilityService.instance
                if (accessibility != null && accessibility.performSwipe(x1, y1, x2, y2)) {
                    success = true
                    msg = "Swipe executed"
                } else {
                    msg = "Enable Accessibility Service to perform swipes"
                }
            }
        }

        val json = """{"success":$success,"message":"$msg","command":"$cmd"}"""
        val response = "HTTP/1.1 ${if (success) "200 OK" else "400 Bad Request"}\r\n" +
            "Content-Type: application/json\r\n" +
            "Access-Control-Allow-Origin: *\r\n" +
            "Content-Length: ${json.length}\r\n" +
            "Connection: close\r\n\r\n" + json
        output.write(response.toByteArray())
        output.flush()
    }

    private fun serveWebPage(output: OutputStream) {
        val html = """
<!DOCTYPE html>
<html lang="en">
<head>
    <meta charset="UTF-8">
    <meta name="viewport" content="width=device-width, initial-scale=1.0, maximum-scale=1.0, user-scalable=no">
    <title>My Remote Controller</title>
    <style>
        * { box-sizing: border-box; margin: 0; padding: 0; }
        body { font-family: -apple-system, BlinkMacSystemFont, "Segoe UI", Roboto, sans-serif; background: #0f172a; color: #f8fafc; display: flex; flex-direction: column; align-items: center; min-height: 100vh; padding: 12px; }
        header { width: 100%; max-width: 440px; margin-bottom: 12px; text-align: center; }
        h1 { font-size: 1.4rem; color: #38bdf8; }
        p.sub { font-size: 0.85rem; color: #94a3b8; margin-top: 4px; }
        .screen-wrapper { position: relative; border: 3px solid #334155; border-radius: 20px; overflow: hidden; background: #000; width: 100%; max-width: 440px; aspect-ratio: 9 / 19.5; touch-action: none; display: flex; align-items: center; justify-content: center; }
        .screen-img { width: 100%; height: 100%; object-fit: contain; display: block; cursor: pointer; user-select: none; }
        .controls { display: grid; grid-template-columns: repeat(3, 1fr); gap: 8px; width: 100%; max-width: 440px; margin-top: 14px; }
        button { background: #1e293b; color: #f8fafc; border: 1px solid #334155; padding: 12px 6px; border-radius: 10px; font-size: 0.85rem; font-weight: 600; cursor: pointer; display: flex; flex-direction: column; align-items: center; justify-content: center; gap: 4px; }
        button:active { background: #334155; transform: scale(0.97); }
        .btn-danger { background: #7f1d1d; border-color: #991b1b; color: #fecaca; }
        .btn-success { background: #14532d; border-color: #166534; color: #bbf7d0; }
        .btn-warning { background: #854d0e; border-color: #a16207; color: #fef08a; }
        .toast { position: fixed; bottom: 20px; background: #0284c7; color: white; padding: 10px 18px; border-radius: 20px; font-size: 0.85rem; font-weight: 600; display: none; z-index: 100; box-shadow: 0 4px 12px rgba(0,0,0,0.4); }
    </style>
</head>
<body>
    <header>
        <h1>My Remote Host</h1>
        <p class="sub">Touch, Swipe &amp; Remote Control</p>
    </header>

    <div class="screen-wrapper">
        <img id="remoteScreen" class="screen-img" src="/frame.jpg" alt="Live Stream" />
    </div>

    <div class="controls">
        <button class="btn-danger" onclick="sendCmd('screen_off')"><span>⚡</span> Screen Off</button>
        <button class="btn-success" onclick="sendCmd('screen_on')"><span>💡</span> Screen On</button>
        <button class="btn-warning" onclick="sendCmd('power_menu')"><span>🔌</span> Power Menu</button>
        <button onclick="sendCmd('back')"><span>◀</span> Back</button>
        <button onclick="sendCmd('home')"><span>●</span> Home</button>
        <button onclick="sendCmd('recents')"><span>■</span> Recents</button>
    </div>

    <div id="toast" class="toast">Command sent</div>

    <script>
        const img = document.getElementById('remoteScreen');
        const toast = document.getElementById('toast');
        let currentFrameId = -1;

        function pollNextFrame() {
            const nextImg = new Image();
            nextImg.src = '/latest.jpg?since=' + currentFrameId + '&t=' + Date.now();
            nextImg.onload = () => {
                img.src = nextImg.src;
                pollNextFrame();
            };
            nextImg.onerror = () => {
                setTimeout(pollNextFrame, 500);
            };
        }
        pollNextFrame();

        function showToast(msg) {
            toast.innerText = msg;
            toast.style.display = 'block';
            setTimeout(() => { toast.style.display = 'none'; }, 1500);
        }

        function sendCmd(cmd) {
            fetch('/api/command?cmd=' + cmd)
                .then(r => r.json())
                .then(d => showToast(d.message))
                .catch(e => showToast('Failed: ' + e));
        }

        let touchStartX = 0, touchStartY = 0;
        img.addEventListener('pointerdown', (e) => {
            const rect = img.getBoundingClientRect();
            touchStartX = (e.clientX - rect.left) / rect.width;
            touchStartY = (e.clientY - rect.top) / rect.height;
        });

        img.addEventListener('pointerup', (e) => {
            const rect = img.getBoundingClientRect();
            const upX = (e.clientX - rect.left) / rect.width;
            const upY = (e.clientY - rect.top) / rect.height;

            const dx = Math.abs(upX - touchStartX);
            const dy = Math.abs(upY - touchStartY);

            if (dx < 0.03 && dy < 0.03) {
                fetch('/api/command?cmd=tap&x=' + touchStartX.toFixed(4) + '&y=' + touchStartY.toFixed(4))
                    .then(r => r.json())
                    .then(d => showToast(d.message));
            } else {
                fetch('/api/command?cmd=swipe&x1=' + touchStartX.toFixed(4) + '&y1=' + touchStartY.toFixed(4) + '&x2=' + upX.toFixed(4) + '&y2=' + upY.toFixed(4))
                    .then(r => r.json())
                    .then(d => showToast(d.message));
            }
        });
    </script>
</body>
</html>
        """.trimIndent()

        val response = "HTTP/1.1 200 OK\r\n" +
            "Content-Type: text/html; charset=utf-8\r\n" +
            "Content-Length: ${html.toByteArray().size}\r\n" +
            "Connection: close\r\n\r\n" + html
        output.write(response.toByteArray())
        output.flush()
    }

    private fun serve403(output: OutputStream, msg: String) {
        val json = """{"error":"Forbidden","message":"$msg"}"""
        val response = "HTTP/1.1 403 Forbidden\r\n" +
            "Content-Type: application/json\r\n" +
            "Content-Length: ${json.length}\r\n" +
            "Connection: close\r\n\r\n" + json
        output.write(response.toByteArray())
        output.flush()
    }

    private fun serve404(output: OutputStream) {
        val body = "404 Not Found"
        val response = "HTTP/1.1 404 Not Found\r\nContent-Type: text/plain\r\nContent-Length: ${body.length}\r\n\r\n" + body
        output.write(response.toByteArray())
        output.flush()
    }

    private fun serve503(output: OutputStream, message: String) {
        val json = """{"error":"Service Unavailable","message":"$message"}"""
        val response = "HTTP/1.1 503 Service Unavailable\r\nContent-Type: application/json\r\nContent-Length: ${json.length}\r\n\r\n" + json
        output.write(response.toByteArray())
        output.flush()
    }

    companion object {
        private const val TAG = "RemoteHttpServer"
        @Volatile
        var instance: RemoteHttpServer? = null
            private set
    }
}
