package com.motonav.bridge

import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.bluetooth.*
import android.bluetooth.le.*
import android.content.*
import android.content.pm.ServiceInfo
import android.location.*
import android.media.AudioManager
import android.media.session.MediaSessionManager
import android.net.Uri
import android.os.*
import android.provider.ContactsContract
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import android.speech.tts.TextToSpeech
import android.telecom.TelecomManager
import android.telephony.SmsManager
import android.telephony.TelephonyManager
import android.view.KeyEvent
import androidx.core.app.NotificationCompat
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.text.SimpleDateFormat
import java.util.*
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import kotlin.math.*

@SuppressLint("MissingPermission")
class MotoNavBridgeService : NotificationListenerService(), LocationListener {

    companion object {
        const val MAPPLS_STATIC_KEY = "jpmylbqmjyhdkmxzrkikzndehvmpdrdsjdqu"
        const val GOOGLE_ROUTES_API_KEY = "PASTE_YOUR_AIzaSy_KEY_HERE"
        const val FG_CHANNEL_ID = "motonav_live_ride"
        const val FG_NOTIF_ID = 7001
        const val PREFS_NAME = "motonav_prefs_v4"

        val SERVICE_UUID: UUID = UUID.fromString("7b6a0001-7a5d-4f2a-9b1d-2f4a6c8e0001")
        val RX_UUID: UUID      = UUID.fromString("7b6a0002-7a5d-4f2a-9b1d-2f4a6c8e0001")
        val TX_UUID: UUID      = UUID.fromString("7b6a0003-7a5d-4f2a-9b1d-2f4a6c8e0001")
        val CCCD_UUID: UUID    = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb")

        var statusText: String = "Tap Scan to find ESP32"
        var navStatusText: String = "Ready — Search or Tap Map"
        var lastSentJson: String = "None"
        var instance: MotoNavBridgeService? = null

        val discoveredDevices = ConcurrentHashMap<String, JSONObject>()
        var connectedDeviceAddress: String = ""
        var savedBleAddress: String = ""

        var liveLat: Double = 22.5726
        var liveLon: Double = 88.3639
        var liveAltMeters: Int = 0
        var liveAccuracyMeters: Int = 0
        var liveBearing: Float = 0f
        var liveSpeedKmh: Int = 0
        var maxSpeedKmh: Int = 0
        var tripDistanceMeters: Double = 0.0
        var movingTimeSeconds: Long = 0L
        var phoneBatteryPct: Int = -1
        var hasRealGps: Boolean = false

        var speedLimitKmh: Int = 80
        var nightModeOverride: Int = 0
        var clock24h: Boolean = false
        var clusterSkinIdx: Int = 0
        var weatherSummary: String = "--°C"

        var chainIntervalKm: Int = 500
        var chainDoneKm: Double = 80.0
        var oilIntervalKm: Int = 3000
        var oilDoneKm: Double = 550.0
        var filterIntervalKm: Int = 6000
        var filterDoneKm: Double = 600.0

        var mediaTitle: String = ""
        var mediaArtist: String = ""

        var voiceEnabled: Boolean = true
        var isRouteActive: Boolean = false
        var isRoutePreview: Boolean = false
        var activeRoutePolylineJson: String = "[]"
        var stepsListJson: String = "[]"
        var waypointsListJson: String = "[]"
        var nextTurnBanner: String = ""
        var etaSummary: String = ""
        var routeSummaryTitle: String = ""
        var selectedPinLat: Double = 0.0
        var selectedPinLon: Double = 0.0
        var selectedPinLabel: String = ""
    }

    data class Waypoint(val lat: Double, val lon: Double, val label: String)

    data class NavStep(
        val lat: Double,
        val lon: Double,
        val instruction: String,
        val roadName: String,
        val modifier: String,
        val distMeters: Double,
        var spokenAt250m: Boolean = false,
        var spokenAt60m: Boolean = false
    )

    private var bluetoothGatt: BluetoothGatt? = null
    private var rxCharacteristic: BluetoothGattCharacteristic? = null
    private var isScanning = false
    private var userManuallyDisconnected = false
    private var prevLat = 0.0
    private var prevLon = 0.0
    private var lastIncomingNumber = ""
    private var lastIncomingCallerName = "Incoming Call"
    private var lastWeatherFetchMs = 0L

    private val waypoints = mutableListOf<Waypoint>()
    private var routeCoords = mutableListOf<Pair<Double, Double>>()
    private var routeSteps = mutableListOf<NavStep>()
    private val recordedTrack = mutableListOf<Triple<Double, Double, Long>>()
    private var rideStartTimeMs = 0L
    private var totalDurationSec = 0.0
    private var totalRouteMeters = 1.0

    private var isRerouting = false
    private var offRouteStreak = 0
    private var lastRerouteTimestampMs = 0L
    private var lastGeoStreamLat = 0.0
    private var lastGeoStreamLon = 0.0
    private var isFetchingRoads = false
    private val netExecutor = Executors.newSingleThreadExecutor()

    private var tts: TextToSpeech? = null
    private var ttsReady = false
    private var wakeLock: PowerManager.WakeLock? = null

    private val handler = Handler(Looper.getMainLooper())
    private val writeQueue: Queue<ByteArray> = LinkedList()
    private var isWriting = false

    private val callReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (intent.action != TelephonyManager.ACTION_PHONE_STATE_CHANGED) return
            val state = intent.getStringExtra(TelephonyManager.EXTRA_STATE) ?: return
            when (state) {
                TelephonyManager.EXTRA_STATE_RINGING -> {
                    @Suppress("DEPRECATION")
                    val rawNum = intent.getStringExtra(TelephonyManager.EXTRA_INCOMING_NUMBER) ?: ""
                    if (rawNum.isNotBlank()) lastIncomingNumber = rawNum
                    lastIncomingCallerName = resolveContactName(lastIncomingNumber)
                    speakText("Incoming call from $lastIncomingCallerName")
                    sendJson(JSONObject().apply {
                        put("type", "call")
                        put("ringing", true)
                        put("inCall", false)
                        put("caller", lastIncomingCallerName)
                    })
                }
                TelephonyManager.EXTRA_STATE_OFFHOOK -> {
                    sendJson(JSONObject().apply {
                        put("type", "call")
                        put("ringing", true)
                        put("inCall", true)
                        put("caller", lastIncomingCallerName)
                    })
                }
                TelephonyManager.EXTRA_STATE_IDLE -> {
                    lastIncomingNumber = ""
                    lastIncomingCallerName = "Incoming Call"
                    sendJson(JSONObject().apply {
                        put("type", "call")
                        put("ringing", false)
                        put("inCall", false)
                    })
                }
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        instance = this
        loadPrefs()
        ensureForegroundNotification()
        acquireRideWakeLock()

        tts = TextToSpeech(this) { status ->
            if (status == TextToSpeech.SUCCESS) {
                tts?.language = Locale.UK
                ttsReady = true
            }
        }
        registerReceiver(callReceiver, IntentFilter(TelephonyManager.ACTION_PHONE_STATE_CHANGED))
        startGpsTracking()

        if (savedBleAddress.isNotEmpty()) {
            statusText = "Auto-connecting saved HUD..."
            handler.postDelayed({ connectToDeviceAddress(savedBleAddress) }, 600L)
        } else {
            startBleScan(clearOld = false)
        }

        startHeartbeatLoop()
        fetchLiveWeatherIfNeeded(true)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        ensureForegroundNotification()
        startGpsTracking()
        if (rxCharacteristic == null && savedBleAddress.isNotEmpty() && !userManuallyDisconnected) {
            connectToDeviceAddress(savedBleAddress)
        }
        return START_STICKY
    }

    override fun onDestroy() {
        instance = null
        try { unregisterReceiver(callReceiver) } catch (_: Exception) {}
        try { if (wakeLock?.isHeld == true) wakeLock?.release() } catch (_: Exception) {}
        tts?.shutdown()
        bluetoothGatt?.close()
        super.onDestroy()
    }

    private fun loadPrefs() {
        val sp = getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        speedLimitKmh = sp.getInt("speedLimit", 80)
        nightModeOverride = sp.getInt("nightMode", 0)
        clock24h = sp.getBoolean("clock24h", false)
        clusterSkinIdx = sp.getInt("clusterSkin", 0)
        chainIntervalKm = sp.getInt("chainInt", 500)
        chainDoneKm = sp.getFloat("chainDone", 80f).toDouble()
        oilIntervalKm = sp.getInt("oilInt", 3000)
        oilDoneKm = sp.getFloat("oilDone", 550f).toDouble()
        filterIntervalKm = sp.getInt("filterInt", 6000)
        filterDoneKm = sp.getFloat("filterDone", 600f).toDouble()
        savedBleAddress = sp.getString("saved_ble_addr", "") ?: ""
    }

    fun saveSettings(limit: Int, nightMode: Int, is24h: Boolean, skinIdx: Int) {
        speedLimitKmh = limit
        nightModeOverride = nightMode
        clock24h = is24h
        clusterSkinIdx = skinIdx
        getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).edit()
            .putInt("speedLimit", limit)
            .putInt("nightMode", nightMode)
            .putBoolean("clock24h", is24h)
            .putInt("clusterSkin", skinIdx)
            .apply()
        sendConfigPacketToHud()
    }

    fun saveServiceConfig(cInt: Int, cDone: Double, oInt: Int, oDone: Double, fInt: Int, fDone: Double) {
        chainIntervalKm = max(50, cInt)
        chainDoneKm = max(0.0, cDone)
        oilIntervalKm = max(200, oInt)
        oilDoneKm = max(0.0, oDone)
        filterIntervalKm = max(500, fInt)
        filterDoneKm = max(0.0, fDone)
        persistServiceCounters()
        sendConfigPacketToHud()
    }

    private fun persistServiceCounters() {
        getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).edit()
            .putInt("chainInt", chainIntervalKm)
            .putFloat("chainDone", chainDoneKm.toFloat())
            .putInt("oilInt", oilIntervalKm)
            .putFloat("oilDone", oilDoneKm.toFloat())
            .putInt("filterInt", filterIntervalKm)
            .putFloat("filterDone", filterDoneKm.toFloat())
            .apply()
    }

    fun sendConfigPacketToHud() {
        sendJson(JSONObject().apply {
            put("type", "cfg")
            put("skin", clusterSkinIdx)
            put("c24", clock24h)
            put("wx", weatherSummary)
            put("cRem", max(0, (chainIntervalKm - chainDoneKm).roundToInt()))
            put("cInt", chainIntervalKm)
            put("oRem", max(0, (oilIntervalKm - oilDoneKm).roundToInt()))
            put("oInt", oilIntervalKm)
            put("fRem", max(0, (filterIntervalKm - filterDoneKm).roundToInt()))
            put("fInt", filterIntervalKm)
        })
    }

    fun formattedClockNow(): String {
        val pattern = if (clock24h) "HH:mm" else "hh:mm a"
        return SimpleDateFormat(pattern, Locale.getDefault()).format(Date())
    }

    fun isNightActive(): Boolean {
        if (nightModeOverride == 1) return false
        if (nightModeOverride == 2) return true
        val cal = Calendar.getInstance()
        val mins = cal.get(Calendar.HOUR_OF_DAY) * 60 + cal.get(Calendar.MINUTE)
        return mins >= (18 * 60 + 30) || mins < (6 * 60)
    }

    private fun fetchLiveWeatherIfNeeded(force: Boolean = false) {
        val now = SystemClock.elapsedRealtime()
        if (!force && now - lastWeatherFetchMs < 15 * 60 * 1000L) return
        lastWeatherFetchMs = now
        netExecutor.execute {
            try {
                val url = URL("https://api.open-meteo.com/v1/forecast?latitude=$liveLat&longitude=$liveLon&current_weather=true")
                val conn = (url.openConnection() as HttpURLConnection).apply {
                    connectTimeout = 5000
                    readTimeout = 5000
                }
                if (conn.responseCode == 200) {
                    val cw = JSONObject(conn.inputStream.bufferedReader().readText()).optJSONObject("current_weather")
                    if (cw != null) {
                        val temp = cw.optDouble("temperature", 28.0).roundToInt()
                        val code = cw.optInt("weathercode", 0)
                        val icon = when {
                            code == 0 -> "☀"
                            code in 1..3 -> "⛅"
                            code in 45..48 -> "🌫"
                            code in 51..67 || code in 80..82 -> "🌧"
                            code >= 95 -> "⛈"
                            else -> "🌤"
                        }
                        weatherSummary = "${temp}°C $icon"
                        sendConfigPacketToHud()
                    }
                }
            } catch (_: Exception) {}
        }
    }

    private fun acquireRideWakeLock() {
        try {
            val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
            wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "MotoNav::RideBridgeWakeLock").apply {
                setReferenceCounted(false)
                acquire(6 * 60 * 60 * 1000L)
            }
        } catch (_: Exception) {}
    }

    private fun ensureForegroundNotification() {
        try {
            val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                val channel = NotificationChannel(FG_CHANNEL_ID, "MotoNav Live Ride Bridge", NotificationManager.IMPORTANCE_LOW).apply {
                    setShowBadge(false)
                }
                nm.createNotificationChannel(channel)
            }
            val notif = buildForegroundNotification()
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                startForeground(FG_NOTIF_ID, notif, ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION)
            } else {
                startForeground(FG_NOTIF_ID, notif)
            }
        } catch (_: Exception) {}
    }

    private fun buildForegroundNotification(): Notification {
        val openAppIntent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val pendingFlags = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE else PendingIntent.FLAG_UPDATE_CURRENT
        val contentPending = PendingIntent.getActivity(this, 0, openAppIntent, pendingFlags)

        val title = if (isRouteActive && nextTurnBanner.isNotBlank()) nextTurnBanner else "MotoNav HUD • $statusText"
        val body = if (isRouteActive && etaSummary.isNotBlank()) "$etaSummary • ESP32: $statusText" else "GPS, Weather & Bluetooth HUD active"

        return NotificationCompat.Builder(this, FG_CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_menu_mylocation)
            .setContentTitle(title)
            .setContentText(body)
            .setContentIntent(contentPending)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setCategory(NotificationCompat.CATEGORY_NAVIGATION)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .build()
    }

    private fun refreshForegroundNotification() {
        try {
            val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            nm.notify(FG_NOTIF_ID, buildForegroundNotification())
        } catch (_: Exception) {}
    }

    fun speakText(msg: String) {
        if (voiceEnabled && ttsReady && msg.isNotBlank()) {
            tts?.speak(msg, TextToSpeech.QUEUE_FLUSH, null, "motonav_tts")
        }
    }

    fun resetTripStats() {
        tripDistanceMeters = 0.0
        maxSpeedKmh = 0
        movingTimeSeconds = 0L
        recordedTrack.clear()
    }

    fun startActiveNavigation() {
        if (routeCoords.isEmpty()) return
        isRoutePreview = false
        isRouteActive = true
        offRouteStreak = 0
        lastGeoStreamLat = 0.0
        lastGeoStreamLon = 0.0
        lastRerouteTimestampMs = SystemClock.elapsedRealtime()
        rideStartTimeMs = System.currentTimeMillis()
        recordedTrack.clear()
        recordedTrack.add(Triple(liveLat, liveLon, rideStartTimeMs))
        ensureForegroundNotification()
        val destName = waypoints.lastOrNull()?.label ?: "Destination"
        speakText("Navigation started to $destName")
        updateBuiltInRouteProgress()
    }

    fun stopBuiltInNavigation(saveHistory: Boolean = true) {
        if (isRouteActive && saveHistory && tripDistanceMeters > 50.0) {
            saveCompletedRideRecord()
        }
        isRouteActive = false
        isRoutePreview = false
        isRerouting = false
        offRouteStreak = 0
        waypoints.clear()
        routeCoords.clear()
        routeSteps.clear()
        activeRoutePolylineJson = "[]"
        stepsListJson = "[]"
        waypointsListJson = "[]"
        nextTurnBanner = ""
        etaSummary = ""
        routeSummaryTitle = ""
        navStatusText = "Ready — Search or Tap Map"
        refreshForegroundNotification()
        sendJson(JSONObject().apply {
            put("type", "nav")
            put("active", false)
        })
    }

    private fun saveCompletedRideRecord() {
        try {
            val sp = getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            val arr = JSONArray(sp.getString("rideHistory", "[]"))
            val dateStr = SimpleDateFormat("dd MMM, HH:mm", Locale.getDefault()).format(Date())
            val km = String.format(Locale.US, "%.2f", tripDistanceMeters / 1000.0)
            val mins = max(1L, movingTimeSeconds / 60L)
            val avg = if (movingTimeSeconds > 10) ((tripDistanceMeters / 1000.0) / (movingTimeSeconds / 3600.0)).toInt() else 0

            val gpxSb = StringBuilder()
            gpxSb.append("<?xml version=\"1.0\" encoding=\"UTF-8\"?><gpx version=\"1.1\" creator=\"MotoNav\"><trk><name>")
            gpxSb.append(routeSummaryTitle.ifEmpty { "MotoNav Ride" })
            gpxSb.append("</name><trkseg>")
            for (pt in recordedTrack) {
                gpxSb.append("<trkpt lat=\"${pt.first}\" lon=\"${pt.second}\"></trkpt>")
            }
            gpxSb.append("</trkseg></trk></gpx>")

            val rec = JSONObject().apply {
                put("id", System.currentTimeMillis())
                put("date", dateStr)
                put("title", routeSummaryTitle.ifEmpty { "Free Ride" })
                put("km", km)
                put("mins", mins)
                put("maxSpd", maxSpeedKmh)
                put("avgSpd", avg)
                put("gpx", gpxSb.toString())
            }
            val updated = JSONArray().apply { put(rec) }
            for (i in 0 until min(19, arr.length())) {
                updated.put(arr.getJSONObject(i))
            }
            sp.edit().putString("rideHistory", updated.toString()).apply()
        } catch (_: Exception) {}
    }

    fun importGpxTrack(gpxXml: String) {
        try {
            val regex = Regex("""lat=["']([0-9.\-]+)["']\s+lon=["']([0-9.\-]+)["']""")
            val pts = mutableListOf<Pair<Double, Double>>()
            for (m in regex.findAll(gpxXml)) {
                val lat = m.groupValues[1].toDoubleOrNull() ?: continue
                val lon = m.groupValues[2].toDoubleOrNull() ?: continue
                pts.add(Pair(lat, lon))
            }
            if (pts.size < 2) {
                navStatusText = "Invalid GPX file"
                return
            }
            val leafletPoly = JSONArray()
            var distSum = 0.0
            for (i in pts.indices) {
                leafletPoly.put(JSONArray().put(pts[i].first).put(pts[i].second))
                if (i > 0) distSum += haversineMeters(pts[i - 1].first, pts[i - 1].second, pts[i].first, pts[i].second)
            }
            waypoints.clear()
            waypoints.add(Waypoint(pts.last().first, pts.last().second, "GPX Destination"))
            syncWaypointsJson()
            routeCoords = pts
            routeSteps.clear()
            routeSteps.add(NavStep(pts.last().first, pts.last().second, "ARRIVED", "GPX Destination", "straight", distSum))
            totalRouteMeters = max(1.0, distSum)
            totalDurationSec = (distSum / 11.0)
            activeRoutePolylineJson = leafletPoly.toString()
            isRouteActive = false
            isRoutePreview = true
            val kmStr = String.format(Locale.US, "%.1f", distSum / 1000.0)
            val mins = max(1, (totalDurationSec / 60.0).roundToInt())
            routeSummaryTitle = "Imported GPX Track"
            etaSummary = "$mins min • $kmStr km"
            navStatusText = "GPX Ready • $etaSummary"
        } catch (_: Exception) {
            navStatusText = "GPX parse failed"
        }
    }

    private fun syncWaypointsJson() {
        val arr = JSONArray()
        for (wp in waypoints) {
            arr.put(JSONObject().apply {
                put("lat", wp.lat)
                put("lon", wp.lon)
                put("label", wp.label)
            })
        }
        waypointsListJson = arr.toString()
    }

    fun addWaypointAndRoute(lat: Double, lon: Double, label: String) {
        if (waypoints.isEmpty()) {
            routeToCoordinates(lat, lon, label, autoStart = false)
            return
        }
        val insertIdx = max(0, waypoints.size - 1)
        waypoints.add(insertIdx, Waypoint(lat, lon, label))
        syncWaypointsJson()
        navStatusText = "Adding stop: $label..."
        netExecutor.execute {
            recomputeMultiWaypointRoute(liveLat, liveLon, "My Location", autoResumeActive = isRouteActive)
        }
    }

    fun skipNextWaypoint() {
        if (waypoints.size <= 1) {
            speakText("No intermediate stop to skip")
            return
        }
        val skipped = waypoints.removeAt(0)
        syncWaypointsJson()
        speakText("Skipped ${skipped.label}")
        navStatusText = "Recalculating..."
        netExecutor.execute {
            recomputeMultiWaypointRoute(liveLat, liveLon, "My Location", autoResumeActive = isRouteActive)
        }
    }

    fun findNearestPetrolPump(autoStart: Boolean = false) {
        findNearestPoi("petrol pump", "fuel", "Petrol Pump", autoStart)
    }

    fun findNearestAtm(autoStart: Boolean = false) {
        findNearestPoi("atm", "atm", "ATM", autoStart)
    }

    private fun findNearestPoi(mapplsQuery: String, osmAmenity: String, defaultLabel: String, autoStart: Boolean) {
        navStatusText = "Searching nearby $defaultLabel..."
        netExecutor.execute {
            var bestLat = 0.0
            var bestLon = 0.0
            var bestName = defaultLabel
            var bestDist = Double.MAX_VALUE

            // 1. Try Mappls Autosuggest near live GPS
            try {
                val arr = JSONArray(searchSuggestionsNative(mapplsQuery))
                for (i in 0 until arr.length()) {
                    val item = arr.getJSONObject(i)
                    val pLat = item.optDouble("lat", 0.0)
                    val pLon = item.optDouble("lon", 0.0)
                    if (pLat == 0.0 && pLon == 0.0) continue
                    val d = haversineMeters(liveLat, liveLon, pLat, pLon)
                    if (d < bestDist && d <= 15000.0) {
                        bestDist = d
                        bestLat = pLat
                        bestLon = pLon
                        bestName = item.optString("name", defaultLabel).ifEmpty { defaultLabel }
                    }
                }
            } catch (_: Exception) {}

            // 2. Fallback to Overpass OSM nodes/ways within 6 km
            if (bestDist == Double.MAX_VALUE) {
                try {
                    val query = "[out:json][timeout:8];(node(around:6000,$liveLat,$liveLon)[\"amenity\"=\"$osmAmenity\"];way(around:6000,$liveLat,$liveLon)[\"amenity\"=\"$osmAmenity\"];);out center 8;"
                    val url = URL("https://overpass-api.de/api/interpreter?data=" + URLEncoder.encode(query, "UTF-8"))
                    val conn = (url.openConnection() as HttpURLConnection).apply {
                        setRequestProperty("User-Agent", "MotoNavCompanion/4.3")
                        connectTimeout = 7000
                        readTimeout = 7000
                    }
                    val elements = JSONObject(conn.inputStream.bufferedReader().readText()).optJSONArray("elements") ?: JSONArray()
                    for (i in 0 until elements.length()) {
                        val el = elements.getJSONObject(i)
                        val center = el.optJSONObject("center")
                        val pLat = if (center != null) center.optDouble("lat", 0.0) else el.optDouble("lat", 0.0)
                        val pLon = if (center != null) center.optDouble("lon", 0.0) else el.optDouble("lon", 0.0)
                        if (pLat == 0.0 && pLon == 0.0) continue
                        val d = haversineMeters(liveLat, liveLon, pLat, pLon)
                        if (d < bestDist) {
                            bestDist = d
                            bestLat = pLat
                            bestLon = pLon
                            val tags = el.optJSONObject("tags")
                            bestName = tags?.optString("name", "")?.ifEmpty { tags.optString("brand", defaultLabel) } ?: defaultLabel
                        }
                    }
                } catch (_: Exception) {}
            }

            if (bestDist == Double.MAX_VALUE) {
                navStatusText = "No $defaultLabel found nearby"
                return@execute
            }

            val label = "$bestName (${String.format(Locale.US, "%.1f km", bestDist / 1000.0)})"
            selectedPinLat = bestLat
            selectedPinLon = bestLon
            selectedPinLabel = label

            if (waypoints.isNotEmpty() && isRouteActive) {
                waypoints.add(0, Waypoint(bestLat, bestLon, label))
            } else {
                waypoints.clear()
                waypoints.add(Waypoint(bestLat, bestLon, label))
            }
            syncWaypointsJson()
            recomputeMultiWaypointRoute(liveLat, liveLon, "My Location", autoResumeActive = autoStart || isRouteActive)
        }
    }

    private fun sendQuickReplySms() {
        try {
            if (lastIncomingNumber.isBlank()) return
            val sms = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                getSystemService(SmsManager::class.java)
            } else {
                @Suppress("DEPRECATION")
                SmsManager.getDefault()
            }
            sms?.sendTextMessage(lastIncomingNumber, null, "Riding my bike right now, will call you back shortly.", null, null)
            speakText("Quick reply sent")
        } catch (_: Exception) {}
    }

    private fun handleRemoteHudCommand(cmd: String) {
        try {
            if (cmd.contains("answer")) {
                val tm = getSystemService(Context.TELECOM_SERVICE) as TelecomManager
                @Suppress("DEPRECATION")
                tm.acceptRingingCall()
            } else if (cmd.contains("decline")) {
                val tm = getSystemService(Context.TELECOM_SERVICE) as TelecomManager
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                    @Suppress("DEPRECATION")
                    tm.endCall()
                }
            } else if (cmd.contains("quick_reply")) {
                val tm = getSystemService(Context.TELECOM_SERVICE) as TelecomManager
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                    @Suppress("DEPRECATION")
                    tm.endCall()
                }
                sendQuickReplySms()
            } else if (cmd.contains("media_play")) {
                dispatchMediaKey(KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE)
            } else if (cmd.contains("media_next")) {
                dispatchMediaKey(KeyEvent.KEYCODE_MEDIA_NEXT)
            } else if (cmd.contains("media_prev")) {
                dispatchMediaKey(KeyEvent.KEYCODE_MEDIA_PREVIOUS)
            } else if (cmd.contains("find_fuel")) {
                speakText("Starting route to nearest petrol pump")
                findNearestPetrolPump(autoStart = true)
            } else if (cmd.contains("find_atm")) {
                speakText("Starting route to nearest ATM")
                findNearestAtm(autoStart = true)
            } else if (cmd.contains("skip_stop")) {
                skipNextWaypoint()
            } else if (cmd.contains("go_home")) {
                val sp = getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                val raw = sp.getString("place_Home", "") ?: ""
                if (raw.isNotEmpty()) {
                    val obj = JSONObject(raw)
                    speakText("Starting route to Home")
                    routeToCoordinates(obj.getDouble("lat"), obj.getDouble("lon"), "Home", autoStart = true)
                } else {
                    speakText("Home location not saved in app yet")
                }
            } else if (cmd.contains("reset_chain")) {
                chainDoneKm = 0.0
                persistServiceCounters()
                sendConfigPacketToHud()
            } else if (cmd.contains("reset_oil")) {
                oilDoneKm = 0.0
                persistServiceCounters()
                sendConfigPacketToHud()
            } else if (cmd.contains("reset_filter")) {
                filterDoneKm = 0.0
                persistServiceCounters()
                sendConfigPacketToHud()
            }
        } catch (_: Exception) {}
    }

    private fun dispatchMediaKey(keyCode: Int) {
        try {
            val am = getSystemService(Context.AUDIO_SERVICE) as AudioManager
            am.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, keyCode))
            am.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_UP, keyCode))
        } catch (_: Exception) {}
    }

    private fun resolveContactName(number: String): String {
        if (number.isBlank()) return "Incoming Call"
        try {
            val uri = Uri.withAppendedPath(ContactsContract.PhoneLookup.CONTENT_FILTER_URI, Uri.encode(number))
            contentResolver.query(uri, arrayOf(ContactsContract.PhoneLookup.DISPLAY_NAME), null, null, null)?.use { c ->
                if (c.moveToFirst()) return c.getString(0) ?: number
            }
        } catch (_: Exception) {}
        return number
    }

    private fun startGpsTracking() {
        try {
            val lm = getSystemService(Context.LOCATION_SERVICE) as LocationManager
            if (lm.allProviders.contains(LocationManager.GPS_PROVIDER)) {
                lm.requestLocationUpdates(LocationManager.GPS_PROVIDER, 800L, 1.0f, this)
            }
            if (lm.allProviders.contains(LocationManager.NETWORK_PROVIDER)) {
                lm.requestLocationUpdates(LocationManager.NETWORK_PROVIDER, 2500L, 5.0f, this)
            }
            val lastKnown = lm.getLastKnownLocation(LocationManager.GPS_PROVIDER)
                ?: lm.getLastKnownLocation(LocationManager.NETWORK_PROVIDER)
            if (lastKnown != null) {
                liveLat = lastKnown.latitude
                liveLon = lastKnown.longitude
                prevLat = liveLat
                prevLon = liveLon
                hasRealGps = true
            }
        } catch (_: Exception) {}
    }

    private fun smoothBearing(currentDeg: Float, targetDeg: Float, alpha: Float): Float {
        val diff = ((targetDeg - currentDeg + 540f) % 360f) - 180f
        return (currentDeg + diff * alpha + 360f) % 360f
    }

    override fun onLocationChanged(location: Location) {
    val acc = if (location.hasAccuracy()) location.accuracy else 999f
    liveAccuracyMeters = acc.roundToInt()

    // Strict filter: require solid GPS accuracy (<= 15 m) to reject indoor/cell/multipath drift
    if (acc > 15f) return

    val rawSpeedMps = if (location.hasSpeed()) location.speed else 0f
    // Treat speeds below 1.4 m/s (~5 km/h) as stationary/walking noise
    val isMoving = rawSpeedMps >= 1.4f
    liveSpeedKmh = if (isMoving) (rawSpeedMps * 3.6f).roundToInt() else 0
    if (liveSpeedKmh > maxSpeedKmh) maxSpeedKmh = liveSpeedKmh

    val prevLoc = Location("").apply { latitude = prevLat; longitude = prevLon }
    val movedMeters = if (hasRealGps && prevLat != 0.0) prevLoc.distanceTo(location) else 0f

    // Only add trip & service distance when actually moving (>= 5 km/h), accurate (<= 15 m),
    // and displaced between 4 m and 250 m (blocks single-step GPS jumps)
    if (hasRealGps && isMoving && movedMeters in 4.0f..250f && acc <= 15f) {
        tripDistanceMeters += movedMeters
        val stepKm = movedMeters / 1000.0
        chainDoneKm += stepKm
        oilDoneKm += stepKm
        filterDoneKm += stepKm
        persistServiceCounters()

        val targetBearing = if (location.hasBearing() && location.bearing != 0f) {
            location.bearing
        } else {
            (prevLoc.bearingTo(location) + 360f) % 360f
        }
        liveBearing = smoothBearing(liveBearing, targetBearing, 0.30f)

        prevLat = location.latitude
        prevLon = location.longitude
        if (isRouteActive) {
            recordedTrack.add(Triple(location.latitude, location.longitude, System.currentTimeMillis()))
        }
    } else if (!hasRealGps) {
        prevLat = location.latitude
        prevLon = location.longitude
    }

    liveLat = location.latitude
    liveLon = location.longitude
    liveAltMeters = if (location.hasAltitude()) location.altitude.roundToInt() else 0
    hasRealGps = true

    fetchLiveWeatherIfNeeded(false)
    if (isRouteActive) {
        updateBuiltInRouteProgress()
    }
}

    fun routeToCoordinates(targetLat: Double, targetLon: Double, label: String, autoStart: Boolean = false) {
        selectedPinLat = targetLat
        selectedPinLon = targetLon
        selectedPinLabel = label
        waypoints.clear()
        waypoints.add(Waypoint(targetLat, targetLon, label))
        syncWaypointsJson()
        offRouteStreak = 0
        navStatusText = "Calculating route..."
        netExecutor.execute {
            recomputeMultiWaypointRoute(liveLat, liveLon, "My Location", autoResumeActive = autoStart)
        }
    }

    fun planFromToRoute(fromText: String, toText: String) {
        Thread {
            try {
                val startCoords = if (fromText.equals("My Location", true) || fromText.isBlank()) {
                    Pair(liveLat, liveLon)
                } else {
                    val fromGeo = geocodeText(fromText)
                    if (fromGeo != null) Pair(fromGeo.first, fromGeo.second) else Pair(liveLat, liveLon)
                }
                val dest = geocodeText(toText) ?: return@Thread
                fetchAndStoreRoute(
                    startCoords.first,
                    startCoords.second,
                    dest.first,
                    dest.second,
                    dest.third,
                    autoStart = false
                )
            } catch (_: Throwable) {}
        }.start()
    }

    private fun syncHudPacket(destLabel: String, etaText: String, turnText: String) {
        try {
            val pkt = JSONObject().apply {
                put("dest", destLabel)
                put("eta", etaText)
                put("turn", turnText)
                put("spd", liveSpeedKmh)
                put("active", isRouteActive)
            }.toString()
            lastSentJson = pkt
        } catch (_: Throwable) {}
    }

    fun routeToCoordinates(lat: Double, lon: Double, label: String, autoStart: Boolean = false) {
        selectedPinLat = lat
        selectedPinLon = lon
        selectedPinLabel = label
        Thread {
            try {
                fetchAndStoreRoute(liveLat, liveLon, lat, lon, label, autoStart = autoStart)
            } catch (_: Throwable) {}
        }.start()
    }

    private fun geocodeText(query: String): Triple<Double, Double, String>? {
        val enc = URLEncoder.encode(query, "UTF-8")
        val url = URL("https://nominatim.openstreetmap.org/search?format=jsonv2&countrycodes=in&limit=1&q=$enc")
        val conn = (url.openConnection() as HttpURLConnection).apply {
            setRequestProperty("User-Agent", "MotoNavCompanion/1.0")
            connectTimeout = 5000
            readTimeout = 5000
        }
        if (conn.responseCode != 200) return null
        val arr = JSONArray(conn.inputStream.bufferedReader().readText())
        if (arr.length() == 0) return null
        val obj = arr.getJSONObject(0)
        val lat = obj.optDouble("lat", Double.NaN)
        val lon = obj.optDouble("lon", Double.NaN)
        if (lat.isNaN() || lon.isNaN()) return null
        val name = obj.optString("display_name", query).substringBefore(",").trim().ifBlank { query }
        return Triple(lat, lon, name)
    }

    private fun fetchAndStoreRoute(
        startLat: Double,
        startLon: Double,
        destLat: Double,
        destLon: Double,
        destLabel: String,
        autoStart: Boolean
    ) {
        val osrmUrl = URL(
            "https://router.project-osrm.org/route/v1/driving/$startLon,$startLat;$destLon,$destLat?overview=full&geometries=geojson&steps=true"
        )
        val conn = (osrmUrl.openConnection() as HttpURLConnection).apply {
            setRequestProperty("User-Agent", "MotoNavCompanion/1.0")
            connectTimeout = 6000
            readTimeout = 6000
        }
        if (conn.responseCode != 200) return
        val json = JSONObject(conn.inputStream.bufferedReader().readText())
        val routes = json.optJSONArray("routes") ?: return
        if (routes.length() == 0) return

        val route = routes.getJSONObject(0)
        val distMeters = route.optDouble("distance", 0.0)
        val durSec = route.optDouble("duration", 0.0)
        val coords = route.optJSONObject("geometry")?.optJSONArray("coordinates") ?: JSONArray()

        val latLonList = JSONArray()
        for (i in 0 until coords.length()) {
            val c = coords.getJSONArray(i)
            latLonList.put(JSONArray().put(c.optDouble(1)).put(c.optDouble(0)))
        }

        val stepsArr = JSONArray()
        val legs = route.optJSONArray("legs") ?: JSONArray()
        if (legs.length() > 0) {
            val steps = legs.getJSONObject(0).optJSONArray("steps") ?: JSONArray()
            for (s in 0 until steps.length()) {
                val st = steps.getJSONObject(s)
                val maneuver = st.optJSONObject("maneuver")
                val dir = maneuver?.optString("modifier", "Continue")?.replace("-", " ")?.replaceFirstChar { it.uppercase() } ?: "Continue"
                val road = st.optString("name", "").ifBlank { "Route" }
                val sDist = st.optDouble("distance", 0.0)
                stepsArr.put(JSONObject().apply {
                    put("dir", dir)
                    put("road", road)
                    put("dist", if (sDist >= 1000) String.format(Locale.US, "%.1f km", sDist / 1000.0) else "${sDist.toInt()} m")
                })
            }
        }

        val distText = if (distMeters >= 1000) String.format(Locale.US, "%.1f km", distMeters / 1000.0) else "${distMeters.toInt()} m"
        val mins = (durSec / 60.0).toInt().coerceAtLeast(1)
        val etaText = if (mins >= 60) "${mins / 60} hr ${mins % 60} min ($distText)" else "$mins min ($distText)"

        val firstStep = if (stepsArr.length() > 0) stepsArr.getJSONObject(0) else null
        val firstTurn = if (firstStep != null) {
            "${firstStep.optString("dist", distText)} • ${firstStep.optString("road", destLabel)}"
        } else {
            "$distText • $destLabel"
        }

        activeRoutePolylineJson = latLonList.toString()
        stepsListJson = stepsArr.toString()
        routeSummaryTitle = destLabel
        etaSummary = etaText
        nextTurnBanner = firstTurn
        isRoutePreview = !autoStart
        isRouteActive = autoStart

        syncHudPacket(destLabel, etaText, firstTurn)
    }

    private fun syncHudPacket(destLabel: String, etaText: String, turnText: String) {
        try {
            val pkt = JSONObject().apply {
                put("dest", destLabel)
                put("eta", etaText)
                put("turn", turnText)
                put("spd", liveSpeedKmh)
                put("active", isRouteActive)
            }.toString()
            lastSentJson = pkt
            sendBleNotification(pkt)
        } catch (_: Throwable) {}
    }

    private fun resolveMapplsEloc(eLoc: String): Pair<Double, Double>? {
        if (eLoc.isBlank() || MAPPLS_STATIC_KEY.startsWith("PASTE_")) return null
        try {
            val url = URL("https://explore.mappls.com/api/places/eloc/$eLoc?access_token=$MAPPLS_STATIC_KEY")
            val conn = (url.openConnection() as HttpURLConnection).apply {
                setRequestProperty("Accept", "application/json")
                connectTimeout = 4000
                readTimeout = 4000
            }
            if (conn.responseCode == 200) {
                val obj = JSONObject(conn.inputStream.bufferedReader().readText())
                val lat = obj.optDouble("latitude", 0.0)
                val lon = obj.optDouble("longitude", 0.0)
                if (lat != 0.0 || lon != 0.0) return Pair(lat, lon)
            }
        } catch (_: Exception) {}
        return null
    }

    fun searchSuggestionsNative(query: String): String {
        val out = JSONArray()
        if (query.trim().length < 2) return "[]"
        val encoded = URLEncoder.encode(query.trim(), "UTF-8")

        // 1. Primary: Mappls Autosuggest using static key in access_token parameter
        if (MAPPLS_STATIC_KEY.isNotBlank() && !MAPPLS_STATIC_KEY.startsWith("PASTE_")) {
            try {
                val url = URL("https://atlas.mappls.com/api/places/search/json?query=$encoded&location=$liveLat,$liveLon&tokenizeAddress=true&access_token=$MAPPLS_STATIC_KEY")
                val conn = (url.openConnection() as HttpURLConnection).apply {
                    setRequestProperty("Accept", "application/json")
                    connectTimeout = 5000
                    readTimeout = 5000
                }
                if (conn.responseCode == 200) {
                    val locs = JSONObject(conn.inputStream.bufferedReader().readText()).optJSONArray("suggestedLocations") ?: JSONArray()
                    for (i in 0 until min(5, locs.length())) {
                        val item = locs.getJSONObject(i)
                        var lat = item.optDouble("latitude", 0.0)
                        var lon = item.optDouble("longitude", 0.0)
                        val eLoc = item.optString("eLoc", "")
                        if (lat == 0.0 && lon == 0.0 && eLoc.isNotEmpty()) {
                            val resolved = resolveMapplsEloc(eLoc)
                            if (resolved != null) {
                                lat = resolved.first
                                lon = resolved.second
                            }
                        }
                        if (lat == 0.0 && lon == 0.0) continue
                        val name = item.optString("placeName", "Location")
                        val sub = item.optString("placeAddress", "")
                        out.put(JSONObject().apply {
                            put("name", name)
                            put("sub", sub)
                            put("lat", lat)
                            put("lon", lon)
                            if (eLoc.isNotEmpty()) put("eLoc", eLoc)
                        })
                    }
                    if (out.length() > 0) return out.toString()
                }
            } catch (_: Exception) {}
        }

        // 2. Automatic Fallback: Photon (OpenStreetMap)
        try {
            val photonUrl = URL("https://photon.komoot.io/api/?limit=5&lat=$liveLat&lon=$liveLon&q=$encoded")
            val conn = (photonUrl.openConnection() as HttpURLConnection).apply {
                setRequestProperty("User-Agent", "MotoNavCompanion/4.3 (Android)")
                connectTimeout = 5000
                readTimeout = 5000
            }
            if (conn.responseCode == 200) {
                val features = JSONObject(conn.inputStream.bufferedReader().readText()).optJSONArray("features") ?: JSONArray()
                for (i in 0 until features.length()) {
                    val f = features.getJSONObject(i)
                    val coords = f.getJSONObject("geometry").getJSONArray("coordinates")
                    val props = f.optJSONObject("properties")
                    val name = props?.optString("name", "")?.ifEmpty { props.optString("street", "Location") } ?: "Location"
                    val sub = listOfNotNull(
                        props?.optString("city", "")?.takeIf { it.isNotEmpty() },
                        props?.optString("state", "")?.takeIf { it.isNotEmpty() }
                    ).joinToString(", ")
                    out.put(JSONObject().apply {
                        put("name", name)
                        put("sub", sub)
                        put("lat", coords.getDouble(1))
                        put("lon", coords.getDouble(0))
                    })
                }
            }
        } catch (_: Exception) {}
        return out.toString()
    }

    private fun triggerAutoReroute() {
        if (isRerouting || waypoints.isEmpty()) return
        val now = SystemClock.elapsedRealtime()
        if (now - lastRerouteTimestampMs < 20000L) return

        isRerouting = true
        offRouteStreak = 0
        lastRerouteTimestampMs = now
        nextTurnBanner = "Rerouting..."
        navStatusText = "Recalculating route..."
        refreshForegroundNotification()
        speakText("Recalculating route")

        val snapLat = liveLat
        val snapLon = liveLon
        netExecutor.execute {
            try {
                recomputeMultiWaypointRoute(snapLat, snapLon, "Current Location", autoResumeActive = true)
            } finally {
                isRerouting = false
            }
        }
    }

    private fun geocodePlace(query: String): Triple<Double, Double, String>? {
        val arr = JSONArray(searchSuggestionsNative(query))
        if (arr.length() > 0) {
            val first = arr.getJSONObject(0)
            return Triple(first.getDouble("lat"), first.getDouble("lon"), first.getString("name"))
        }
        return null
    }

    private fun fetchMapplsBikingRoute(
        sLat: Double, sLon: Double, fromLabel: String, toLabel: String, autoResumeActive: Boolean
    ): Boolean {
        if (MAPPLS_STATIC_KEY.isBlank() || MAPPLS_STATIC_KEY.startsWith("PASTE_")) return false
        try {
            val coordBuilder = StringBuilder("$sLon,$sLat")
            for (wp in waypoints) {
                coordBuilder.append(";${wp.lon},${wp.lat}")
            }
            val coordStr = coordBuilder.toString()
            val urlStr = "https://apis.mappls.com/advancedmaps/v1/$MAPPLS_STATIC_KEY/route_adv/biking/$coordStr?geometries=polyline&steps=true&overview=full&alternatives=false"

            val conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                setRequestProperty("Accept", "application/json")
                connectTimeout = 8000
                readTimeout = 8000
            }
            if (conn.responseCode != 200) return false

            val resp = JSONObject(conn.inputStream.bufferedReader().readText())
            val routes = resp.optJSONArray("routes") ?: return false
            if (routes.length() == 0) return false

            val route0 = routes.getJSONObject(0)
            totalDurationSec = max(60.0, route0.optDouble("duration", 60.0))
            totalRouteMeters = max(1.0, route0.optDouble("distance", 1.0))

            val encodedPoly = route0.optString("geometry", "")
            if (encodedPoly.isEmpty()) return false

            val parsedCoords = decodeGooglePolyline(encodedPoly)
            val leafletPoly = JSONArray()
            for (pt in parsedCoords) leafletPoly.put(JSONArray().put(pt.first).put(pt.second))

            val parsedSteps = mutableListOf<NavStep>()
            val stepsUiArr = JSONArray()
            val legs = route0.optJSONArray("legs")
            if (legs != null) {
                for (l in 0 until legs.length()) {
                    val stepsArr = legs.getJSONObject(l).optJSONArray("steps") ?: JSONArray()
                    for (i in 0 until stepsArr.length()) {
                        val st = stepsArr.getJSONObject(i)
                        val man = st.getJSONObject("maneuver")
                        val loc = man.getJSONArray("location")
                        val type = man.optString("type", "turn")
                        val mod = man.optString("modifier", "straight")
                        val stepDist = st.optDouble("distance", 0.0)
                        val road = st.optString("name", "").ifEmpty { toLabel }
                        parsedSteps.add(NavStep(loc.getDouble(1), loc.getDouble(0), "$type $mod", road, mod, stepDist))

                        stepsUiArr.put(JSONObject().apply {
                            put("dir", mod.replaceFirstChar { it.uppercase() })
                            put("road", road)
                            put("dist", if (stepDist >= 1000) String.format(Locale.US, "%.1f km", stepDist / 1000.0) else "${stepDist.roundToInt()} m")
                        })
                    }
                }
            }

            routeCoords = parsedCoords
            routeSteps = parsedSteps
            activeRoutePolylineJson = leafletPoly.toString()
            stepsListJson = stepsUiArr.toString()
            lastGeoStreamLat = 0.0
            lastGeoStreamLon = 0.0
            offRouteStreak = 0

            val kmStr = String.format(Locale.US, "%.1f", totalRouteMeters / 1000.0)
            val mins = max(1, (totalDurationSec / 60.0).roundToInt())
            val viaTxt = if (waypoints.size > 1) " (${waypoints.size - 1} stop)" else ""
            routeSummaryTitle = "$fromLabel → $toLabel$viaTxt"
            etaSummary = "$mins min • $kmStr km"

            if (autoResumeActive) {
                isRoutePreview = false
                isRouteActive = true
                lastRerouteTimestampMs = SystemClock.elapsedRealtime()
                updateBuiltInRouteProgress()
            } else {
                isRouteActive = false
                isRoutePreview = true
                navStatusText = "Mappls Bike • $etaSummary"
            }
            return true
        } catch (_: Exception) {
            return false
        }
    }

    private fun recomputeMultiWaypointRoute(sLat: Double, sLon: Double, fromLabel: String, autoResumeActive: Boolean) {
        if (waypoints.isEmpty()) return
        val finalWp = waypoints.last()

        // 1. Primary: Mappls Two-Wheeler (biking) Route Adv API
        if (fetchMapplsBikingRoute(sLat, sLon, fromLabel, finalWp.label, autoResumeActive)) {
            return
        }

        // 2. Optional: Google Routes TWO_WHEELER if configured
        if (waypoints.size == 1 && GOOGLE_ROUTES_API_KEY.startsWith("AIza")) {
            if (fetchGoogleTwoWheelerRoute(sLat, sLon, finalWp.lat, finalWp.lon, fromLabel, finalWp.label, autoResumeActive)) {
                return
            }
        }

        // 3. Automatic Fallback: OSRM
        val coordBuilder = StringBuilder("$sLon,$sLat")
        for (wp in waypoints) {
            coordBuilder.append(";${wp.lon},${wp.lat}")
        }
        val coordStr = coordBuilder.toString()

        val urlsToTry = listOf(
            "https://routing.openstreetmap.de/routed-car/route/v1/driving/$coordStr?overview=full&steps=true&geometries=geojson",
            "https://router.project-osrm.org/route/v1/driving/$coordStr?overview=full&steps=true&geometries=geojson"
        )

        var osrmJson: JSONObject? = null
        var lastErr = "Network error"
        for (endpoint in urlsToTry) {
            try {
                val conn = (URL(endpoint).openConnection() as HttpURLConnection).apply {
                    setRequestProperty("User-Agent", "MotoNavCompanion/4.3 (Android)")
                    connectTimeout = 8000
                    readTimeout = 8000
                }
                if (conn.responseCode == 200) {
                    val parsed = JSONObject(conn.inputStream.bufferedReader().readText())
                    if ((parsed.optJSONArray("routes")?.length() ?: 0) > 0) {
                        osrmJson = parsed
                        break
                    }
                } else {
                    lastErr = "HTTP ${conn.responseCode}"
                }
            } catch (e: Exception) {
                lastErr = e.javaClass.simpleName
            }
        }

        if (osrmJson == null) {
            navStatusText = "Route failed ($lastErr)"
            return
        }

        try {
            val route0 = osrmJson.getJSONArray("routes").getJSONObject(0)
            totalDurationSec = route0.optDouble("duration", 0.0)
            val totalDistM = route0.optDouble("distance", 1.0)
            totalRouteMeters = max(1.0, totalDistM)

            val coordsJson = route0.getJSONObject("geometry").getJSONArray("coordinates")
            val parsedCoords = mutableListOf<Pair<Double, Double>>()
            val leafletPoly = JSONArray()
            for (i in 0 until coordsJson.length()) {
                val pt = coordsJson.getJSONArray(i)
                val lat = pt.getDouble(1)
                val lon = pt.getDouble(0)
                parsedCoords.add(Pair(lat, lon))
                leafletPoly.put(JSONArray().put(lat).put(lon))
            }

            val parsedSteps = mutableListOf<NavStep>()
            val stepsUiArr = JSONArray()
            val legs = route0.optJSONArray("legs")
            if (legs != null) {
                for (l in 0 until legs.length()) {
                    val stepsArr = legs.getJSONObject(l).optJSONArray("steps") ?: JSONArray()
                    for (i in 0 until stepsArr.length()) {
                        val st = stepsArr.getJSONObject(i)
                        val man = st.getJSONObject("maneuver")
                        val loc = man.getJSONArray("location")
                        val type = man.optString("type", "turn")
                        val mod = man.optString("modifier", "straight")
                        val stepDist = st.optDouble("distance", 0.0)
                        val road = st.optString("name", "").ifEmpty { finalWp.label }
                        parsedSteps.add(NavStep(loc.getDouble(1), loc.getDouble(0), "$type $mod", road, mod, stepDist))

                        stepsUiArr.put(JSONObject().apply {
                            put("dir", mod.replaceFirstChar { it.uppercase() })
                            put("road", road)
                            put("dist", if (stepDist >= 1000) String.format(Locale.US, "%.1f km", stepDist / 1000.0) else "${stepDist.roundToInt()} m")
                        })
                    }
                }
            }

            routeCoords = parsedCoords
            routeSteps = parsedSteps
            activeRoutePolylineJson = leafletPoly.toString()
            stepsListJson = stepsUiArr.toString()
            lastGeoStreamLat = 0.0
            lastGeoStreamLon = 0.0
            offRouteStreak = 0

            val kmStr = String.format(Locale.US, "%.1f", totalDistM / 1000.0)
            val mins = max(1, (totalDurationSec / 60.0).roundToInt())
            val viaTxt = if (waypoints.size > 1) " (${waypoints.size - 1} stop)" else ""
            routeSummaryTitle = "$fromLabel → ${finalWp.label}$viaTxt"
            etaSummary = "$mins min • $kmStr km"

            if (autoResumeActive) {
                isRoutePreview = false
                isRouteActive = true
                lastRerouteTimestampMs = SystemClock.elapsedRealtime()
                updateBuiltInRouteProgress()
            } else {
                isRouteActive = false
                isRoutePreview = true
                navStatusText = "Route Ready • $etaSummary"
            }
        } catch (_: Exception) {
            navStatusText = "Parse error"
        }
    }

    private fun fetchGoogleTwoWheelerRoute(
        sLat: Double, sLon: Double, tLat: Double, tLon: Double,
        fromLabel: String, toLabel: String, autoResumeActive: Boolean
    ): Boolean {
        try {
            val url = URL("https://routes.googleapis.com/directions/v2:computeRoutes")
            val conn = (url.openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                setRequestProperty("Content-Type", "application/json; charset=UTF-8")
                setRequestProperty("X-Goog-Api-Key", GOOGLE_ROUTES_API_KEY)
                setRequestProperty("X-Goog-FieldMask", "routes.duration,routes.distanceMeters,routes.polyline.encodedPolyline,routes.legs.steps")
                doOutput = true
                connectTimeout = 8000
                readTimeout = 8000
            }
            val body = JSONObject().apply {
                put("origin", JSONObject().put("location", JSONObject().put("latLng", JSONObject().put("latitude", sLat).put("longitude", sLon))))
                put("destination", JSONObject().put("location", JSONObject().put("latLng", JSONObject().put("latitude", tLat).put("longitude", tLon))))
                put("travelMode", "TWO_WHEELER")
                put("polylineQuality", "HIGH_QUALITY")
            }
            conn.outputStream.use { it.write(body.toString().toByteArray(Charsets.UTF_8)) }
            if (conn.responseCode != 200) return false

            val resp = JSONObject(conn.inputStream.bufferedReader().readText())
            val routes = resp.optJSONArray("routes") ?: return false
            if (routes.length() == 0) return false

            val route0 = routes.getJSONObject(0)
            val distMeters = route0.optDouble("distanceMeters", 1.0)
            totalDurationSec = route0.optString("duration", "60s").removeSuffix("s").toDoubleOrNull() ?: 60.0
            totalRouteMeters = max(1.0, distMeters)

            val parsedCoords = decodeGooglePolyline(route0.getJSONObject("polyline").getString("encodedPolyline"))
            val leafletPoly = JSONArray()
            for (pt in parsedCoords) leafletPoly.put(JSONArray().put(pt.first).put(pt.second))

            val parsedSteps = mutableListOf<NavStep>()
            val stepsUiArr = JSONArray()
            val legs = route0.optJSONArray("legs")
            if (legs != null && legs.length() > 0) {
                val stepsArr = legs.getJSONObject(0).optJSONArray("steps") ?: JSONArray()
                for (i in 0 until stepsArr.length()) {
                    val st = stepsArr.getJSONObject(i)
                    val startLoc = st.getJSONObject("startLocation").getJSONObject("latLng")
                    val navInst = st.optJSONObject("navigationInstruction")
                    val maneuver = navInst?.optString("maneuver", "STRAIGHT") ?: "STRAIGHT"
                    val instructionText = navInst?.optString("instructions", toLabel)?.substringBefore("\n") ?: toLabel
                    val stepDist = st.optDouble("distanceMeters", 0.0)
                    parsedSteps.add(NavStep(startLoc.getDouble("latitude"), startLoc.getDouble("longitude"), maneuver, instructionText, maneuver.lowercase(Locale.ROOT), stepDist))
                    stepsUiArr.put(JSONObject().apply {
                        put("dir", maneuver.replace("_", " "))
                        put("road", instructionText)
                        put("dist", if (stepDist >= 1000) String.format(Locale.US, "%.1f km", stepDist / 1000.0) else "${stepDist.roundToInt()} m")
                    })
                }
            }

            routeCoords = parsedCoords
            routeSteps = parsedSteps
            activeRoutePolylineJson = leafletPoly.toString()
            stepsListJson = stepsUiArr.toString()
            lastGeoStreamLat = 0.0
            lastGeoStreamLon = 0.0
            offRouteStreak = 0

            val kmStr = String.format(Locale.US, "%.1f", distMeters / 1000.0)
            val mins = max(1, (totalDurationSec / 60.0).roundToInt())
            routeSummaryTitle = "$fromLabel → $toLabel"
            etaSummary = "$mins min • $kmStr km"

            if (autoResumeActive) {
                isRoutePreview = false
                isRouteActive = true
                lastRerouteTimestampMs = SystemClock.elapsedRealtime()
                updateBuiltInRouteProgress()
            } else {
                isRouteActive = false
                isRoutePreview = true
                navStatusText = "Google Bike • $etaSummary"
            }
            return true
        } catch (_: Exception) {
            return false
        }
    }

    private fun decodeGooglePolyline(encoded: String): MutableList<Pair<Double, Double>> {
        val poly = mutableListOf<Pair<Double, Double>>()
        var index = 0
        val len = encoded.length
        var lat = 0
        var lng = 0
        while (index < len) {
            var b: Int
            var shift = 0
            var result = 0
            do {
                b = encoded[index++].code - 63
                result = result or ((b and 0x1f) shl shift)
                shift += 5
            } while (b >= 0x20 && index < len)
            lat += if ((result and 1) != 0) (result shr 1).inv() else (result shr 1)

            shift = 0
            result = 0
            do {
                b = encoded[index++].code - 63
                result = result or ((b and 0x1f) shl shift)
                shift += 5
            } while (b >= 0x20 && index < len)
            lng += if ((result and 1) != 0) (result shr 1).inv() else (result shr 1)

            poly.add(Pair(lat / 1E5, lng / 1E5))
        }
        return poly
    }

    private fun haversineMeters(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Double {
        val r = 6371000.0
        val dLat = Math.toRadians(lat2 - lat1)
        val dLon = Math.toRadians(lon2 - lon1)
        val a = sin(dLat / 2).pow(2) + cos(Math.toRadians(lat1)) * cos(Math.toRadians(lat2)) * sin(dLon / 2).pow(2)
        return 2 * r * asin(sqrt(a))
    }

    private fun distanceToSegmentMeters(
        pLat: Double, pLon: Double, aLat: Double, aLon: Double, bLat: Double, bLon: Double
    ): Double {
        val mPerLat = 111320.0
        val mPerLon = 111320.0 * cos(Math.toRadians(pLat))
        val ax = (aLon - pLon) * mPerLon
        val ay = (aLat - pLat) * mPerLat
        val bx = (bLon - pLon) * mPerLon
        val by = (bLat - pLat) * mPerLat
        val dx = bx - ax
        val dy = by - ay
        val lenSq = dx * dx + dy * dy
        val t = if (lenSq > 0.0) max(0.0, min(1.0, -(ax * dx + ay * dy) / lenSq)) else 0.0
        val projX = ax + t * dx
        val projY = ay + t * dy
        return hypot(projX, projY)
    }

    private fun updateBuiltInRouteProgress() {
        if (!isRouteActive || routeCoords.isEmpty() || waypoints.isEmpty()) return

        if (waypoints.size > 1) {
            val nextWp = waypoints[0]
            if (haversineMeters(liveLat, liveLon, nextWp.lat, nextWp.lon) < 30.0) {
                waypoints.removeAt(0)
                syncWaypointsJson()
                speakText("Reached ${nextWp.label}. Continuing to ${waypoints.first().label}")
            }
        }

        // Measure perpendicular distance to route segments rather than sparse vertices
        var closestIdx = 0
        var minDist = Double.MAX_VALUE
        if (routeCoords.size == 1) {
            minDist = haversineMeters(liveLat, liveLon, routeCoords[0].first, routeCoords[0].second)
        } else {
            for (i in 0 until routeCoords.size - 1) {
                val d = distanceToSegmentMeters(
                    liveLat, liveLon,
                    routeCoords[i].first, routeCoords[i].second,
                    routeCoords[i + 1].first, routeCoords[i + 1].second
                )
                if (d < minDist) {
                    minDist = d
                    closestIdx = i
                }
            }
        }

        // Require 3 consecutive off-route fixes (>85m) with good GPS accuracy before rerouting
        if (hasRealGps && (liveAccuracyMeters in 1..25) && liveSpeedKmh >= 5) {
            if (minDist > 85.0) {
                offRouteStreak++
                if (offRouteStreak >= 3) {
                    triggerAutoReroute()
                    return
                }
            } else {
                offRouteStreak = 0
            }
        }

        var nextStep: NavStep? = null
        var nextStep2: NavStep? = null
        var distToTurn = 0.0
        for (idx in routeSteps.indices) {
            val st = routeSteps[idx]
            val d = haversineMeters(liveLat, liveLon, st.lat, st.lon)
            if (d > 15.0) {
                nextStep = st
                distToTurn = d
                if (idx + 1 < routeSteps.size) nextStep2 = routeSteps[idx + 1]
                break
            }
        }

        if (nextStep != null) {
            val speedMps = max(4.0, liveSpeedKmh / 3.6)
            val earlyWarnDist = max(120.0, min(450.0, speedMps * 12.0))
            val finalWarnDist = max(35.0, min(110.0, speedMps * 3.0))

            if (distToTurn <= earlyWarnDist && !nextStep.spokenAt250m) {
                nextStep.spokenAt250m = true
                speakText("In ${distToTurn.roundToInt()} meters, ${nextStep.roadName}")
            } else if (distToTurn <= finalWarnDist && !nextStep.spokenAt60m) {
                nextStep.spokenAt60m = true
                speakText(nextStep.roadName)
            }
        }

        val finalWp = waypoints.last()
        val remMeters = haversineMeters(liveLat, liveLon, finalWp.lat, finalWp.lon)
        val rawPct = (((totalRouteMeters - remMeters) / totalRouteMeters) * 100.0).roundToInt()
        val progressPct = max(0, min(100, rawPct))

        val curLoc = Location("").apply { latitude = liveLat; longitude = liveLon }
        val dstLoc = Location("").apply { latitude = finalWp.lat; longitude = finalWp.lon }
        val destBearing = ((curLoc.bearingTo(dstLoc) + 360f) % 360f).toInt()

        val distFormatted = if (distToTurn >= 1000.0) String.format(Locale.US, "%.1f km", distToTurn / 1000.0) else "${distToTurn.roundToInt()} m"
        val remKm = String.format(Locale.US, "%.1f", remMeters / 1000.0)
        val etaMins = max(1, (totalDurationSec / 60.0).roundToInt())
        val roadTitle = (nextStep?.roadName ?: finalWp.label).take(26)

        val thenStr = if (nextStep2 != null) {
            val d2 = if (nextStep2.distMeters >= 1000.0) String.format(Locale.US, "%.1fkm", nextStep2.distMeters / 1000.0) else "${nextStep2.distMeters.roundToInt()}m"
            "Then $d2 ${nextStep2.modifier.uppercase(Locale.ROOT)}"
        } else ""

        nextTurnBanner = "$distFormatted • $roadTitle"
        etaSummary = "$etaMins min • $remKm km"
        refreshForegroundNotification()

        sendJson(JSONObject().apply {
            put("type", "nav")
            put("active", true)
            put("maneuver", nextStep?.instruction ?: "STRAIGHT")
            put("distance", distFormatted)
            put("road", roadTitle)
            if (thenStr.isNotEmpty()) put("then", thenStr)
            put("eta", etaSummary)
            put("speed", "$liveSpeedKmh km/h")
            put("time", formattedClockNow())
            put("overspeed", liveSpeedKmh > speedLimitKmh)
            put("night", isNightActive())
            put("alt", liveAltMeters)
            put("lat", String.format(Locale.US, "%.6f", liveLat).toDouble())
            put("lon", String.format(Locale.US, "%.6f", liveLon).toDouble())
            put("bearing", liveBearing.toInt())
            put("destBearing", destBearing)
            put("progress", progressPct)
        })

        val movedSinceGeo = haversineMeters(liveLat, liveLon, lastGeoStreamLat, lastGeoStreamLon)
        if (movedSinceGeo > 40.0 || lastGeoStreamLat == 0.0) {
            streamExactRouteAndSurroundingRoads(closestIdx)
        }
    }

    private fun streamExactRouteAndSurroundingRoads(startRouteIdx: Int) {
        val anchorLat = liveLat
        val anchorLon = liveLon
        val mPerLat = 111320.0
        val mPerLon = 111320.0 * cos(Math.toRadians(anchorLat))

        val routeArr = JSONArray()
        routeArr.put(1)
        routeArr.put(0)
        routeArr.put(0)
        var accumDist = 0.0
        var prevPt = Pair(anchorLat, anchorLon)

        for (i in startRouteIdx until routeCoords.size) {
            val pt = routeCoords[i]
            accumDist += haversineMeters(prevPt.first, prevPt.second, pt.first, pt.second)
            prevPt = pt
            routeArr.put(((pt.second - anchorLon) * mPerLon).roundToInt())
            routeArr.put(((pt.first - anchorLat) * mPerLat).roundToInt())
            if (accumDist > 260.0 || routeArr.length() >= 25) break
        }

        lastGeoStreamLat = anchorLat
        lastGeoStreamLon = anchorLon

        sendJson(JSONObject().apply {
            put("type", "geo")
            put("lat", String.format(Locale.US, "%.6f", anchorLat).toDouble())
            put("lon", String.format(Locale.US, "%.6f", anchorLon).toDouble())
            put("w", JSONArray())
            put("r", routeArr)
        })

        if (isFetchingRoads) return
        isFetchingRoads = true
        netExecutor.execute {
            try {
                val waysArr = JSONArray()
                val query = "[out:json][timeout:5];way(around:200,$anchorLat,$anchorLon)[\"highway\"];out geom;"
                val url = URL("https://overpass-api.de/api/interpreter?data=" + URLEncoder.encode(query, "UTF-8"))
                val conn = (url.openConnection() as HttpURLConnection).apply {
                    setRequestProperty("User-Agent", "MotoNavCompanion/4.3")
                    connectTimeout = 4500
                    readTimeout = 4500
                }
                val elements = JSONObject(conn.inputStream.bufferedReader().readText()).optJSONArray("elements") ?: JSONArray()
                for (i in 0 until elements.length()) {
                    if (waysArr.length() >= 6) break
                    val el = elements.getJSONObject(i)
                    if (el.optString("type") != "way") continue
                    val geom = el.optJSONArray("geometry") ?: continue
                    if (geom.length() < 2) continue

                    val hw = el.optJSONObject("tags")?.optString("highway") ?: ""
                    val isMajor = if (hw.contains("primary") || hw.contains("trunk") || hw.contains("motorway") || hw.contains("secondary")) 1 else 0
                    val pts = JSONArray()
                    pts.put(isMajor)
                    val step = max(1, geom.length() / 4)
                    var idx = 0
                    while (idx < geom.length()) {
                        val gpt = geom.getJSONObject(idx)
                        pts.put(((gpt.getDouble("lon") - anchorLon) * mPerLon).roundToInt())
                        pts.put(((gpt.getDouble("lat") - anchorLat) * mPerLat).roundToInt())
                        idx += step
                    }
                    waysArr.put(pts)
                }

                val fullGeo = JSONObject().apply {
                    put("type", "geo")
                    put("lat", String.format(Locale.US, "%.6f", anchorLat).toDouble())
                    put("lon", String.format(Locale.US, "%.6f", anchorLon).toDouble())
                    put("w", waysArr)
                    put("r", routeArr)
                }
                while (fullGeo.toString().length > 410 && waysArr.length() > 1) {
                    waysArr.remove(waysArr.length() - 1)
                }
                sendJson(fullGeo)
            } catch (_: Exception) {
            } finally {
                isFetchingRoads = false
            }
        }
    }

    private fun startHeartbeatLoop() {
        handler.postDelayed(object : Runnable {
            override fun run() {
                if (liveSpeedKmh >= 4) movingTimeSeconds += 3L
                if (rxCharacteristic == null && savedBleAddress.isNotEmpty() && !userManuallyDisconnected) {
                    connectToDeviceAddress(savedBleAddress)
                }
                if (isRouteActive && hasRealGps) updateBuiltInRouteProgress()
                pollActiveMediaSession()
                val bm = getSystemService(Context.BATTERY_SERVICE) as BatteryManager
                phoneBatteryPct = bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)
                sendJson(JSONObject().apply {
                    put("type", "status")
                    put("battery", phoneBatteryPct)
                    put("time", formattedClockNow())
                    put("night", isNightActive())
                    put("alt", liveAltMeters)
                    if (mediaTitle.isNotEmpty()) put("media", mediaTitle.take(24))
                    if (hasRealGps) {
                        put("lat", String.format(Locale.US, "%.6f", liveLat).toDouble())
                        put("lon", String.format(Locale.US, "%.6f", liveLon).toDouble())
                    }
                })
                handler.postDelayed(this, 3000L)
            }
        }, 2000L)
    }

    private fun pollActiveMediaSession() {
        try {
            val msm = getSystemService(Context.MEDIA_SESSION_SERVICE) as MediaSessionManager
            val controllers = msm.getActiveSessions(ComponentName(this, MotoNavBridgeService::class.java))
            if (controllers.isNotEmpty()) {
                val meta = controllers[0].metadata
                val title = meta?.getString(android.media.MediaMetadata.METADATA_KEY_TITLE) ?: ""
                val artist = meta?.getString(android.media.MediaMetadata.METADATA_KEY_ARTIST) ?: ""
                if (title.isNotEmpty()) {
                    mediaTitle = title
                    mediaArtist = artist
                }
            }
        } catch (_: Exception) {}
    }

    fun startBleScan(clearOld: Boolean = false) {
        val adapter = (getSystemService(Context.BLUETOOTH_SERVICE) as BluetoothManager).adapter
        if (adapter == null || !adapter.isEnabled) {
            statusText = "Phone Bluetooth is OFF"
            return
        }
        val scanner = adapter.bluetoothLeScanner ?: return
        if (clearOld) discoveredDevices.clear()
        if (isScanning) {
            try { scanner.stopScan(scanCallback) } catch (_: Exception) {}
        }
        val settings = ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY).build()
        isScanning = true
        statusText = "Scanning nearby devices..."
        refreshForegroundNotification()
        scanner.startScan(null, settings, scanCallback)

        handler.postDelayed({
            if (isScanning) {
                isScanning = false
                try { scanner.stopScan(scanCallback) } catch (_: Exception) {}
                if (rxCharacteristic == null) {
                    statusText = if (discoveredDevices.isEmpty()) "No ESP32 found — Check BT ON" else "Tap a device below to connect"
                }
            }
        }, 10000L)
    }

    fun connectToDeviceAddress(address: String) {
        val cleanAddr = address.trim()
        if (cleanAddr.isEmpty()) return
        val adapter = (getSystemService(Context.BLUETOOTH_SERVICE) as BluetoothManager).adapter ?: return
        if (!adapter.isEnabled) {
            statusText = "Phone Bluetooth is OFF"
            return
        }
        userManuallyDisconnected = false
        savedBleAddress = cleanAddr
        getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).edit()
            .putString("saved_ble_addr", cleanAddr)
            .apply()

        if (isScanning) {
            isScanning = false
            try { adapter.bluetoothLeScanner?.stopScan(scanCallback) } catch (_: Exception) {}
        }
        try { bluetoothGatt?.close() } catch (_: Exception) {}
        rxCharacteristic = null
        connectedDeviceAddress = cleanAddr
        statusText = "Connecting to $cleanAddr..."
        refreshForegroundNotification()
        val device = adapter.getRemoteDevice(cleanAddr)
        bluetoothGatt = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            device.connectGatt(this, false, gattCallback, BluetoothDevice.TRANSPORT_LE)
        } else {
            device.connectGatt(this, false, gattCallback)
        }
    }

    fun disconnectBleDevice() {
        userManuallyDisconnected = true
        try {
            bluetoothGatt?.disconnect()
            bluetoothGatt?.close()
        } catch (_: Exception) {}
        bluetoothGatt = null
        rxCharacteristic = null
        connectedDeviceAddress = ""
        statusText = "Disconnected (Saved)"
        refreshForegroundNotification()
    }

    fun forgetSavedBleDevice() {
        savedBleAddress = ""
        getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).edit()
            .remove("saved_ble_addr")
            .apply()
        disconnectBleDevice()
        statusText = "Saved HUD forgotten"
    }

    private val scanCallback = object : ScanCallback() {
        override fun onScanResult(callbackType: Int, result: ScanResult) {
            val dev = result.device ?: return
            val addr = dev.address ?: return
            val advName = result.scanRecord?.deviceName ?: dev.name ?: ""
            val hasService = result.scanRecord?.serviceUuids?.any { it.uuid == SERVICE_UUID } == true

            if (advName.isBlank() && !hasService) return
            val displayName = advName.ifBlank { "ESP32 HUD" }
            val isMotoNav = displayName.contains("MotoNav", ignoreCase = true) ||
                            displayName.contains("ESP32", ignoreCase = true) || hasService

            discoveredDevices[addr] = JSONObject().apply {
                put("name", displayName)
                put("address", addr)
                put("rssi", result.rssi)
                put("isMotoNav", isMotoNav)
            }

            if (savedBleAddress.isNotEmpty() && addr.equals(savedBleAddress, ignoreCase = true) && rxCharacteristic == null && !userManuallyDisconnected) {
                connectToDeviceAddress(addr)
            }
        }
    }

    private val gattCallback = object : BluetoothGattCallback() {
        override fun onConnectionStateChange(gatt: BluetoothGatt, status: Int, newState: Int) {
            if (newState == BluetoothProfile.STATE_CONNECTED) {
                statusText = "Discovering HUD services..."
                gatt.requestMtu(512)
            } else if (newState == BluetoothProfile.STATE_DISCONNECTED) {
                rxCharacteristic = null
                isWriting = false
                connectedDeviceAddress = ""
                statusText = if (savedBleAddress.isNotEmpty() && !userManuallyDisconnected) "Reconnecting saved HUD..." else "Disconnected"
                refreshForegroundNotification()
                if (savedBleAddress.isNotEmpty() && !userManuallyDisconnected) {
                    handler.postDelayed({
                        if (rxCharacteristic == null && !userManuallyDisconnected) {
                            connectToDeviceAddress(savedBleAddress)
                        }
                    }, 3000L)
                }
            }
        }

        override fun onMtuChanged(gatt: BluetoothGatt, mtu: Int, status: Int) {
            gatt.discoverServices()
        }

        override fun onServicesDiscovered(gatt: BluetoothGatt, status: Int) {
            val svc = gatt.getService(SERVICE_UUID)
            rxCharacteristic = svc?.getCharacteristic(RX_UUID)
            val txChar = svc?.getCharacteristic(TX_UUID)
            if (txChar != null) {
                gatt.setCharacteristicNotification(txChar, true)
                val desc = txChar.getDescriptor(CCCD_UUID)
                if (desc != null) {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                        gatt.writeDescriptor(desc, BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE)
                    } else {
                        @Suppress("DEPRECATION")
                        desc.value = BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
                        @Suppress("DEPRECATION")
                        gatt.writeDescriptor(desc)
                    }
                }
            }
            statusText = if (rxCharacteristic != null) "BLE Live (Auto-Saved)" else "UUID Error"
            refreshForegroundNotification()
            handler.postDelayed({ sendConfigPacketToHud() }, 500L)
        }

        @Deprecated("Deprecated in Java")
        override fun onCharacteristicChanged(gatt: BluetoothGatt, c: BluetoothGattCharacteristic) {
            @Suppress("DEPRECATION")
            val cmd = c.value?.toString(Charsets.UTF_8) ?: return
            handleRemoteHudCommand(cmd)
        }

        override fun onCharacteristicChanged(gatt: BluetoothGatt, c: BluetoothGattCharacteristic, value: ByteArray) {
            handleRemoteHudCommand(value.toString(Charsets.UTF_8))
        }

        override fun onCharacteristicWrite(gatt: BluetoothGatt, c: BluetoothGattCharacteristic, status: Int) {}
    }

    fun sendJson(obj: JSONObject) {
        val str = obj.toString()
        lastSentJson = if (str.length > 90) str.take(90) + "..." else str
        val bytes = str.toByteArray(Charsets.UTF_8)
        synchronized(writeQueue) {
            if (writeQueue.size > 6) writeQueue.poll()
            writeQueue.add(bytes)
        }
        flushWriteQueue()
    }

    private fun flushWriteQueue() {
        val gatt = bluetoothGatt ?: return
        val rx = rxCharacteristic ?: return
        synchronized(writeQueue) {
            if (isWriting || writeQueue.isEmpty()) return
            val next = writeQueue.poll() ?: return
            isWriting = true
            val ok = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                gatt.writeCharacteristic(rx, next, BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE) == BluetoothStatusCodes.SUCCESS
            } else {
                @Suppress("DEPRECATION")
                rx.value = next
                rx.writeType = BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE
                @Suppress("DEPRECATION")
                gatt.writeCharacteristic(rx)
            }
            if (!ok) {
                isWriting = false
            } else {
                handler.postDelayed({
                    isWriting = false
                    flushWriteQueue()
                }, 65L)
            }
        }
    }

    override fun onNotificationPosted(sbn: StatusBarNotification) {
        val pkg = sbn.packageName ?: return
        if (pkg == packageName) return
        val p = pkg.lowercase(Locale.ROOT)
        if (p.contains("maps") || p.contains("osmand") || p.contains("waze")) return

        val notif = sbn.notification ?: return
        if ((notif.flags and Notification.FLAG_GROUP_SUMMARY) != 0) return
        val extras = notif.extras ?: return
        val title = extras.getCharSequence(Notification.EXTRA_TITLE)?.toString()?.trim() ?: ""
        val text = extras.getCharSequence(Notification.EXTRA_TEXT)?.toString()?.trim() ?: ""
        val bigText = extras.getCharSequence(Notification.EXTRA_BIG_TEXT)?.toString()?.trim() ?: text
        if (title.isEmpty() && bigText.isEmpty()) return

        if (p.contains("spotify") || p.contains("music") || p.contains("youtube")) {
            mediaTitle = title
            mediaArtist = bigText
            return
        }

        val appLabel = try {
            packageManager.getApplicationLabel(packageManager.getApplicationInfo(pkg, 0)).toString()
        } catch (_: Exception) { pkg }

        sendJson(JSONObject().apply {
            put("type", "notification")
            put("app", appLabel.take(20))
            put("title", title.take(26))
            put("text", bigText.take(60))
        })
    }
}