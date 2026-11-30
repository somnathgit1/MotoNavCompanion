package com.motonav.bridge

import android.annotation.SuppressLint
import android.app.Notification
import android.bluetooth.*
import android.bluetooth.le.*
import android.content.*
import android.location.*
import android.net.Uri
import android.os.*
import android.provider.ContactsContract
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import android.speech.tts.TextToSpeech
import android.telecom.TelecomManager
import android.telephony.TelephonyManager
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.text.SimpleDateFormat
import java.util.*
import java.util.concurrent.Executors
import kotlin.math.*

@SuppressLint("MissingPermission")
class MotoNavBridgeService : NotificationListenerService(), LocationListener {

    companion object {
        // Optional: Paste your Google Routes API key here for TWO_WHEELER routing, or leave as-is for free OSRM routing
        const val GOOGLE_ROUTES_API_KEY = "PASTE_YOUR_AIzaSy_KEY_HERE"

        val SERVICE_UUID: UUID = UUID.fromString("7b6a0001-7a5d-4f2a-9b1d-2f4a6c8e0001")
        val RX_UUID: UUID      = UUID.fromString("7b6a0002-7a5d-4f2a-9b1d-2f4a6c8e0001")
        val TX_UUID: UUID      = UUID.fromString("7b6a0003-7a5d-4f2a-9b1d-2f4a6c8e0001")
        val CCCD_UUID: UUID    = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb")

        var statusText: String = "Scanning..."
        var navStatusText: String = "Ready — Search or Tap Map"
        var lastSentJson: String = "None"
        var instance: MotoNavBridgeService? = null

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

        var voiceEnabled: Boolean = true
        var isRouteActive: Boolean = false
        var isRoutePreview: Boolean = false
        var activeRoutePolylineJson: String = "[]"
        var stepsListJson: String = "[]"
        var nextTurnBanner: String = ""
        var etaSummary: String = ""
        var routeSummaryTitle: String = ""
    }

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
    private var prevLat = 0.0
    private var prevLon = 0.0

    private var destLat = 0.0
    private var destLon = 0.0
    private var destLabel = ""
    private var routeCoords = mutableListOf<Pair<Double, Double>>()
    private var routeSteps = mutableListOf<NavStep>()
    private var totalDurationSec = 0.0
    private var totalRouteMeters = 1.0

    private var isRerouting = false
    private var lastRerouteTimestampMs = 0L

    private var lastGeoStreamLat = 0.0
    private var lastGeoStreamLon = 0.0
    private var isFetchingRoads = false
    private val netExecutor = Executors.newSingleThreadExecutor()

    private var tts: TextToSpeech? = null
    private var ttsReady = false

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
                    val callerName = resolveContactName(rawNum)
                    speakText("Incoming call from $callerName")
                    sendJson(JSONObject().apply {
                        put("type", "call")
                        put("ringing", true)
                        put("caller", callerName)
                    })
                }
                TelephonyManager.EXTRA_STATE_OFFHOOK,
                TelephonyManager.EXTRA_STATE_IDLE -> {
                    sendJson(JSONObject().apply {
                        put("type", "call")
                        put("ringing", false)
                    })
                }
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        instance = this
        tts = TextToSpeech(this) { status ->
            if (status == TextToSpeech.SUCCESS) {
                tts?.language = Locale.UK
                ttsReady = true
            }
        }
        registerReceiver(callReceiver, IntentFilter(TelephonyManager.ACTION_PHONE_STATE_CHANGED))
        startGpsTracking()
        startBleScan()
        startHeartbeatLoop()
    }

    override fun onDestroy() {
        instance = null
        try { unregisterReceiver(callReceiver) } catch (_: Exception) {}
        tts?.shutdown()
        bluetoothGatt?.close()
        super.onDestroy()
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
    }

    fun startActiveNavigation() {
        if (routeCoords.isEmpty()) return
        isRoutePreview = false
        isRouteActive = true
        lastGeoStreamLat = 0.0
        lastGeoStreamLon = 0.0
        lastRerouteTimestampMs = SystemClock.elapsedRealtime()
        speakText("Navigation started to $destLabel")
        updateBuiltInRouteProgress()
    }

    fun stopBuiltInNavigation() {
        isRouteActive = false
        isRoutePreview = false
        isRerouting = false
        routeCoords.clear()
        routeSteps.clear()
        activeRoutePolylineJson = "[]"
        stepsListJson = "[]"
        nextTurnBanner = ""
        etaSummary = ""
        routeSummaryTitle = ""
        navStatusText = "Ready — Search or Tap Map"
        sendJson(JSONObject().apply {
            put("type", "nav")
            put("active", false)
        })
    }

    private fun handleRemoteCallAction(cmd: String) {
        try {
            val tm = getSystemService(Context.TELECOM_SERVICE) as TelecomManager
            if (cmd.contains("answer")) {
                @Suppress("DEPRECATION")
                tm.acceptRingingCall()
            } else if (cmd.contains("decline")) {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                    @Suppress("DEPRECATION")
                    tm.endCall()
                }
            }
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
            for (p in listOf(LocationManager.GPS_PROVIDER, LocationManager.PASSIVE_PROVIDER, LocationManager.NETWORK_PROVIDER)) {
                if (lm.allProviders.contains(p)) {
                    lm.requestLocationUpdates(p, 800L, 0.5f, this)
                }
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

    override fun onLocationChanged(location: Location) {
        val prevLoc = Location("").apply { latitude = prevLat; longitude = prevLon }
        val movedMeters = if (hasRealGps) prevLoc.distanceTo(location) else 0f

        if (movedMeters in 1.5f..500f) {
            tripDistanceMeters += movedMeters
            liveBearing = (prevLoc.bearingTo(location) + 360f) % 360f
            prevLat = location.latitude
            prevLon = location.longitude
        } else if (location.hasBearing() && location.bearing != 0f) {
            liveBearing = location.bearing
        }

        liveLat = location.latitude
        liveLon = location.longitude
        liveAltMeters = if (location.hasAltitude()) location.altitude.roundToInt() else 0
        liveAccuracyMeters = if (location.hasAccuracy()) location.accuracy.roundToInt() else 0
        hasRealGps = true
        liveSpeedKmh = if (location.hasSpeed()) (location.speed * 3.6f).toInt() else 0
        if (liveSpeedKmh > maxSpeedKmh) maxSpeedKmh = liveSpeedKmh

        if (isRouteActive) {
            updateBuiltInRouteProgress()
        }
    }

    fun routeToCoordinates(targetLat: Double, targetLon: Double, label: String) {
        navStatusText = "Calculating route..."
        netExecutor.execute {
            computeRouteWithGoogleOrFallback(liveLat, liveLon, targetLat, targetLon, "My Location", label, autoResumeActive = false)
        }
    }

    fun planFromToRoute(fromQuery: String, toQuery: String) {
        if (toQuery.isBlank()) {
            navStatusText = "Enter destination (To)"
            return
        }
        navStatusText = "Finding places..."
        netExecutor.execute {
            try {
                var startLat = liveLat
                var startLon = liveLon
                var startName = "My Location"

                val cleanFrom = fromQuery.trim()
                if (cleanFrom.isNotEmpty() && !cleanFrom.equals("My Location", ignoreCase = true) && !cleanFrom.equals("Current Location", ignoreCase = true)) {
                    val fromPlace = geocodePlace(cleanFrom)
                    if (fromPlace == null) {
                        navStatusText = "Start place not found"
                        return@execute
                    }
                    startLat = fromPlace.first
                    startLon = fromPlace.second
                    startName = fromPlace.third
                }

                val toPlace = geocodePlace(toQuery.trim())
                if (toPlace == null) {
                    navStatusText = "Destination not found"
                    return@execute
                }

                computeRouteWithGoogleOrFallback(startLat, startLon, toPlace.first, toPlace.second, startName, toPlace.third, autoResumeActive = false)
            } catch (e: Exception) {
                navStatusText = "Search error: ${e.message?.take(22)}"
            }
        }
    }

    private fun triggerAutoReroute() {
        if (isRerouting || destLat == 0.0 || destLon == 0.0) return
        val now = SystemClock.elapsedRealtime()
        if (now - lastRerouteTimestampMs < 12000L) return

        isRerouting = true
        lastRerouteTimestampMs = now
        nextTurnBanner = "Rerouting..."
        navStatusText = "Recalculating route..."
        speakText("Recalculating route")

        val snapLat = liveLat
        val snapLon = liveLon
        val targetLabel = destLabel.ifEmpty { "Destination" }

        netExecutor.execute {
            try {
                computeRouteWithGoogleOrFallback(snapLat, snapLon, destLat, destLon, "Current Location", targetLabel, autoResumeActive = true)
            } finally {
                isRerouting = false
            }
        }
    }

    private fun geocodePlace(query: String): Triple<Double, Double, String>? {
        val encoded = URLEncoder.encode(query, "UTF-8")
        try {
            val photonUrl = URL("https://photon.komoot.io/api/?limit=1&lat=$liveLat&lon=$liveLon&q=$encoded")
            val conn = (photonUrl.openConnection() as HttpURLConnection).apply {
                setRequestProperty("User-Agent", "MotoNavCompanion/2.7 (Android)")
                connectTimeout = 6000
                readTimeout = 6000
            }
            if (conn.responseCode == 200) {
                val features = JSONObject(conn.inputStream.bufferedReader().readText()).optJSONArray("features")
                if (features != null && features.length() > 0) {
                    val feat = features.getJSONObject(0)
                    val coords = feat.getJSONObject("geometry").getJSONArray("coordinates")
                    val props = feat.optJSONObject("properties")
                    val name = props?.optString("name", "")?.ifEmpty { props.optString("street", query) } ?: query
                    return Triple(coords.getDouble(1), coords.getDouble(0), name)
                }
            }
        } catch (_: Exception) {}

        try {
            val nomUrl = URL("https://nominatim.openstreetmap.org/search?format=json&limit=1&q=$encoded")
            val conn = (nomUrl.openConnection() as HttpURLConnection).apply {
                setRequestProperty("User-Agent", "MotoNavCompanion/2.7 (Android)")
                connectTimeout = 6000
                readTimeout = 6000
            }
            if (conn.responseCode == 200) {
                val arr = JSONArray(conn.inputStream.bufferedReader().readText())
                if (arr.length() > 0) {
                    val obj = arr.getJSONObject(0)
                    val name = obj.optString("display_name", query).substringBefore(",")
                    return Triple(obj.getDouble("lat"), obj.getDouble("lon"), name)
                }
            }
        } catch (_: Exception) {}

        return null
    }

    private fun computeRouteWithGoogleOrFallback(
        sLat: Double,
        sLon: Double,
        tLat: Double,
        tLon: Double,
        fromLabel: String,
        toLabel: String,
        autoResumeActive: Boolean
    ) {
        if (GOOGLE_ROUTES_API_KEY.startsWith("AIza")) {
            if (fetchGoogleTwoWheelerRoute(sLat, sLon, tLat, tLon, fromLabel, toLabel, autoResumeActive)) {
                return
            }
        }
        fetchOsrmFallbackRoute(sLat, sLon, tLat, tLon, fromLabel, toLabel, autoResumeActive)
    }

    private fun fetchGoogleTwoWheelerRoute(
        sLat: Double,
        sLon: Double,
        tLat: Double,
        tLon: Double,
        fromLabel: String,
        toLabel: String,
        autoResumeActive: Boolean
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
            val durStr = route0.optString("duration", "60s").removeSuffix("s")
            totalDurationSec = durStr.toDoubleOrNull() ?: 60.0
            totalRouteMeters = max(1.0, distMeters)

            val encodedPoly = route0.getJSONObject("polyline").getString("encodedPolyline")
            val parsedCoords = decodeGooglePolyline(encodedPoly)
            val leafletPoly = JSONArray()
            for (pt in parsedCoords) {
                leafletPoly.put(JSONArray().put(pt.first).put(pt.second))
            }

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

            destLat = tLat
            destLon = tLon
            destLabel = toLabel
            routeCoords = parsedCoords
            routeSteps = parsedSteps
            activeRoutePolylineJson = leafletPoly.toString()
            stepsListJson = stepsUiArr.toString()
            lastGeoStreamLat = 0.0
            lastGeoStreamLon = 0.0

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
            val dlat = if ((result and 1) != 0) (result shr 1).inv() else (result shr 1)
            lat += dlat

            shift = 0
            result = 0
            do {
                b = encoded[index++].code - 63
                result = result or ((b and 0x1f) shl shift)
                shift += 5
            } while (b >= 0x20 && index < len)
            val dlng = if ((result and 1) != 0) (result shr 1).inv() else (result shr 1)
            lng += dlng

            poly.add(Pair(lat / 1E5, lng / 1E5))
        }
        return poly
    }

    private fun fetchOsrmFallbackRoute(
        sLat: Double,
        sLon: Double,
        tLat: Double,
        tLon: Double,
        fromLabel: String,
        toLabel: String,
        autoResumeActive: Boolean
    ) {
        val urlsToTry = listOf(
            "https://routing.openstreetmap.de/routed-car/route/v1/driving/$sLon,$sLat;$tLon,$tLat?overview=full&steps=true&geometries=geojson",
            "https://router.project-osrm.org/route/v1/driving/$sLon,$sLat;$tLon,$tLat?overview=full&steps=true&geometries=geojson"
        )

        var osrmJson: JSONObject? = null
        var lastErr = "Network error"

        for (endpoint in urlsToTry) {
            try {
                val conn = (URL(endpoint).openConnection() as HttpURLConnection).apply {
                    setRequestProperty("User-Agent", "MotoNavCompanion/2.7 (Android)")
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
            if (legs != null && legs.length() > 0) {
                val stepsArr = legs.getJSONObject(0).optJSONArray("steps") ?: JSONArray()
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

            destLat = tLat
            destLon = tLon
            destLabel = toLabel
            routeCoords = parsedCoords
            routeSteps = parsedSteps
            activeRoutePolylineJson = leafletPoly.toString()
            stepsListJson = stepsUiArr.toString()
            lastGeoStreamLat = 0.0
            lastGeoStreamLon = 0.0

            val kmStr = String.format(Locale.US, "%.1f", totalDistM / 1000.0)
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
                navStatusText = "Route Ready • $etaSummary"
            }
        } catch (_: Exception) {
            navStatusText = "Parse error"
        }
    }

    private fun haversineMeters(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Double {
        val r = 6371000.0
        val dLat = Math.toRadians(lat2 - lat1)
        val dLon = Math.toRadians(lon2 - lon1)
        val a = sin(dLat / 2).pow(2) + cos(Math.toRadians(lat1)) * cos(Math.toRadians(lat2)) * sin(dLon / 2).pow(2)
        return 2 * r * asin(sqrt(a))
    }

    private fun updateBuiltInRouteProgress() {
        if (!isRouteActive || routeCoords.isEmpty()) return

        var closestIdx = 0
        var minDist = Double.MAX_VALUE
        for (i in routeCoords.indices) {
            val d = haversineMeters(liveLat, liveLon, routeCoords[i].first, routeCoords[i].second)
            if (d < minDist) {
                minDist = d
                closestIdx = i
            }
        }

        // Off-route detection: if >35m away from the active polyline with valid GPS accuracy, recalculate automatically
        if (hasRealGps && minDist > 35.0 && (liveAccuracyMeters in 1..40)) {
            triggerAutoReroute()
            return
        }

        var nextStep: NavStep? = null
        var distToTurn = 0.0
        for (st in routeSteps) {
            val d = haversineMeters(liveLat, liveLon, st.lat, st.lon)
            if (d > 15.0) {
                nextStep = st
                distToTurn = d
                break
            }
        }

        if (nextStep != null) {
            if (distToTurn <= 250.0 && !nextStep.spokenAt250m) {
                nextStep.spokenAt250m = true
                speakText("In ${distToTurn.roundToInt()} meters, ${nextStep.roadName}")
            } else if (distToTurn <= 60.0 && !nextStep.spokenAt60m) {
                nextStep.spokenAt60m = true
                speakText(nextStep.roadName)
            }
        }

        val remMeters = haversineMeters(liveLat, liveLon, destLat, destLon)
        val rawPct = (((totalRouteMeters - remMeters) / totalRouteMeters) * 100.0).roundToInt()
        val progressPct = max(0, min(100, rawPct))

        val curLoc = Location("").apply { latitude = liveLat; longitude = liveLon }
        val dstLoc = Location("").apply { latitude = destLat; longitude = destLon }
        val destBearing = ((curLoc.bearingTo(dstLoc) + 360f) % 360f).toInt()

        val distFormatted = if (distToTurn >= 1000.0) String.format(Locale.US, "%.1f km", distToTurn / 1000.0) else "${distToTurn.roundToInt()} m"
        val remKm = String.format(Locale.US, "%.1f", remMeters / 1000.0)
        val etaMins = max(1, (totalDurationSec / 60.0).roundToInt())
        val roadTitle = (nextStep?.roadName ?: destLabel).take(26)

        nextTurnBanner = "$distFormatted • $roadTitle"
        etaSummary = "$etaMins min • $remKm km"

        sendJson(JSONObject().apply {
            put("type", "nav")
            put("active", true)
            put("maneuver", nextStep?.instruction ?: "STRAIGHT")
            put("distance", distFormatted)
            put("road", roadTitle)
            put("eta", etaSummary)
            put("speed", "$liveSpeedKmh km/h")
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
                    setRequestProperty("User-Agent", "MotoNavCompanion/2.7")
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
                if (liveSpeedKmh > 2) movingTimeSeconds += 3L
                if (isRouteActive && hasRealGps) updateBuiltInRouteProgress()
                val bm = getSystemService(Context.BATTERY_SERVICE) as BatteryManager
                phoneBatteryPct = bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)
                val timeStr = SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date())
                sendJson(JSONObject().apply {
                    put("type", "status")
                    put("battery", phoneBatteryPct)
                    put("time", timeStr)
                    if (hasRealGps) {
                        put("lat", String.format(Locale.US, "%.6f", liveLat).toDouble())
                        put("lon", String.format(Locale.US, "%.6f", liveLon).toDouble())
                    }
                })
                handler.postDelayed(this, 3000L)
            }
        }, 2000L)
    }

    fun startBleScan() {
        if (isScanning || rxCharacteristic != null) return
        val adapter = (getSystemService(Context.BLUETOOTH_SERVICE) as BluetoothManager).adapter ?: return
        val scanner = adapter.bluetoothLeScanner ?: return
        val filter = ScanFilter.Builder().setServiceUuid(ParcelUuid(SERVICE_UUID)).build()
        val settings = ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY).build()
        isScanning = true
        statusText = "Scanning..."
        scanner.startScan(listOf(filter), settings, scanCallback)
    }

    private val scanCallback = object : ScanCallback() {
        override fun onScanResult(callbackType: Int, result: ScanResult) {
            if (!isScanning) return
            isScanning = false
            val adapter = (getSystemService(Context.BLUETOOTH_SERVICE) as BluetoothManager).adapter
            adapter?.bluetoothLeScanner?.stopScan(this)
            statusText = "Connecting..."
            bluetoothGatt = result.device.connectGatt(this@MotoNavBridgeService, false, gattCallback)
        }
    }

    private val gattCallback = object : BluetoothGattCallback() {
        override fun onConnectionStateChange(gatt: BluetoothGatt, status: Int, newState: Int) {
            if (newState == BluetoothProfile.STATE_CONNECTED) {
                gatt.requestMtu(512)
            } else if (newState == BluetoothProfile.STATE_DISCONNECTED) {
                rxCharacteristic = null
                isWriting = false
                statusText = "Disconnected"
                handler.postDelayed({ startBleScan() }, 2000L)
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
            statusText = if (rxCharacteristic != null) "BLE Live" else "UUID Error"
        }

        @Deprecated("Deprecated in Java")
        override fun onCharacteristicChanged(gatt: BluetoothGatt, c: BluetoothGattCharacteristic) {
            @Suppress("DEPRECATION")
            val cmd = c.value?.toString(Charsets.UTF_8) ?: return
            handleRemoteCallAction(cmd)
        }

        override fun onCharacteristicChanged(gatt: BluetoothGatt, c: BluetoothGattCharacteristic, value: ByteArray) {
            handleRemoteCallAction(value.toString(Charsets.UTF_8))
        }

        override fun onCharacteristicWrite(gatt: BluetoothGatt, c: BluetoothGattCharacteristic, status: Int) {
        }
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