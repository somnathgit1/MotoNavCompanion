package com.motonav.bridge

import android.Manifest
import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.bluetooth.le.BluetoothLeScanner
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanResult
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

class MotoNavBridgeService : Service() {

    companion object {
        const val PREFS_NAME = "motonav_bridge_prefs"
        private const val CHANNEL_ID = "motonav_bridge_channel"
        private const val NOTIF_ID = 1001

        // Matches ESP32 MotoNav-Bridge GATT UUIDs
        val MOTONAV_SERVICE_UUID: UUID = UUID.fromString("7b6a0001-7a5d-4f2a-9b1d-2f4a6c8e0001")
        val MOTONAV_RX_UUID: UUID      = UUID.fromString("7b6a0002-7a5d-4f2a-9b1d-2f4a6c8e0001")
        val MOTONAV_TX_UUID: UUID      = UUID.fromString("7b6a0003-7a5d-4f2a-9b1d-2f4a6c8e0001")
        private val CCCD_UUID: UUID    = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb")

        @Volatile
        var instance: MotoNavBridgeService? = null

        @Volatile
        var statusText: String = "Idle"

        @Volatile
        var navStatusText: String = "Ready to Ride"

        @Volatile
        var routeSummaryTitle: String = ""

        @Volatile
        var nextTurnBanner: String = "200 m • Follow Route"

        @Volatile
        var etaSummary: String = ""

        @Volatile
        var isRouteActive: Boolean = false

        @Volatile
        var isRoutePreview: Boolean = false

        @Volatile
        var liveLat: Double = 22.5726

        @Volatile
        var liveLon: Double = 88.3639

        @Volatile
        var liveBearing: Float = 0f

        @Volatile
        var hasRealGps: Boolean = false

        @Volatile
        var liveAltMeters: Int = 0

        @Volatile
        var liveAccuracyMeters: Int = 0

        @Volatile
        var elevationGainMeters: Double = 0.0

        @Volatile
        var elevationLossMeters: Double = 0.0

        @Volatile
        var phoneBatteryPct: Int = 100

        @Volatile
        var liveSpeedKmh: Int = 0

        @Volatile
        var maxSpeedKmh: Int = 0

        @Volatile
        var speedLimitKmh: Int = 80

        @Volatile
        var nightModeOverride: Int = 0 // 0 = Auto, 1 = Day, 2 = Night

        @Volatile
        var clock24h: Boolean = false

        @Volatile
        var clusterSkinIdx: Int = 0

        @Volatile
        var weatherSummary: String = "--°C"

        @Volatile
        var chainIntervalKm: Int = 500

        @Volatile
        var chainDoneKm: Double = 0.0

        @Volatile
        var oilIntervalKm: Int = 3000

        @Volatile
        var oilDoneKm: Double = 0.0

        @Volatile
        var filterIntervalKm: Int = 6000

        @Volatile
        var filterDoneKm: Double = 0.0

        @Volatile
        var mediaTitle: String = ""

        @Volatile
        var tripDistanceMeters: Double = 0.0

        @Volatile
        var totalJourneyMeters: Double = 0.0

        @Volatile
        var activeJourneyMeters: Double = 0.0

        @Volatile
        var movingTimeSeconds: Long = 0L

        @Volatile
        var totalDurationSeconds: Long = 0L

        @Volatile
        var activeJourneySeconds: Long = 0L

        @Volatile
        var activeJourneyMaxSpeedKmh: Int = 0

        @Volatile
        var voiceEnabled: Boolean = true

        @Volatile
        var activeRoutePolylineJson: String = "[]"

        @Volatile
        var stepsListJson: String = "[]"

        @Volatile
        var waypointsListJson: String = "[]"

        @Volatile
        var selectedPinLat: Double = 0.0

        @Volatile
        var selectedPinLon: Double = 0.0

        @Volatile
        var selectedPinLabel: String = ""

        @Volatile
        var connectedDeviceAddress: String = ""

        @Volatile
        var savedBleAddress: String = ""

        @Volatile
        var lastSentJson: String = "None"

        @Volatile
        var lastEspCmd: String = ""

        val discoveredDevices = ConcurrentHashMap<String, JSONObject>()
    }

    private val handler = Handler(Looper.getMainLooper())
    private var locationManager: LocationManager? = null
    private var bluetoothGatt: BluetoothGatt? = null
    private var rxCharacteristic: BluetoothGattCharacteristic? = null
    private var bleScanner: BluetoothLeScanner? = null
    private var isScanning = false
    private var lastLocation: Location? = null
    private var lastAltitudeMeters: Double? = null
    private var lastStepDir: String = "STRAIGHT"
    private var lastStepDist: String = "200 m"
    private var lastStepRoad: String = "Following Route"
    private var lastStepThen: String = ""
    private val waypoints = mutableListOf<Triple<Double, Double, String>>()
    private val txBuffer = StringBuilder()

    private val locationListener = object : LocationListener {
        override fun onLocationChanged(loc: Location) {
            if (loc.latitude == 0.0 && loc.longitude == 0.0) return

            val prev = lastLocation
            var movedMeters = 0.0
            if (prev != null) {
                movedMeters = prev.distanceTo(loc).toDouble()
            }

            val rawSpeedKmh = if (loc.hasSpeed()) (loc.speed * 3.6f).toInt() else 0
            val effectiveSpeed = if (rawSpeedKmh < 3 && movedMeters < 15.0) 0 else rawSpeedKmh

            liveLat = loc.latitude
            liveLon = loc.longitude
            hasRealGps = true
            if (loc.hasAccuracy()) liveAccuracyMeters = loc.accuracy.toInt()
            if (loc.hasBearing() && effectiveSpeed > 2) liveBearing = loc.bearing

            if (loc.hasAltitude()) {
                val alt = loc.altitude
                liveAltMeters = alt.toInt()
                val prevAlt = lastAltitudeMeters
                if (prevAlt != null && effectiveSpeed > 0) {
                    val deltaAlt = alt - prevAlt
                    if (deltaAlt > 1.0) elevationGainMeters += deltaAlt
                    else if (deltaAlt < -1.0) elevationLossMeters += (-deltaAlt)
                }
                lastAltitudeMeters = alt
            }

            liveSpeedKmh = effectiveSpeed
            if (effectiveSpeed > maxSpeedKmh) maxSpeedKmh = effectiveSpeed
            if (isRouteActive && effectiveSpeed > activeJourneyMaxSpeedKmh) {
                activeJourneyMaxSpeedKmh = effectiveSpeed
            }

            if (prev != null && effectiveSpeed > 1 && movedMeters in 2.0..500.0) {
                tripDistanceMeters += movedMeters
                totalJourneyMeters += movedMeters
                if (isRouteActive) activeJourneyMeters += movedMeters
                chainDoneKm += movedMeters / 1000.0
                oilDoneKm += movedMeters / 1000.0
                filterDoneKm += movedMeters / 1000.0
                saveCumulativeStats()
            }

            lastLocation = loc
            pushHudTelemetry()
        }

        @Deprecated("Deprecated in Android")
        override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?) {}
        override fun onProviderEnabled(provider: String) {}
        override fun onProviderDisabled(provider: String) {}
    }

    private val tickerRunnable = object : Runnable {
        override fun run() {
            totalDurationSeconds += 1L
            if (liveSpeedKmh > 1) movingTimeSeconds += 1L
            if (isRouteActive) activeJourneySeconds += 1L
            pushHudTelemetry()
            handler.postDelayed(this, 1000L)
        }
    }

    override fun onCreate() {
        super.onCreate()
        instance = this
        loadSavedPrefs()
        createNotificationChannel()
        startForeground(NOTIF_ID, buildForegroundNotification())
        startLocationUpdates()
        handler.post(tickerRunnable)
        if (savedBleAddress.isNotBlank() && connectedDeviceAddress.isBlank()) {
            connectToDeviceAddress(savedBleAddress)
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        startForeground(NOTIF_ID, buildForegroundNotification())
        startLocationUpdates()
        return START_STICKY
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        handler.removeCallbacks(tickerRunnable)
        saveCumulativeStats()
        stopBleScan(clearOld = false)
        try { locationManager?.removeUpdates(locationListener) } catch (_: Throwable) {}
        try { bluetoothGatt?.close() } catch (_: Throwable) {}
        bluetoothGatt = null
        rxCharacteristic = null
        connectedDeviceAddress = ""
        if (instance === this) instance = null
        super.onDestroy()
    }

    private fun loadSavedPrefs() {
        val sp = getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        speedLimitKmh = sp.getInt("speedLimit", 80)
        nightModeOverride = sp.getInt("nightMode", 0)
        clock24h = sp.getBoolean("clock24h", false)
        clusterSkinIdx = sp.getInt("skinIdx", 0)
        chainIntervalKm = sp.getInt("chainInt", 500)
        chainDoneKm = sp.getFloat("chainDone", 0f).toDouble()
        oilIntervalKm = sp.getInt("oilInt", 3000)
        oilDoneKm = sp.getFloat("oilDone", 0f).toDouble()
        filterIntervalKm = sp.getInt("filterInt", 6000)
        filterDoneKm = sp.getFloat("filterDone", 0f).toDouble()
        savedBleAddress = sp.getString("savedBleAddr", "") ?: ""
        totalJourneyMeters = sp.getFloat("totalJourneyM", 0f).toDouble()
        totalDurationSeconds = sp.getLong("totalDurationS", 0L)
        elevationGainMeters = sp.getFloat("elevGainM", 0f).toDouble()
        elevationLossMeters = sp.getFloat("elevLossM", 0f).toDouble()
    }

    private fun saveCumulativeStats() {
        getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).edit()
            .putFloat("totalJourneyM", totalJourneyMeters.toFloat())
            .putLong("totalDurationS", totalDurationSeconds)
            .putFloat("elevGainM", elevationGainMeters.toFloat())
            .putFloat("elevLossM", elevationLossMeters.toFloat())
            .apply()
    }

    fun isNightActive(): Boolean {
        return when (nightModeOverride) {
            1 -> false
            2 -> true
            else -> {
                val hr = Calendar.getInstance().get(Calendar.HOUR_OF_DAY)
                hr < 6 || hr >= 19
            }
        }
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
            .putInt("skinIdx", skinIdx)
            .apply()
        pushCfgPacket()
        pushHudTelemetry()
    }

    fun saveServiceConfig(cInt: Int, cDone: Double, oInt: Int, oDone: Double, fInt: Int, fDone: Double) {
        chainIntervalKm = cInt
        chainDoneKm = cDone
        oilIntervalKm = oInt
        oilDoneKm = oDone
        filterIntervalKm = fInt
        filterDoneKm = fDone
        getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).edit()
            .putInt("chainInt", cInt)
            .putFloat("chainDone", cDone.toFloat())
            .putInt("oilInt", oInt)
            .putFloat("oilDone", oDone.toFloat())
            .putInt("filterInt", fInt)
            .putFloat("filterDone", fDone.toFloat())
            .apply()
        pushCfgPacket()
        pushHudTelemetry()
    }

    fun resetTripStats() {
        tripDistanceMeters = 0.0
        activeJourneyMeters = 0.0
        movingTimeSeconds = 0L
        activeJourneySeconds = 0L
        maxSpeedKmh = 0
        activeJourneyMaxSpeedKmh = 0
        elevationGainMeters = 0.0
        elevationLossMeters = 0.0
        saveCumulativeStats()
        pushHudTelemetry()
    }

    fun importGpxTrack(gpxContent: String) {
        val pts = JSONArray()
        val regex = Regex("""<trkpt[^>]*lat="([^"]+)"[^>]*lon="([^"]+)"""")
        for (match in regex.findAll(gpxContent)) {
            val lat = match.groupValues[1].toDoubleOrNull()
            val lon = match.groupValues[2].toDoubleOrNull()
            if (lat != null && lon != null) {
                pts.put(JSONArray().put(lat).put(lon))
            }
        }
        if (pts.length() > 1) {
            activeRoutePolylineJson = pts.toString()
            routeSummaryTitle = "Imported GPX Track"
            etaSummary = "${pts.length()} track points"
            isRoutePreview = true
            isRouteActive = false
            navStatusText = "GPX Route Loaded"
            pushHudTelemetry()
        }
    }

    fun searchSuggestionsNative(query: String): String {
        val q = query.trim()
        if (q.length < 2) return "[]"
        val out = JSONArray()
        try {
            val enc = URLEncoder.encode(q, "UTF-8")
            val box = "${liveLon - 0.5},${liveLat - 0.5},${liveLon + 0.5},${liveLat + 0.5}"
            val url = URL("https://nominatim.openstreetmap.org/search?format=jsonv2&countrycodes=in&limit=12&q=$enc&viewbox=$box")
            val conn = (url.openConnection() as HttpURLConnection).apply {
                setRequestProperty("User-Agent", "MotoNavCompanion/1.0")
                connectTimeout = 5000
                readTimeout = 5000
            }
            if (conn.responseCode == 200) {
                val arr = JSONArray(conn.inputStream.bufferedReader().readText())
                for (i in 0 until arr.length()) {
                    val o = arr.getJSONObject(i)
                    val pLat = o.optDouble("lat", Double.NaN)
                    val pLon = o.optDouble("lon", Double.NaN)
                    if (pLat.isNaN() || pLon.isNaN()) continue
                    val disp = o.optString("display_name", q)
                    val shortName = disp.substringBefore(",").trim().ifBlank { q }
                    val dist = FloatArray(1)
                    Location.distanceBetween(liveLat, liveLon, pLat, pLon, dist)
                    val distKm = dist[0] / 1000.0
                    out.put(JSONObject().apply {
                        put("name", shortName)
                        put("sub", disp)
                        put("lat", pLat)
                        put("lon", pLon)
                        put("dist", String.format(Locale.US, "%.1f km", distKm))
                    })
                }
            }
        } catch (_: Throwable) {}
        return out.toString()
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
                waypoints.clear()
                waypoints.add(dest)
                syncWaypointsJson()
                fetchAndStoreRoute(startCoords.first, startCoords.second, dest.first, dest.second, dest.third, autoStart = false)
            } catch (_: Throwable) {}
        }.start()
    }

    fun routeToCoordinates(lat: Double, lon: Double, label: String, autoStart: Boolean = false) {
        selectedPinLat = lat
        selectedPinLon = lon
        selectedPinLabel = label
        waypoints.clear()
        waypoints.add(Triple(lat, lon, label))
        syncWaypointsJson()
        Thread {
            try {
                fetchAndStoreRoute(liveLat, liveLon, lat, lon, label, autoStart = autoStart)
            } catch (_: Throwable) {}
        }.start()
    }

    fun addWaypointAndRoute(lat: Double, lon: Double, label: String) {
        waypoints.add(Triple(lat, lon, label))
        syncWaypointsJson()
        val dest = waypoints.last()
        Thread {
            try {
                fetchAndStoreRoute(liveLat, liveLon, dest.first, dest.second, dest.third, autoStart = isRouteActive)
            } catch (_: Throwable) {}
        }.start()
    }

    fun skipNextWaypoint() {
        if (waypoints.size > 1) {
            waypoints.removeAt(0)
            syncWaypointsJson()
            val next = waypoints.first()
            routeToCoordinates(next.first, next.second, next.third, autoStart = isRouteActive)
        } else {
            stopBuiltInNavigation(clearRoute = true)
        }
    }

    fun findNearestPetrolPump(autoStart: Boolean = false) {
        findNearestPoi("petrol pump", "Petrol Pump", autoStart)
    }

    fun findNearestAtm(autoStart: Boolean = false) {
        findNearestPoi("atm", "ATM", autoStart)
    }

    private fun findNearestPoi(query: String, fallbackLabel: String, autoStart: Boolean) {
        Thread {
            try {
                val raw = searchSuggestionsNative(query)
                val arr = JSONArray(raw)
                if (arr.length() > 0) {
                    val best = arr.getJSONObject(0)
                    val pLat = best.optDouble("lat", Double.NaN)
                    val pLon = best.optDouble("lon", Double.NaN)
                    val name = best.optString("name", fallbackLabel)
                    if (!pLat.isNaN() && !pLon.isNaN()) {
                        routeToCoordinates(pLat, pLon, name, autoStart = autoStart)
                    }
                }
            } catch (_: Throwable) {}
        }.start()
    }

    fun startActiveNavigation() {
        activeJourneyMeters = 0.0
        activeJourneySeconds = 0L
        activeJourneyMaxSpeedKmh = liveSpeedKmh
        isRouteActive = true
        isRoutePreview = false
        navStatusText = "Navigating"
        pushHudTelemetry()
    }

    fun stopBuiltInNavigation(clearRoute: Boolean) {
        isRouteActive = false
        isRoutePreview = false
        navStatusText = "Ready to Ride"
        if (clearRoute) {
            waypoints.clear()
            syncWaypointsJson()
            activeRoutePolylineJson = "[]"
            stepsListJson = "[]"
            routeSummaryTitle = ""
            etaSummary = ""
            nextTurnBanner = "200 m • Follow Route"
        }
        pushHudTelemetry()
    }

    private fun syncWaypointsJson() {
        val arr = JSONArray()
        for (wp in waypoints) {
            arr.put(JSONObject().apply {
                put("lat", wp.first)
                put("lon", wp.second)
                put("label", wp.third)
            })
        }
        waypointsListJson = arr.toString()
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
                val dir = maneuver?.optString("modifier", "Continue")
                    ?.replace("-", " ")
                    ?.replaceFirstChar { it.uppercase() } ?: "Continue"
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
        val secondStep = if (stepsArr.length() > 1) stepsArr.getJSONObject(1) else null
        lastStepDir = firstStep?.optString("dir", "STRAIGHT") ?: "STRAIGHT"
        lastStepDist = firstStep?.optString("dist", distText) ?: distText
        lastStepRoad = firstStep?.optString("road", destLabel) ?: destLabel
        lastStepThen = if (secondStep != null) "Then ${secondStep.optString("dist", "")} ${secondStep.optString("dir", "")}".trim() else ""

        val firstTurn = "$lastStepDist • $lastStepRoad"

        activeRoutePolylineJson = latLonList.toString()
        stepsListJson = stepsArr.toString()
        routeSummaryTitle = destLabel
        etaSummary = etaText
        nextTurnBanner = firstTurn
        isRoutePreview = !autoStart
        isRouteActive = autoStart
        navStatusText = if (autoStart) "Navigating" else "Route Ready"

        pushHudTelemetry()
    }

    @SuppressLint("MissingPermission")
    private fun startLocationUpdates() {
        val hasFine = ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED
        val hasCoarse = ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED
        if (!hasFine && !hasCoarse) return

        try {
            val lm = getSystemService(Context.LOCATION_SERVICE) as? LocationManager ?: return
            locationManager = lm
            for (provider in listOf(LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER, LocationManager.PASSIVE_PROVIDER)) {
                val last = lm.getLastKnownLocation(provider)
                if (last != null && last.latitude != 0.0 && last.longitude != 0.0) {
                    liveLat = last.latitude
                    liveLon = last.longitude
                    hasRealGps = true
                    if (last.hasAccuracy()) liveAccuracyMeters = last.accuracy.toInt()
                    if (last.hasAltitude()) {
                        liveAltMeters = last.altitude.toInt()
                        lastAltitudeMeters = last.altitude
                    }
                    lastLocation = last
                    break
                }
            }
            if (hasFine && lm.isProviderEnabled(LocationManager.GPS_PROVIDER)) {
                lm.requestLocationUpdates(LocationManager.GPS_PROVIDER, 1500L, 1f, locationListener, Looper.getMainLooper())
            }
            if (lm.isProviderEnabled(LocationManager.NETWORK_PROVIDER)) {
                lm.requestLocationUpdates(LocationManager.NETWORK_PROVIDER, 2500L, 3f, locationListener, Looper.getMainLooper())
            }
        } catch (_: Throwable) {}
    }

    @SuppressLint("MissingPermission")
    fun startBleScan(clearOld: Boolean = true) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.BLUETOOTH_SCAN) != PackageManager.PERMISSION_GRANTED) {
                statusText = "BT Scan Permission Needed"
                return
            }
        }
        val btManager = getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager
        val adapter = btManager?.adapter
        if (adapter == null || !adapter.isEnabled) {
            statusText = "Bluetooth Off"
            return
        }
        val scanner = adapter.bluetoothLeScanner
        if (scanner == null) {
            statusText = "BLE Scanner Unavailable"
            return
        }

        if (clearOld) discoveredDevices.clear()
        bleScanner = scanner
        isScanning = true
        statusText = "Scanning..."

        try {
            scanner.startScan(scanCallback)
        } catch (_: Throwable) {
            isScanning = false
            statusText = "Scan Failed"
        }

        handler.postDelayed({
            stopBleScan(clearOld = false)
            if (connectedDeviceAddress.isBlank()) {
                statusText = if (discoveredDevices.isEmpty()) "No BLE Devices" else "Found ${discoveredDevices.size}"
            }
        }, 8000L)
    }

    @SuppressLint("MissingPermission")
    fun stopBleScan(clearOld: Boolean) {
        if (clearOld) discoveredDevices.clear()
        if (!isScanning) return
        try {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S ||
                ContextCompat.checkSelfPermission(this, Manifest.permission.BLUETOOTH_SCAN) == PackageManager.PERMISSION_GRANTED
            ) {
                bleScanner?.stopScan(scanCallback)
            }
        } catch (_: Throwable) {}
        isScanning = false
    }

    private val scanCallback = object : ScanCallback() {
        @SuppressLint("MissingPermission")
        override fun onScanResult(callbackType: Int, result: ScanResult?) {
            val dev = result?.device ?: return
            val addr = dev.address ?: return
            val name = try {
                dev.name?.takeIf { it.isNotBlank() } ?: (result.scanRecord?.deviceName ?: "MotoNav-Bridge")
            } catch (_: Throwable) {
                "MotoNav-Bridge"
            }
            val isMotoNav = name.contains("MotoNav", true) || name.contains("HUD", true) || name.contains("ESP32", true)
            discoveredDevices[addr] = JSONObject().apply {
                put("name", name)
                put("address", addr)
                put("rssi", result.rssi)
                put("isMotoNav", isMotoNav)
            }
            if ((savedBleAddress.equals(addr, true) || name.equals("MotoNav-Bridge", true)) && connectedDeviceAddress.isBlank()) {
                connectToDeviceAddress(addr)
            }
        }
    }

    @SuppressLint("MissingPermission")
    fun connectToDeviceAddress(address: String) {
        if (address.isBlank()) return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.BLUETOOTH_CONNECT) != PackageManager.PERMISSION_GRANTED) {
                statusText = "BT Connect Permission Needed"
                return
            }
        }
        val btManager = getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager
        val device: BluetoothDevice? = try {
            btManager?.adapter?.getRemoteDevice(address)
        } catch (_: Throwable) {
            null
        }
        if (device == null) {
            statusText = "Invalid BLE Address"
            return
        }

        stopBleScan(clearOld = false)
        savedBleAddress = address
        getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).edit()
            .putString("savedBleAddr", address)
            .apply()

        statusText = "Connecting to MotoNav-Bridge..."
        try {
            bluetoothGatt?.close()
            bluetoothGatt = device.connectGatt(this, false, gattCallback, BluetoothDevice.TRANSPORT_LE)
        } catch (_: Throwable) {
            statusText = "Connect Error"
        }
    }

    @SuppressLint("MissingPermission")
    fun disconnectBleDevice() {
        try {
            bluetoothGatt?.disconnect()
            bluetoothGatt?.close()
        } catch (_: Throwable) {}
        bluetoothGatt = null
        rxCharacteristic = null
        connectedDeviceAddress = ""
        statusText = "Disconnected"
        pushHudTelemetry()
    }

    fun forgetSavedBleDevice() {
        savedBleAddress = ""
        getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).edit()
            .remove("savedBleAddr")
            .apply()
        disconnectBleDevice()
    }

    private fun handleEsp32Command(cmdJson: String) {
        lastEspCmd = cmdJson
        try {
            val obj = JSONObject(cmdJson)
            val cmd = obj.optString("cmd", "")
            handler.post {
                when (cmd) {
                    "go_home" -> {
                        val sp = getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                        val raw = sp.getString("place_Home", "") ?: ""
                        if (raw.isNotEmpty()) {
                            val homeObj = JSONObject(raw)
                            routeToCoordinates(homeObj.optDouble("lat"), homeObj.optDouble("lon"), "Home", autoStart = true)
                        }
                    }
                    "find_fuel" -> findNearestPetrolPump(autoStart = true)
                    "find_atm" -> findNearestAtm(autoStart = true)
                    "skip_stop" -> skipNextWaypoint()
                    "reset_chain" -> { chainDoneKm = 0.0; saveServiceConfig(chainIntervalKm, 0.0, oilIntervalKm, oilDoneKm, filterIntervalKm, filterDoneKm) }
                    "reset_oil" -> { oilDoneKm = 0.0; saveServiceConfig(chainIntervalKm, chainDoneKm, oilIntervalKm, 0.0, filterIntervalKm, filterDoneKm) }
                    "reset_filter" -> { filterDoneKm = 0.0; saveServiceConfig(chainIntervalKm, chainDoneKm, oilIntervalKm, oilDoneKm, filterIntervalKm, 0.0) }
                    "toggle_bt" -> {
                        if (connectedDeviceAddress.isNotBlank()) disconnectBleDevice()
                        else if (savedBleAddress.isNotBlank()) connectToDeviceAddress(savedBleAddress)
                        else startBleScan(clearOld = true)
                    }
                }
            }
        } catch (_: Throwable) {}
    }

    private val gattCallback = object : BluetoothGattCallback() {
        @SuppressLint("MissingPermission")
        override fun onConnectionStateChange(gatt: BluetoothGatt, status: Int, newState: Int) {
            if (newState == BluetoothProfile.STATE_CONNECTED) {
                connectedDeviceAddress = gatt.device?.address ?: savedBleAddress
                statusText = "Connected (Negotiating MTU...)"
                try {
                    if (!gatt.requestMtu(512)) gatt.discoverServices()
                } catch (_: Throwable) {
                    try { gatt.discoverServices() } catch (_: Throwable) {}
                }
            } else if (newState == BluetoothProfile.STATE_DISCONNECTED) {
                connectedDeviceAddress = ""
                rxCharacteristic = null
                statusText = "Disconnected"
                try { gatt.close() } catch (_: Throwable) {}
                bluetoothGatt = null
            }
        }

        @SuppressLint("MissingPermission")
        override fun onMtuChanged(gatt: BluetoothGatt, mtu: Int, status: Int) {
            statusText = "Connected (MTU $mtu)"
            try { gatt.discoverServices() } catch (_: Throwable) {}
        }

        @SuppressLint("MissingPermission")
        override fun onServicesDiscovered(gatt: BluetoothGatt, status: Int) {
            if (status == BluetoothGatt.GATT_SUCCESS) {
                val svc = gatt.getService(MOTONAV_SERVICE_UUID)
                rxCharacteristic = svc?.getCharacteristic(MOTONAV_RX_UUID)
                val txChar = svc?.getCharacteristic(MOTONAV_TX_UUID)

                if (txChar != null) {
                    gatt.setCharacteristicNotification(txChar, true)
                    txChar.getDescriptor(CCCD_UUID)?.let { desc ->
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

                statusText = if (rxCharacteristic != null) "HUD Linked (MotoNav-Bridge)" else "Connected (RX Char Missing)"
                pushCfgPacket()
                pushHudTelemetry()
            }
        }

        @Deprecated("Deprecated in Android")
        override fun onCharacteristicChanged(gatt: BluetoothGatt, characteristic: BluetoothGattCharacteristic) {
            val raw = String(characteristic.value ?: return, Charsets.UTF_8)
            txBuffer.append(raw)
            val nl = txBuffer.indexOf("\n")
            if (nl >= 0) {
                val line = txBuffer.substring(0, nl).trim()
                txBuffer.delete(0, nl + 1)
                if (line.isNotEmpty()) handleEsp32Command(line)
            } else if (raw.trim().startsWith("{") && raw.trim().endsWith("}")) {
                txBuffer.clear()
                handleEsp32Command(raw.trim())
            }
        }
    }

    @SuppressLint("MissingPermission")
    private fun writeJsonToEsp32(jsonStr: String) {
        lastSentJson = jsonStr
        val gatt = bluetoothGatt ?: return
        val ch = rxCharacteristic ?: return
        if (connectedDeviceAddress.isBlank()) return

        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
                ContextCompat.checkSelfPermission(this, Manifest.permission.BLUETOOTH_CONNECT) != PackageManager.PERMISSION_GRANTED
            ) {
                statusText = "BT Connect Permission Needed"
                return
            }

            val payload = jsonStr.toByteArray(Charsets.UTF_8)
            val writeType = if ((ch.properties and BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE) != 0) {
                BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE
            } else {
                BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT
            }

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                gatt.writeCharacteristic(ch, payload, writeType)
            } else {
                ch.writeType = writeType
                @Suppress("DEPRECATION")
                ch.value = payload
                @Suppress("DEPRECATION")
                gatt.writeCharacteristic(ch)
            }
        } catch (t: Throwable) {
            statusText = "BLE Write Err: ${t.message}"
        }
    }

    fun pushCfgPacket() {
        val cRem = (chainIntervalKm - chainDoneKm).toInt().coerceAtLeast(0)
        val oRem = (oilIntervalKm - oilDoneKm).toInt().coerceAtLeast(0)
        val fRem = (filterIntervalKm - filterDoneKm).toInt().coerceAtLeast(0)
        val cfgPkt = JSONObject().apply {
            put("type", "cfg")
            put("skin", clusterSkinIdx)
            put("c24", clock24h)
            put("wx", weatherSummary)
            put("cRem", cRem)
            put("cInt", chainIntervalKm)
            put("oRem", oRem)
            put("oInt", oilIntervalKm)
            put("fRem", fRem)
            put("fInt", filterIntervalKm)
        }.toString()
        writeJsonToEsp32(cfgPkt)
    }

    @SuppressLint("MissingPermission")
    fun pushHudTelemetry() {
        val nowStr = SimpleDateFormat(if (clock24h) "HH:mm" else "hh:mm a", Locale.US).format(Date())
        if (isRouteActive) {
            val navPkt = JSONObject().apply {
                put("type", "nav")
                put("active", true)
                put("maneuver", lastStepDir)
                put("distance", lastStepDist)
                put("road", lastStepRoad)
                put("then", lastStepThen)
                put("eta", etaSummary)
                put("speed", "$liveSpeedKmh km/h")
                put("time", nowStr)
                put("overspeed", liveSpeedKmh > speedLimitKmh)
                put("night", isNightActive())
                put("alt", liveAltMeters)
                put("lat", liveLat)
                put("lon", liveLon)
                put("bearing", liveBearing.toInt())
                put("destBearing", liveBearing.toInt())
                put("progress", 0)
            }.toString()
            writeJsonToEsp32(navPkt)
        } else {
            val statusPkt = JSONObject().apply {
                put("type", "status")
                put("battery", phoneBatteryPct)
                put("night", isNightActive())
                put("alt", liveAltMeters)
                put("media", mediaTitle)
                put("time", nowStr)
                put("lat", liveLat)
                put("lon", liveLon)
            }.toString()
            writeJsonToEsp32(statusPkt)
        }
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val mgr = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            val channel = NotificationChannel(
                CHANNEL_ID,
                "MotoNav Navigation & HUD Bridge",
                NotificationManager.IMPORTANCE_LOW
            )
            mgr.createNotificationChannel(channel)
        }
    }

    private fun buildForegroundNotification(): Notification {
        val openIntent = Intent(this, MainActivity::class.java)
        val flags = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        } else {
            PendingIntent.FLAG_UPDATE_CURRENT
        }
        val pi = PendingIntent.getActivity(this, 0, openIntent, flags)
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle("MotoNav Bridge Active")
            .setContentText(if (isRouteActive) "Navigating: $routeSummaryTitle" else "GPS & HUD bridge running")
            .setSmallIcon(android.R.drawable.ic_menu_mylocation)
            .setContentIntent(pi)
            .setOngoing(true)
            .build()
    }
}