package com.example.myremote

import android.app.admin.DevicePolicyManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.PowerManager
import android.util.Log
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
        // Consider devices active if last activity within 2 minutes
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

                // Check block status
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
                    path == "/latest.jpg" -> serveLatestFrame(output)
                    path == "/api/status" -> serveStatus(output)
                    path == "/api/devices" -> serveDevicesList(output)
                    path.startsWith("/api/command") -> handleCommand(uri, output)
                    else -> serve404(output)
                }
            }
        } catch (e: Exception) {
            Log.d(TAG, "Client socket handled/closed")
        }
    }

    private fun serveWebPage(output: OutputStream) {
        val html = """
            <!DOCTYPE html>
            <html lang="en">
            <head>
                <meta charset="UTF-8">
                <meta name="viewport" content="width=device-width, initial-scale=1.0, maximum-scale=1.0, user-scalable=no">
                <title>My Remote - Live Screen &amp; Remote Control</title>
                <style>
                    * { box-sizing: border-box; margin: 0; padding: 0; }
                    body {
                        font-family: -apple-system, BlinkMacSystemFont, "Segoe UI", Roboto, Helvetica, Arial, sans-serif;
                        background: #0f172a;
                        color: #f8fafc;
                        display: flex;
                        flex-direction: column;
                        align-items: center;
                        min-height: 100vh;
                        padding: 4px;
                    }
                    header { display: none; }
                    h1 { font-size: 1.3rem; color: #38bdf8; }
                    .badge {
                        background: #22c55e;
                        color: #052e16;
                        padding: 4px 8px;
                        border-radius: 12px;
                        font-size: 0.75rem;
                        font-weight: 700;
                    }
                    .container {
                        display: flex;
                        flex-direction: column;
                        align-items: center;
                        max-width: 440px;
                        width: 100%;
                        gap: 6px;
                    }
                    .screen-wrapper {
                        position: relative;
                        border: 3px solid #334155;
                        border-radius: 28px;
                        overflow: hidden;
                        background: #000;
                        width: 100%;
                        aspect-ratio: 9 / 19.5;
                        touch-action: none;
                    }
                    .screen-img {
                        width: 100%;
                        height: 100%;
                        object-fit: contain;
                        background: #000;
                        display: block;
                        cursor: pointer;
                        user-select: none;
                        -webkit-user-drag: none;
                    }
                    .controls-grid {
                        width: 100%;
                        display: grid;
                        grid-template-columns: repeat(3, 1fr);
                        gap: 8px;
                    }
                    button {
                        background: #1e293b;
                        color: #e2e8f0;
                        border: 1px solid #475569;
                        padding: 12px 8px;
                        border-radius: 10px;
                        font-weight: 600;
                        font-size: 0.85rem;
                        cursor: pointer;
                        transition: all 0.15s ease-in-out;
                        display: flex;
                        align-items: center;
                        justify-content: center;
                        gap: 4px;
                        box-shadow: 0 2px 5px rgba(0,0,0,0.2);
                    }
                    button:active {
                        transform: scale(0.95);
                        background: #334155;
                    }
                    .btn-danger { background: #7f1d1d; border-color: #991b1b; color: #fecaca; }
                    .btn-danger:active { background: #991b1b; }
                    .btn-success { background: #14532d; border-color: #166534; color: #bbf7d0; }
                    .btn-success:active { background: #166534; }
                    .btn-warning { background: #854d0e; border-color: #a16207; color: #fef08a; }
                    .btn-warning:active { background: #a16207; }

                    .info-card {
                        background: #1e293b;
                        border-radius: 10px;
                        padding: 12px;
                        width: 100%;
                        font-size: 0.8rem;
                        color: #94a3b8;
                        line-height: 1.5;
                        border: 1px solid #334155;
                    }
                    .info-card b { color: #e2e8f0; }
                    #status-msg {
                        font-size: 0.75rem;
                        color: #06b6d4;
                        text-align: center;
                        min-height: 1.2em;
                    }
                </style>
            </head>
            <body>
                <header>
                    <h1>📱 Remote Screen &amp; Control</h1>
                    <span class="badge">LIVE</span>
                </header>

                <div class="container">
                    <div class="screen-wrapper">
                        <img id="screen" class="screen-img" alt="Target Screen Stream" />
                    </div>

                    <div id="status-msg">Touch or drag on live screen above to interact</div>

                    <div class="controls-grid">
                        <button class="btn-danger" onclick="sendCmd('screen_off')">⚡ Screen Off</button>
                        <button class="btn-success" onclick="sendCmd('screen_on')">💡 Screen On</button>
                        <button class="btn-warning" onclick="sendCmd('power_menu')">🔌 Power Menu</button>
                        
                        <button onclick="sendCmd('back')">🔙 Back</button>
                        <button onclick="sendCmd('home')">🏠 Home</button>
                        <button onclick="sendCmd('recents')">📱 Recents</button>
                    </div>

                    <div class="info-card">
                        <b>How to Remote Control:</b><br/>
                        • <b>Tap Screen:</b> Tap anywhere on the live screen to click elements.<br/>
                        • <b>Swipe / Scroll:</b> Drag your mouse or finger across the live screen.<br/>
                        • ⚡ <b>Screen Off:</b> Locks &amp; turns off screen.<br/>
                        • 💡 <b>Screen On:</b> Wakes up target phone screen remotely.<br/>
                        • 🔌 <b>Power Menu:</b> Brings up system Shutdown / Restart menu on target.
                    </div>
                </div>

                <script>
                    const img = document.getElementById('screen');
                    const statusMsg = document.getElementById('status-msg');

                    async function watchScreen() {
                        let shown = null;
                        while (true) {
                            try {
                                const res = await fetch('/latest.jpg', { cache: 'no-store' });
                                if (!res.ok) throw new Error('no frame');
                                const blob = await res.blob();
                                const next = URL.createObjectURL(blob);
                                img.src = next;
                                if (shown) URL.revokeObjectURL(shown);
                                shown = next;
                            } catch (err) {
                                await new Promise(function(resolve) { setTimeout(resolve, 80); });
                            }
                        }
                    }
                    watchScreen();

                    function sendCmd(cmd) {
                        statusMsg.textContent = 'Sending ' + cmd + '...';
                        fetch('/api/command?cmd=' + cmd)
                            .then(r => r.json())
                            .then(data => {
                                statusMsg.textContent = data.message || 'Command executed';
                            })
                            .catch(err => {
                                statusMsg.textContent = 'Error: ' + err.message;
                            });
                    }

                    let startX = 0, startY = 0, startTime = 0;
                    let isDragging = false;

                    function getCoords(e) {
                        const rect = img.getBoundingClientRect();
                        const clientX = e.touches ? e.touches[0].clientX : e.clientX;
                        const clientY = e.touches ? e.touches[0].clientY : e.clientY;
                        return {
                            x: (clientX - rect.left) / rect.width,
                            y: (clientY - rect.top) / rect.height
                        };
                    }

                    img.addEventListener('pointerdown', function(e) {
                        e.preventDefault();
                        isDragging = true;
                        const coords = getCoords(e);
                        startX = coords.x;
                        startY = coords.y;
                        startTime = Date.now();
                    });

                    img.addEventListener('pointerup', function(e) {
                        if (!isDragging) return;
                        isDragging = false;
                        const coords = getCoords(e);
                        const endX = coords.x;
                        const endY = coords.y;
                        const duration = Date.now() - startTime;

                        const dx = Math.abs(endX - startX);
                        const dy = Math.abs(endY - startY);

                        if (dx < 0.03 && dy < 0.03) {
                            statusMsg.textContent = 'Tapping at (' + startX.toFixed(2) + ', ' + startY.toFixed(2) + ')...';
                            fetch('/api/command?cmd=tap&x=' + startX.toFixed(4) + '&y=' + startY.toFixed(4))
                                .then(r => r.json())
                                .then(data => { statusMsg.textContent = data.message; });
                        } else {
                            statusMsg.textContent = 'Swiping...';
                            fetch('/api/command?cmd=swipe&x1=' + startX.toFixed(4) + '&y1=' + startY.toFixed(4) +
                                  '&x2=' + endX.toFixed(4) + '&y2=' + endY.toFixed(4) + '&duration=' + duration)
                                .then(r => r.json())
                                .then(data => { statusMsg.textContent = data.message; });
                        }
                    });

                    img.addEventListener('pointercancel', function() { isDragging = false; });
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

    private fun serveMjpegStream(output: OutputStream, clientIp: String) {
        val bufferedOut = BufferedOutputStream(output)
        val header = "HTTP/1.1 200 OK\r\n" +
                "Content-Type: multipart/x-mixed-replace; boundary=--jpgframe\r\n" +
                "Cache-Control: no-cache, no-store, must-revalidate\r\n" +
                "Pragma: no-cache\r\n" +
                "Connection: close\r\n\r\n"

        bufferedOut.write(header.toByteArray())
        bufferedOut.flush()

        val boundary = "\r\n--jpgframe\r\n"
        var lastFrameId = -1L

        while (isRunning) {
            val device = devicesMap[clientIp]
            if (device != null && device.isBlocked) {
                break
            }
            if (device != null) {
                device.lastActiveTime = System.currentTimeMillis()
            }

            val frameId = frameIdProvider()
            val frameBytes = frameProvider()
            if (frameBytes != null && frameBytes.isNotEmpty() && frameId != lastFrameId) {
                val frameHeader = "Content-Type: image/jpeg\r\n" +
                        "Content-Length: ${frameBytes.size}\r\n\r\n"
                try {
                    bufferedOut.write(boundary.toByteArray())
                    bufferedOut.write(frameHeader.toByteArray())
                    bufferedOut.write(frameBytes)
                    bufferedOut.flush()
                    lastFrameId = frameId
                } catch (e: Exception) {
                    break // Client disconnected
                }
            } else {
                try {
                    Thread.sleep(4)
                } catch (e: InterruptedException) {
                    break
                }
            }
        }
    }

    private fun serveLatestFrame(output: OutputStream) {
        val seen = frameIdProvider()
        var frame = frameProvider()
        val deadline = System.currentTimeMillis() + if (frame == null || frame.isEmpty()) 2000 else 300
        while (isRunning && System.currentTimeMillis() < deadline) {
            if (frameIdProvider() != seen) {
                frame = frameProvider()
                break
            }
            try {
                Thread.sleep(6)
            } catch (e: InterruptedException) {
                break
            }
        }
        if (frame == null || frame.isEmpty()) {
            serve404(output)
            return
        }
        val header = "HTTP/1.1 200 OK\r\n" +
                "Content-Type: image/jpeg\r\n" +
                "Content-Length: ${frame.size}\r\n" +
                "Cache-Control: no-store\r\n" +
                "Connection: close\r\n\r\n"
        output.write(header.toByteArray())
        output.write(frame)
        output.flush()
    }

    private fun serveSingleFrame(output: OutputStream) {
        val frameBytes = frameProvider()
        if (frameBytes != null && frameBytes.isNotEmpty()) {
            val header = "HTTP/1.1 200 OK\r\n" +
                    "Content-Type: image/jpeg\r\n" +
                    "Content-Length: ${frameBytes.size}\r\n" +
                    "Connection: close\r\n\r\n"
            output.write(header.toByteArray())
            output.write(frameBytes)
        } else {
            serve404(output)
        }
        output.flush()
    }

    private fun serveStatus(output: OutputStream) {
        val powerManager = context.getSystemService(Context.POWER_SERVICE) as PowerManager
        val isScreenOn = powerManager.isInteractive
        val json = """
            {
                "status": "online",
                "screenOn": $isScreenOn,
                "accessibilityEnabled": ${RemoteAccessibilityService.isEnabled(context)},
                "connectedDevices": ${getConnectedDevices().size}
            }
        """.trimIndent()

        val response = "HTTP/1.1 200 OK\r\n" +
                "Content-Type: application/json\r\n" +
                "Content-Length: ${json.toByteArray().size}\r\n" +
                "Connection: close\r\n\r\n" + json

        output.write(response.toByteArray())
        output.flush()
    }

    private fun serveDevicesList(output: OutputStream) {
        val devices = getConnectedDevices()
        val devicesJson = devices.joinToString(prefix = "[", postfix = "]") { dev ->
            """
            {
                "ipAddress": "${dev.ipAddress}",
                "deviceType": "${dev.deviceType}",
                "userAgent": "${dev.userAgent.replace("\"", "\\\"")}",
                "lastActive": "${dev.getFormattedLastActive()}",
                "requestCount": ${dev.requestCount},
                "isBlocked": ${dev.isBlocked}
            }
            """.trimIndent()
        }

        val response = "HTTP/1.1 200 OK\r\n" +
                "Content-Type: application/json\r\n" +
                "Content-Length: ${devicesJson.toByteArray().size}\r\n" +
                "Access-Control-Allow-Origin: *\r\n" +
                "Connection: close\r\n\r\n" + devicesJson

        output.write(response.toByteArray())
        output.flush()
    }

    private fun handleCommand(uri: Uri, output: OutputStream) {
        val cmd = uri.getQueryParameter("cmd") ?: ""
        var success = false
        var msg = "Unknown command"

        val accessService = RemoteAccessibilityService.instance

        when (cmd) {
            "screen_off", "lock" -> {
                if (accessService != null && accessService.lockScreen()) {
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

            "screen_on", "wake" -> {
                try {
                    val wakeIntent = Intent(context, WakeActivity::class.java).apply {
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT)
                    }
                    context.startActivity(wakeIntent)
                    success = true
                    msg = "Wake screen triggered"
                } catch (e: Exception) {
                    msg = "Failed to wake screen: ${e.message}"
                }
            }

            "power_menu" -> {
                if (accessService != null && accessService.openPowerMenu()) {
                    success = true
                    msg = "Power menu opened"
                } else {
                    msg = "Enable Accessibility Service to trigger Power Menu"
                }
            }

            "home" -> {
                if (accessService != null && accessService.pressHome()) {
                    success = true
                    msg = "Home pressed"
                } else {
                    msg = "Enable Accessibility Service"
                }
            }

            "back" -> {
                if (accessService != null && accessService.pressBack()) {
                    success = true
                    msg = "Back pressed"
                } else {
                    msg = "Enable Accessibility Service"
                }
            }

            "recents" -> {
                if (accessService != null && accessService.pressRecents()) {
                    success = true
                    msg = "Recents pressed"
                } else {
                    msg = "Enable Accessibility Service"
                }
            }

            "tap" -> {
                val xStr = uri.getQueryParameter("x")
                val yStr = uri.getQueryParameter("y")
                val x = xStr?.toFloatOrNull() ?: 0.5f
                val y = yStr?.toFloatOrNull() ?: 0.5f

                val metrics = context.resources.displayMetrics
                if (accessService != null && accessService.tap(x, y, metrics.widthPixels, metrics.heightPixels)) {
                    success = true
                    msg = "Tap executed at ($x, $y)"
                } else {
                    msg = "Tap failed: Enable Accessibility Service"
                }
            }

            "swipe" -> {
                val x1 = uri.getQueryParameter("x1")?.toFloatOrNull() ?: 0.5f
                val y1 = uri.getQueryParameter("y1")?.toFloatOrNull() ?: 0.5f
                val x2 = uri.getQueryParameter("x2")?.toFloatOrNull() ?: 0.5f
                val y2 = uri.getQueryParameter("y2")?.toFloatOrNull() ?: 0.5f
                val duration = uri.getQueryParameter("duration")?.toLongOrNull() ?: 300L

                val metrics = context.resources.displayMetrics
                if (accessService != null && accessService.swipe(x1, y1, x2, y2, duration, metrics.widthPixels, metrics.heightPixels)) {
                    success = true
                    msg = "Swipe executed"
                } else {
                    msg = "Swipe failed: Enable Accessibility Service"
                }
            }
        }

        val json = """{"success": $success, "message": "$msg"}"""
        val response = "HTTP/1.1 200 OK\r\n" +
                "Content-Type: application/json\r\n" +
                "Content-Length: ${json.toByteArray().size}\r\n" +
                "Access-Control-Allow-Origin: *\r\n" +
                "Connection: close\r\n\r\n" + json

        output.write(response.toByteArray())
        output.flush()
    }

    private fun serve403(output: OutputStream, message: String) {
        val body = """{"error": "$message"}"""
        val response = "HTTP/1.1 403 Forbidden\r\n" +
                "Content-Type: application/json\r\n" +
                "Content-Length: ${body.length}\r\n" +
                "Connection: close\r\n\r\n" + body
        output.write(response.toByteArray())
        output.flush()
    }

    private fun serve404(output: OutputStream) {
        val body = "404 Not Found"
        val response = "HTTP/1.1 404 Not Found\r\n" +
                "Content-Type: text/plain\r\n" +
                "Content-Length: ${body.length}\r\n" +
                "Connection: close\r\n\r\n" + body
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
