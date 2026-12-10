package com.example.myremote.core

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.Base64
import android.util.Log
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.auth.FirebaseAuthException
import com.google.firebase.auth.FirebaseUser
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.FirebaseFirestoreSettings
import com.google.firebase.firestore.ListenerRegistration
import com.google.firebase.firestore.SetOptions
import java.util.UUID
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

object FirebaseRemoteManager {
    private const val TAG = "FirebaseRemoteManager"
    private const val COLLECTION_ROOMS = "remote_rooms"
    private const val COLLECTION_COMMANDS = "commands"
    private const val COLLECTION_HOSTS = "hosts"

    private var firestore: FirebaseFirestore? = null
    private var auth: FirebaseAuth? = null
    private var hostCommandListener: ListenerRegistration? = null
    private var controllerRoomListener: ListenerRegistration? = null

    @Volatile
    var currentRoomCode: String = ""
        private set

    @Volatile
    var isHostActive: Boolean = false
        private set

    private val pendingFrame = AtomicReference<ByteArray?>(null)
    private val publishInFlight = AtomicBoolean(false)
    private val frameDecoder = Executors.newSingleThreadExecutor()
    private val frameTicket = AtomicInteger(0)

    fun init(context: Context): Boolean {
        return try {
            val db = FirebaseFirestore.getInstance()
            try {
                db.firestoreSettings = FirebaseFirestoreSettings.Builder()
                    .setPersistenceEnabled(false)
                    .build()
            } catch (ignored: Exception) {
                Log.d(TAG, "Firestore cache already configured")
            }
            firestore = db
            auth = FirebaseAuth.getInstance()
            true
        } catch (e: Exception) {
            Log.e(TAG, "Firebase initialization error: ${e.message}")
            false
        }
    }

    fun getCurrentUser(): FirebaseUser? {
        return auth?.currentUser
    }

    fun signUpHostAccount(email: String, pass: String, onResult: (Boolean, String) -> Unit) {
        val a = auth ?: run {
            onResult(false, "Firebase Auth not initialized")
            return
        }
        a.createUserWithEmailAndPassword(email, pass)
            .addOnSuccessListener { result ->
                val user = result.user
                if (user != null && currentRoomCode.isNotEmpty()) {
                    saveHostProfile(user, currentRoomCode)
                }
                onResult(true, "Host account created: ${user?.email}")
            }
            .addOnFailureListener { e ->
                onResult(false, authFailureMessage("Sign up", e))
            }
    }

    fun signInHostAccount(email: String, pass: String, onResult: (Boolean, String) -> Unit) {
        val a = auth ?: run {
            onResult(false, "Firebase Auth not initialized")
            return
        }
        a.signInWithEmailAndPassword(email, pass)
            .addOnSuccessListener { result ->
                val user = result.user
                if (user != null && currentRoomCode.isNotEmpty()) {
                    saveHostProfile(user, currentRoomCode)
                }
                onResult(true, "Logged in as: ${user?.email}")
            }
            .addOnFailureListener { e ->
                onResult(false, authFailureMessage("Sign in", e))
            }
    }

    fun signInAnonymously(onResult: (Boolean, String) -> Unit) {
        val a = auth ?: run {
            onResult(false, "Firebase Auth not initialized")
            return
        }
        a.signInAnonymously()
            .addOnSuccessListener { result ->
                val user = result.user
                if (user != null && currentRoomCode.isNotEmpty()) {
                    saveHostProfile(user, currentRoomCode)
                }
                onResult(true, "Signed in as Guest Host")
            }
            .addOnFailureListener { e ->
                onResult(false, authFailureMessage("Guest sign-in", e))
            }
    }

    fun ensureAdminAccount(email: String = "duaosogibro@gmail.com", pass: String = "@dmin123", onResult: (Boolean, String) -> Unit) {
        val a = auth ?: run {
            onResult(false, "Auth not initialized")
            return
        }
        if (a.currentUser != null) {
            onResult(true, "Already signed in")
            return
        }
        a.signInWithEmailAndPassword(email, pass)
            .addOnSuccessListener {
                onResult(true, "Signed in as admin")
            }
            .addOnFailureListener {
                a.createUserWithEmailAndPassword(email, pass)
                    .addOnSuccessListener { result ->
                        val user = result.user
                        if (user != null && currentRoomCode.isNotEmpty()) {
                            saveHostProfile(user, currentRoomCode)
                        }
                        onResult(true, "Admin account created successfully")
                    }
                    .addOnFailureListener { e ->
                        onResult(false, authFailureMessage("Admin creation", e))
                    }
            }
    }

    fun sendPasswordResetEmail(email: String, onResult: (Boolean, String) -> Unit) {
        val a = auth ?: run {
            onResult(false, "Auth not initialized")
            return
        }
        a.sendPasswordResetEmail(email)
            .addOnSuccessListener {
                onResult(true, "Password reset email sent successfully")
            }
            .addOnFailureListener { e ->
                onResult(false, authFailureMessage("Password reset", e))
            }
    }

    private fun authFailureMessage(action: String, error: Exception): String {
        val raw = buildString {
            append(error.message ?: "")
            val cause = error.cause?.message
            if (!cause.isNullOrBlank() && !contains(cause)) {
                append(' ')
                append(cause)
            }
            if (error is FirebaseAuthException && !contains(error.errorCode)) {
                append(' ')
                append(error.errorCode)
            }
        }
        val text = "$raw"
        return when {
            text.contains("CONFIGURATION_NOT_FOUND", ignoreCase = true) ->
                "$action failed because Firebase Authentication is not turned on for this project."
            text.contains("EMAIL_EXISTS", ignoreCase = true) ||
                text.contains("already in use", ignoreCase = true) ->
                "$action failed: an account with this email already exists. Use Sign In."
            text.contains("EMAIL_NOT_FOUND", ignoreCase = true) ||
                text.contains("no user record", ignoreCase = true) ->
                "$action failed: no account found for that email. Use Register."
            text.contains("INVALID_PASSWORD", ignoreCase = true) ||
                text.contains("INVALID_LOGIN_CREDENTIALS", ignoreCase = true) ||
                text.contains("password is invalid", ignoreCase = true) ->
                "$action failed: email or password is incorrect."
            text.contains("WEAK_PASSWORD", ignoreCase = true) ||
                text.contains("least 6", ignoreCase = true) ->
                "$action failed: password must be at least 6 characters."
            text.contains("INVALID_EMAIL", ignoreCase = true) ||
                text.contains("badly formatted", ignoreCase = true) ->
                "$action failed: that email address is not valid."
            text.contains("OPERATION_NOT_ALLOWED", ignoreCase = true) ||
                text.contains("operation is not allowed", ignoreCase = true) ->
                "$action failed: this sign-in method is disabled in Firebase Authentication."
            text.contains("API_KEY_INVALID", ignoreCase = true) ||
                text.contains("API key not valid", ignoreCase = true) ->
                "$action failed: the Firebase API key was rejected."
            text.contains("blocked", ignoreCase = true) ->
                "$action failed: Firebase blocked this app. Register its package name and SHA certificate."
            text.contains("network", ignoreCase = true) ->
                "$action failed: no network connection."
            else -> "$action failed: ${error.message ?: "unknown error"}"
        }
    }

    fun signOutHostAccount() {
        auth?.signOut()
    }

    fun getOrCreateDeviceId(context: Context): String {
        val prefs = context.getSharedPreferences("my_remote_prefs", Context.MODE_PRIVATE)
        var id = prefs.getString("device_id", null)
        if (id.isNullOrEmpty()) {
            id = "HOST-" + UUID.randomUUID().toString().substring(0, 8).uppercase()
            prefs.edit().putString("device_id", id).apply()
        }
        return id
    }

    fun registerHostDevice(context: Context, status: String = "Online", roomCode: String = "") {
        val db = firestore ?: return
        val deviceId = getOrCreateDeviceId(context)
        val ips = NetworkUtils.getIpAddresses(context)
        val primaryIp = ips.firstOrNull() ?: NetworkUtils.getIpAddress(context)
        val deviceName = "${android.os.Build.MANUFACTURER} ${android.os.Build.MODEL}"
        val androidVersion = "Android ${android.os.Build.VERSION.RELEASE}"

        val prefs = context.getSharedPreferences("my_remote_prefs", Context.MODE_PRIVATE)
        var installDate = prefs.getLong("install_date", 0L)
        if (installDate == 0L) {
            installDate = System.currentTimeMillis()
            prefs.edit().putLong("install_date", installDate).apply()
        }

        val (batteryPct, isCharging) = getBatteryStats(context)
        val hostData = mapOf(
            "deviceId" to deviceId,
            "deviceName" to deviceName,
            "androidVersion" to androidVersion,
            "hostVersion" to "1.0",
            "installationDate" to installDate,
            "status" to status,
            "ipAddress" to primaryIp,
            "ipAddresses" to ips,
            "roomCode" to roomCode,
            "batteryPct" to batteryPct,
            "isCharging" to isCharging,
            "lastActive" to System.currentTimeMillis()
        )
        db.collection(COLLECTION_HOSTS).document(deviceId).set(hostData, SetOptions.merge())

        if (roomCode.isNotEmpty()) {
            val roomRef = db.collection(COLLECTION_ROOMS).document(roomCode)
            val roomInitData = mapOf(
                "hostOnline" to false,
                "deviceId" to deviceId,
                "deviceName" to deviceName,
                "ipAddress" to primaryIp,
                "ipAddresses" to ips,
                "batteryPct" to batteryPct,
                "isCharging" to isCharging,
                "lastUpdated" to System.currentTimeMillis()
            )
            roomRef.set(roomInitData, SetOptions.merge())
        }
    }

    private fun getBatteryStats(context: Context): Pair<Int, Boolean> {
        return try {
            val filter = android.content.IntentFilter(android.content.Intent.ACTION_BATTERY_CHANGED)
            val intent = context.registerReceiver(null, filter)
            val level = intent?.getIntExtra(android.os.BatteryManager.EXTRA_LEVEL, -1) ?: -1
            val scale = intent?.getIntExtra(android.os.BatteryManager.EXTRA_SCALE, -1) ?: -1
            val status = intent?.getIntExtra(android.os.BatteryManager.EXTRA_STATUS, -1) ?: -1
            val isCharging = status == android.os.BatteryManager.BATTERY_STATUS_CHARGING || status == android.os.BatteryManager.BATTERY_STATUS_FULL
            val pct = if (level >= 0 && scale > 0) (level * 100 / scale.toFloat()).toInt() else 100
            Pair(pct, isCharging)
        } catch (_: Exception) {
            Pair(100, false)
        }
    }

    private var registeredHostsListener: ListenerRegistration? = null

    fun listenToRegisteredHosts(onHostsReceived: (List<ConnectedDevice>) -> Unit) {
        val db = firestore ?: return
        registeredHostsListener?.remove()
        registeredHostsListener = db.collection(COLLECTION_HOSTS)
            .addSnapshotListener { snapshot, e ->
                if (e != null) {
                    Log.e(TAG, "Error listening to registered hosts", e)
                    return@addSnapshotListener
                }
                if (snapshot == null) return@addSnapshotListener

                val now = System.currentTimeMillis()
                val devices = snapshot.documents.mapNotNull { doc ->
                    val id = doc.getString("deviceId") ?: doc.id
                    val name = doc.getString("deviceName") ?: "Unknown Host"
                    val androidVer = doc.getString("androidVersion") ?: ""
                    val hostVer = doc.getString("hostVersion") ?: "1.0"
                    val installDate = doc.getLong("installationDate") ?: now
                    val lastActive = doc.getLong("lastActive") ?: now
                    val ip = doc.getString("ipAddress") ?: ""
                    val code = doc.getString("roomCode") ?: ""
                    val rawStatus = doc.getString("status") ?: "Offline"

                    val computedStatus = if ((now - lastActive) < 120_000 && rawStatus != "Offline") {
                        rawStatus
                    } else if (rawStatus == "Connected") {
                        "Connected"
                    } else {
                        "Offline"
                    }

                    val batteryPct = (doc.getLong("batteryPct") ?: 100L).toInt()
                    val isCharging = doc.getBoolean("isCharging") ?: false

                    ConnectedDevice(
                        deviceId = id,
                        deviceName = name,
                        androidVersion = androidVer,
                        hostVersion = hostVer,
                        installationDate = installDate,
                        status = computedStatus,
                        ipAddress = ip,
                        roomCode = code,
                        lastActiveTime = lastActive,
                        batteryPct = batteryPct,
                        isCharging = isCharging
                    )
                }
                onHostsReceived(devices)
            }
    }

    fun sendConnectionRequest(targetDeviceId: String, controllerId: String, onResult: (Boolean, String) -> Unit) {
        val db = firestore ?: run {
            onResult(false, "Firebase not initialized")
            return
        }
        val requestData = mapOf(
            "controllerId" to controllerId,
            "timestamp" to System.currentTimeMillis(),
            "status" to "pending"
        )
        db.collection(COLLECTION_HOSTS).document(targetDeviceId)
            .collection("connection_requests")
            .add(requestData)
            .addOnSuccessListener {
                db.collection(COLLECTION_HOSTS).document(targetDeviceId).update("status", "Pending")
                onResult(true, "Connection request sent to $targetDeviceId")
            }
            .addOnFailureListener { e ->
                onResult(false, "Failed to send request: ${e.message}")
            }
    }

    private var connectionRequestListener: ListenerRegistration? = null

    fun listenForConnectionRequests(context: Context, onRequestReceived: (String, String) -> Unit) {
        val db = firestore ?: return
        val deviceId = getOrCreateDeviceId(context)
        connectionRequestListener?.remove()
        connectionRequestListener = db.collection(COLLECTION_HOSTS).document(deviceId)
            .collection("connection_requests")
            .whereEqualTo("status", "pending")
            .addSnapshotListener { snapshot, e ->
                if (e != null || snapshot == null || snapshot.isEmpty) return@addSnapshotListener
                for (doc in snapshot.documents) {
                    val controllerId = doc.getString("controllerId") ?: "Controller"
                    doc.reference.update("status", "approved")
                    onRequestReceived(doc.id, controllerId)
                }
            }
    }

    private fun saveHostProfile(user: FirebaseUser, roomCode: String) {
        val db = firestore ?: return
        val hostData = mapOf(
            "uid" to user.uid,
            "email" to (user.email ?: "Guest Host"),
            "isAnonymous" to user.isAnonymous,
            "roomCode" to roomCode,
            "deviceModel" to "${android.os.Build.MANUFACTURER} ${android.os.Build.MODEL}",
            "lastActive" to System.currentTimeMillis()
        )
        db.collection(COLLECTION_HOSTS).document(user.uid).set(hostData, SetOptions.merge())
    }

    fun getOrCreateRoomCode(context: Context): String {
        val prefs = context.getSharedPreferences("my_remote_prefs", Context.MODE_PRIVATE)
        val savedCode = prefs.getString("room_code", null)
        val code = if (savedCode.isNullOrEmpty()) {
            val newCode = (100000..999999).random().toString()
            prefs.edit().putString("room_code", newCode).apply()
            newCode
        } else {
            savedCode
        }
        currentRoomCode = code
        return code
    }

    fun startHostSession(context: Context, roomCode: String, onCommandReceived: (String, Float?, Float?, Float?, Float?) -> Unit) {
        val db = firestore ?: return
        currentRoomCode = roomCode
        isHostActive = true

        val roomRef = db.collection(COLLECTION_ROOMS).document(roomCode)
        val ips = NetworkUtils.getIpAddresses(context)
        val hostData = mapOf(
            "hostOnline" to true,
            "lastUpdated" to System.currentTimeMillis(),
            "ipAddress" to (ips.firstOrNull() ?: NetworkUtils.getIpAddress(context)),
            "ipAddresses" to ips
        )
        roomRef.set(hostData, SetOptions.merge())

        hostCommandListener?.remove()
        hostCommandListener = roomRef.collection(COLLECTION_COMMANDS)
            .whereEqualTo("processed", false)
            .addSnapshotListener { snapshot, e ->
                if (e != null) {
                    Log.e(TAG, "Host command listen error", e)
                    return@addSnapshotListener
                }
                if (snapshot == null || snapshot.isEmpty) return@addSnapshotListener

                for (doc in snapshot.documents) {
                    val cmd = doc.getString("command") ?: continue
                    val x = doc.getDouble("x")?.toFloat()
                    val y = doc.getDouble("y")?.toFloat()
                    val x2 = doc.getDouble("x2")?.toFloat()
                    val y2 = doc.getDouble("y2")?.toFloat()

                    doc.reference.update("processed", true)
                    onCommandReceived(cmd, x, y, x2, y2)
                }
            }
    }

    fun publishFrame(roomCode: String, jpegBytes: ByteArray) {
        val db = firestore ?: return
        if (!isHostActive || roomCode.isEmpty()) return
        pendingFrame.set(jpegBytes)
        if (publishInFlight.compareAndSet(false, true)) {
            sendLatestFrame(db, roomCode)
        }
    }

    private fun sendLatestFrame(db: FirebaseFirestore, roomCode: String) {
        val bytes = pendingFrame.getAndSet(null)
        if (bytes == null || !isHostActive || roomCode.isEmpty()) {
            publishInFlight.set(false)
            if (pendingFrame.get() != null && isHostActive && publishInFlight.compareAndSet(false, true)) {
                sendLatestFrame(db, roomCode)
            }
            return
        }
        try {
            val base64Frame = Base64.encodeToString(bytes, Base64.NO_WRAP)
            db.collection(COLLECTION_ROOMS).document(roomCode)
                .set(
                    mapOf(
                        "screenFrameBase64" to base64Frame,
                        "hostOnline" to true,
                        "lastUpdated" to System.currentTimeMillis()
                    ),
                    SetOptions.merge()
                )
                .addOnCompleteListener {
                    publishInFlight.set(false)
                    if (pendingFrame.get() != null && isHostActive && publishInFlight.compareAndSet(false, true)) {
                        sendLatestFrame(db, roomCode)
                    }
                }
        } catch (e: Exception) {
            Log.e(TAG, "Publish frame error", e)
            publishInFlight.set(false)
        }
    }

    fun stopHostSession(roomCode: String) {
        isHostActive = false
        pendingFrame.set(null)
        hostCommandListener?.remove()
        hostCommandListener = null

        val db = firestore ?: return
        if (roomCode.isNotEmpty()) {
            val roomRef = db.collection(COLLECTION_ROOMS).document(roomCode)
            roomRef.update("hostOnline", false)
        }
    }

    fun publishLocation(roomCode: String, lat: Double, lng: Double, speed: Float = 0f, bearing: Float = 0f) {
        val db = firestore ?: return
        if (roomCode.isEmpty()) return
        db.collection(COLLECTION_ROOMS).document(roomCode)
            .set(
                mapOf(
                    "latitude" to lat,
                    "longitude" to lng,
                    "speed" to speed,
                    "bearing" to bearing,
                    "locationTime" to System.currentTimeMillis()
                ),
                SetOptions.merge()
            )
    }

    fun connectAsController(
        roomCode: String,
        onFrameReceived: (Bitmap) -> Unit,
        onStatusChanged: (Boolean, String) -> Unit,
        onHostIps: (List<String>) -> Unit = {},
        onLocationReceived: (Double, Double, Float, Float) -> Unit = { _, _, _, _ -> }
    ) {
        val db = firestore ?: run {
            onStatusChanged(false, "Firebase not initialized. Check google-services.json.")
            return
        }

        controllerRoomListener?.remove()
        var reportedHostIp = false

        val roomRef = db.collection(COLLECTION_ROOMS).document(roomCode)
        controllerRoomListener = roomRef.addSnapshotListener { snapshot, e ->
            if (e != null) {
                onStatusChanged(false, "Connection error: ${e.message}")
                return@addSnapshotListener
            }

            if (snapshot == null || !snapshot.exists()) {
                onStatusChanged(false, "Room $roomCode not found")
                return@addSnapshotListener
            }

            val lat = snapshot.getDouble("latitude")
            val lng = snapshot.getDouble("longitude")
            val speed = (snapshot.getDouble("speed") ?: 0.0).toFloat()
            val bearing = (snapshot.getDouble("bearing") ?: 0.0).toFloat()
            if (lat != null && lng != null) {
                onLocationReceived(lat, lng, speed, bearing)
            }

            val listed = (snapshot.get("ipAddresses") as? List<*>)?.mapNotNull { it as? String }.orEmpty()
            val hostIps = (listOf(snapshot.getString("ipAddress").orEmpty()) + listed)
                .map { it.trim() }
                .filter { it.isNotEmpty() && it != "127.0.0.1" }
                .distinct()
            if (!reportedHostIp && hostIps.isNotEmpty()) {
                reportedHostIp = true
                onHostIps(hostIps)
            }

            val isOnline = snapshot.getBoolean("hostOnline") ?: false
            if (!isOnline) {
                onStatusChanged(false, "Host is offline")
                return@addSnapshotListener
            }

            val base64Frame = snapshot.getString("screenFrameBase64")
            if (!base64Frame.isNull_or_empty()) {
                val ticket = frameTicket.incrementAndGet()
                frameDecoder.execute {
                    if (ticket != frameTicket.get()) return@execute
                    try {
                        val bytes = Base64.decode(base64Frame, Base64.DEFAULT)
                        val options = BitmapFactory.Options().apply {
                            inScaled = false
                            inPreferredConfig = Bitmap.Config.ARGB_8888
                            if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O) {
                                inPreferQualityOverSpeed = true
                            }
                        }
                        val bitmap = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)
                            ?: return@execute
                        if (ticket != frameTicket.get()) {
                            bitmap.recycle()
                            return@execute
                        }
                        onFrameReceived(bitmap)
                    } catch (ex: Exception) {
                        Log.e(TAG, "Frame decode error", ex)
                    }
                }
            }

            onStatusChanged(true, "Connected Online via Room $roomCode")
        }
    }

    fun disconnectController() {
        frameTicket.incrementAndGet()
        controllerRoomListener?.remove()
        controllerRoomListener = null
    }

    fun sendRemoteCommand(
        roomCode: String,
        command: String,
        x: Float? = null,
        y: Float? = null,
        x2: Float? = null,
        y2: Float? = null,
        onResult: (Boolean, String) -> Unit
    ) {
        val db = firestore ?: run {
            onResult(false, "Firebase not initialized")
            return
        }

        val commandData = mapOf(
            "command" to command,
            "x" to x,
            "y" to y,
            "x2" to x2,
            "y2" to y2,
            "timestamp" to System.currentTimeMillis(),
            "senderId" to UUID.randomUUID().toString(),
            "processed" to false
        )

        db.collection(COLLECTION_ROOMS)
            .document(roomCode)
            .collection(COLLECTION_COMMANDS)
            .add(commandData)
            .addOnSuccessListener {
                onResult(true, "Command $command sent online")
            }
            .addOnFailureListener { e ->
                onResult(false, "Failed to send command: ${e.message}")
            }
    }

    private fun String?.isNull_or_empty(): Boolean = this == null || this.isEmpty()
}
