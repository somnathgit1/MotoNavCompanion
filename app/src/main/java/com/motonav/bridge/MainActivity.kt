package com.motonav.bridge

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.util.LruCache
import android.view.Gravity
import android.view.MotionEvent
import android.view.VelocityTracker
import android.view.View
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.OverScroller
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import com.mappls.sdk.maps.MapView
import com.mappls.sdk.maps.MapplsMap
import com.mappls.sdk.maps.OnMapReadyCallback
import com.mappls.sdk.maps.Style
import com.mappls.sdk.maps.annotations.Marker
import com.mappls.sdk.maps.annotations.MarkerOptions
import com.mappls.sdk.maps.annotations.Polyline
import com.mappls.sdk.maps.annotations.PolylineOptions
import com.mappls.sdk.maps.camera.CameraPosition
import com.mappls.sdk.maps.camera.CameraUpdateFactory
import com.mappls.sdk.maps.geometry.LatLng
import com.mappls.sdk.maps.geometry.LatLngBounds
import com.mappls.sdk.maps.location.LocationComponentActivationOptions
import com.mappls.sdk.maps.location.modes.CameraMode
import com.mappls.sdk.maps.location.modes.RenderMode
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.ln
import kotlin.math.pow
import kotlin.math.tan

class MainActivity : AppCompatActivity(), OnMapReadyCallback, SensorEventListener {

    private lateinit var mapView: MapView
    private var mapplsMap: MapplsMap? = null
    private var mapplsStyleLoaded = false
    private lateinit var smartTileMap: SmartTileMapView

    private var mapLayerIndex = 0 // 0=Map, 1=Satellite, 2=Terrain, 3=Night
    private var is3DTilt = true
    private var autoFollow = true
    private var initialZoomDone = false
    private var lastPolyStr = ""
    private var currentHeadingDeg = 0f

    private var pendingHoldLat = 0.0
    private var pendingHoldLon = 0.0

    private var activePolyline: Polyline? = null
    private var destMarker: Marker? = null
    private var userPinMarker: Marker? = null
    private val poiMarkers = mutableListOf<Marker>()

    private var locationManager: LocationManager? = null
    private var sensorManager: SensorManager? = null
    private val rotMatrix = FloatArray(9)
    private val orientationAngles = FloatArray(3)

    private val handler = Handler(Looper.getMainLooper())
    private var searchRunnable: Runnable? = null
    private var suppressTextWatcher = false

    private lateinit var topSearchCard: LinearLayout
    private lateinit var searchInput: EditText
    private lateinit var clearBtn: TextView
    private lateinit var suggestionsContainer: LinearLayout
    private lateinit var suggestionsScroll: ScrollView

    private lateinit var activeTurnBanner: LinearLayout
    private lateinit var bannerDistText: TextView
    private lateinit var bannerRoadText: TextView

    private lateinit var layerBadgeText: TextView
    private lateinit var tiltBadgeText: TextView
    private lateinit var recenterFab: LinearLayout
    private lateinit var voiceBadgeText: TextView
    private lateinit var clockText: TextView
    private lateinit var dateWeatherText: TextView
    private lateinit var speedText: TextView
    private lateinit var speedBadge: LinearLayout

    private lateinit var holdSelectCard: LinearLayout
    private lateinit var holdCoordsText: TextView

    private lateinit var idleBottomCard: LinearLayout
    private lateinit var idleTitleText: TextView
    private lateinit var idleSubText: TextView

    private lateinit var directionsPreviewCard: LinearLayout
    private lateinit var dirFromText: TextView
    private lateinit var dirToText: TextView
    private lateinit var dirEtaDistText: TextView

    private lateinit var activeNavCard: LinearLayout
    private lateinit var activeEtaText: TextView
    private lateinit var activeRouteNameText: TextView

    private lateinit var nearbySheetCard: LinearLayout
    private lateinit var nearbyHeaderTitle: TextView
    private lateinit var nearbyItemsList: LinearLayout

    private lateinit var stepsSheetCard: LinearLayout
    private lateinit var stepsItemsList: LinearLayout

    private lateinit var mapPageContainer: FrameLayout
    private lateinit var statsPageScroll: ScrollView
    private lateinit var hudPageScroll: ScrollView

    private lateinit var tripOverviewText: TextView
    private lateinit var journeyDetailText: TextView
    private lateinit var elevationDetailText: TextView

    private lateinit var bleStatusText: TextView
    private lateinit var savedBleText: TextView
    private lateinit var hudTelemetryMirrorText: TextView
    private lateinit var lastPacketText: TextView
    private lateinit var bleDevicesContainer: LinearLayout
    private lateinit var skinButtons: MutableList<TextView>
    private lateinit var limitButtons: MutableList<TextView>
    private lateinit var themeButtons: MutableList<TextView>
    private lateinit var clock12Btn: TextView
    private lateinit var clock24Btn: TextView
    private lateinit var chainIntInput: EditText
    private lateinit var chainDoneInput: EditText
    private lateinit var oilIntInput: EditText
    private lateinit var oilDoneInput: EditText
    private lateinit var filterIntInput: EditText
    private lateinit var filterDoneInput: EditText

    private val gpsListener = object : LocationListener {
        override fun onLocationChanged(loc: Location) {
            if (loc.latitude == 0.0 && loc.longitude == 0.0) return
            MotoNavBridgeService.liveLat = loc.latitude
            MotoNavBridgeService.liveLon = loc.longitude
            MotoNavBridgeService.hasRealGps = true
            if (loc.hasAccuracy()) MotoNavBridgeService.liveAccuracyMeters = loc.accuracy.toInt()
            if (loc.hasAltitude()) MotoNavBridgeService.liveAltMeters = loc.altitude.toInt()
            if (loc.hasBearing() && loc.speed > 1.2f) {
                MotoNavBridgeService.liveBearing = loc.bearing
                currentHeadingDeg = loc.bearing
            }

            smartTileMap.setUserLocation(loc.latitude, loc.longitude, currentHeadingDeg)
            updateUserMarker(loc.latitude, loc.longitude)

            if (!initialZoomDone) {
                initialZoomDone = true
                zoomToLocation(loc.latitude, loc.longitude, 17.5, if (is3DTilt) 50.0 else 0.0, currentHeadingDeg.toDouble())
            } else if (autoFollow) {
                zoomToLocation(
                    loc.latitude,
                    loc.longitude,
                    if (MotoNavBridgeService.isRouteActive) 18.0 else 17.5,
                    if (is3DTilt) 55.0 else 0.0,
                    if (is3DTilt) currentHeadingDeg.toDouble() else 0.0
                )
            }
        }

        @Deprecated("Deprecated in Android")
        override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?) {}
        override fun onProviderEnabled(provider: String) {}
        override fun onProviderDisabled(provider: String) {}
    }

    private val gpxPickerLauncher = registerForActivityResult(ActivityResultContracts.GetContent()) { uri: Uri? ->
        if (uri != null) {
            try {
                val content = contentResolver.openInputStream(uri)?.bufferedReader()?.readText() ?: ""
                if (content.isNotBlank()) {
                    MotoNavBridgeService.instance?.importGpxTrack(content)
                }
            } catch (_: Exception) {}
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        sensorManager = getSystemService(Context.SENSOR_SERVICE) as? SensorManager

        val root = FrameLayout(this).apply {
            setBackgroundColor(Color.parseColor("#0B1120"))
        }

        mapPageContainer = FrameLayout(this)

        smartTileMap = SmartTileMapView(this).apply {
            onSingleTap = { _, _ ->
                hideSuggestions()
                holdSelectCard.visibility = View.GONE
            }
            onPressAndHold = { lat, lon ->
                hideSuggestions()
                pendingHoldLat = lat
                pendingHoldLon = lon
                setDestinationPin(lat, lon)
                holdCoordsText.text = String.format(Locale.US, "Selected: %.5f, %.5f", lat, lon)
                holdSelectCard.visibility = View.VISIBLE
            }
            onUserPanned = {
                autoFollow = false
                recenterFab.background = roundedBg(Color.WHITE, 14, Color.parseColor("#CBD5E1"), 1)
            }
        }
        mapPageContainer.addView(
            smartTileMap,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
        )

        mapView = MapView(this).apply {
            visibility = View.GONE
        }
        mapPageContainer.addView(
            mapView,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
        )

        buildMapOverlayControls(mapPageContainer)
        root.addView(
            mapPageContainer,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            ).apply { bottomMargin = dp(60) }
        )

        statsPageScroll = buildStatsTab()
        statsPageScroll.visibility = View.GONE
        root.addView(
            statsPageScroll,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            ).apply { bottomMargin = dp(60) }
        )

        hudPageScroll = buildSmartHudTab()
        hudPageScroll.visibility = View.GONE
        root.addView(
            hudPageScroll,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            ).apply { bottomMargin = dp(60) }
        )

        root.addView(buildBottomNavBar())
        setContentView(root)

        mapView.onCreate(savedInstanceState)
        mapView.getMapAsync(this)

        if (hasLocationPermission()) {
            startLiveLocationUpdates()
            safeStartBridgeService()
        }
        requestAllPermissions()
        handleIncomingShareIntent(intent)
        startTelemetryLoop()
    }

    override fun onSensorChanged(event: SensorEvent?) {
        if (event == null) return
        if (event.sensor.type == Sensor.TYPE_ROTATION_VECTOR) {
            SensorManager.getRotationMatrixFromVector(rotMatrix, event.values)
            SensorManager.getOrientation(rotMatrix, orientationAngles)
            val azimuthDeg = ((Math.toDegrees(orientationAngles[0].toDouble()) + 360.0) % 360.0).toFloat()
            if (MotoNavBridgeService.liveSpeedKmh < 4) {
                currentHeadingDeg = azimuthDeg
                MotoNavBridgeService.liveBearing = azimuthDeg
                smartTileMap.setHeading(azimuthDeg)
            }
        }
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {}

    @SuppressLint("MissingPermission")
    private fun startLiveLocationUpdates() {
        if (!hasLocationPermission()) return
        try {
            val lm = getSystemService(Context.LOCATION_SERVICE) as? LocationManager ?: return
            locationManager = lm
            var bestLast: Location? = null
            for (p in listOf(LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER, LocationManager.PASSIVE_PROVIDER)) {
                val l = lm.getLastKnownLocation(p)
                if (l != null && l.latitude != 0.0 && l.longitude != 0.0) {
                    if (bestLast == null || l.time > bestLast.time) {
                        bestLast = l
                    }
                }
            }
            if (bestLast != null) {
                MotoNavBridgeService.liveLat = bestLast.latitude
                MotoNavBridgeService.liveLon = bestLast.longitude
                MotoNavBridgeService.hasRealGps = true
                if (bestLast.hasAccuracy()) MotoNavBridgeService.liveAccuracyMeters = bestLast.accuracy.toInt()
                if (bestLast.hasAltitude()) MotoNavBridgeService.liveAltMeters = bestLast.altitude.toInt()
                smartTileMap.setUserLocation(bestLast.latitude, bestLast.longitude, currentHeadingDeg)
                if (!initialZoomDone) {
                    initialZoomDone = true
                    smartTileMap.setCenter(bestLast.latitude, bestLast.longitude, 17.5)
                }
            }
            if (lm.isProviderEnabled(LocationManager.GPS_PROVIDER)) {
                lm.requestLocationUpdates(LocationManager.GPS_PROVIDER, 1200L, 1f, gpsListener, Looper.getMainLooper())
            }
            if (lm.isProviderEnabled(LocationManager.NETWORK_PROVIDER)) {
                lm.requestLocationUpdates(LocationManager.NETWORK_PROVIDER, 2000L, 2f, gpsListener, Looper.getMainLooper())
            }
        } catch (_: Throwable) {}
    }

    private fun getCurrentBestCoords(): Pair<Double, Double> {
        if (MotoNavBridgeService.hasRealGps && MotoNavBridgeService.liveLat != 0.0 && MotoNavBridgeService.liveLon != 0.0) {
            return Pair(MotoNavBridgeService.liveLat, MotoNavBridgeService.liveLon)
        }
        startLiveLocationUpdates()
        return Pair(MotoNavBridgeService.liveLat, MotoNavBridgeService.liveLon)
    }

    private fun hideSuggestions() {
        searchRunnable?.let { handler.removeCallbacks(it) }
        suggestionsContainer.removeAllViews()
        suggestionsScroll.visibility = View.GONE
        searchInput.clearFocus()
        hideKeyboard()
    }

    private fun buildMapOverlayControls(parent: FrameLayout) {
        topSearchCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12), dp(12), dp(12), 0)
        }

        val searchPill = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = roundedBg(Color.WHITE, 16, Color.parseColor("#CBD5E1"), 1)
            elevation = dp(8).toFloat()
            setPadding(dp(12), dp(6), dp(8), dp(6))
        }

        val badgeM = TextView(this).apply {
            text = "M"
            setTextColor(Color.WHITE)
            textSize = 13f
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            background = roundedBg(Color.parseColor("#00A8E8"), 8, null, 0)
        }
        searchPill.addView(badgeM, LinearLayout.LayoutParams(dp(28), dp(28)))

        searchInput = EditText(this).apply {
            hint = "Search places, PIN, street, landmark..."
            setHintTextColor(Color.parseColor("#64748B"))
            setTextColor(Color.parseColor("#0F172A"))
            textSize = 14.5f
            background = null
            isSingleLine = true
            imeOptions = EditorInfo.IME_ACTION_SEARCH
            setPadding(dp(10), dp(6), dp(6), dp(6))
        }
        searchPill.addView(searchInput, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))

        clearBtn = TextView(this).apply {
            text = "✕"
            setTextColor(Color.parseColor("#475569"))
            textSize = 14f
            gravity = Gravity.CENTER
            visibility = View.GONE
            setPadding(dp(8), dp(4), dp(8), dp(4))
            setOnClickListener {
                suppressTextWatcher = true
                searchInput.setText("")
                suppressTextWatcher = false
                clearBtn.visibility = View.GONE
                hideSuggestions()
            }
        }
        searchPill.addView(clearBtn)

        val goBtn = Button(this).apply {
            text = "GO"
            setTextColor(Color.WHITE)
            textSize = 12f
            typeface = Typeface.DEFAULT_BOLD
            background = roundedBg(Color.parseColor("#00A8E8"), 12, null, 0)
            setPadding(dp(12), 0, dp(12), 0)
            setOnClickListener { triggerTextSearch() }
        }
        searchPill.addView(goBtn, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, dp(36)))

        topSearchCard.addView(searchPill)

        val chipScroll = HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
            setPadding(0, dp(8), 0, dp(4))
        }
        val chipRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }

        chipRow.addView(makeChip("📍 Where I Am", "#EFF6FF", "#1D4ED8", "#93C5FD") {
            hideSuggestions()
            holdSelectCard.visibility = View.GONE
            showWhereIAm()
        })
        chipRow.addView(makeChip("⛽ Petrol Pump", "#FFF7ED", "#C2410C", "#FB923C") {
            hideSuggestions()
            holdSelectCard.visibility = View.GONE
            searchNearbyLocalPoi(category = "fuel", title = "Nearest Petrol Pumps")
        })
        chipRow.addView(makeChip("🏧 ATM", "#F0F9FF", "#0369A1", "#38BDF8") {
            hideSuggestions()
            holdSelectCard.visibility = View.GONE
            searchNearbyLocalPoi(category = "atm", title = "Nearest ATMs")
        })
        chipRow.addView(makeChip("🔧 Mechanic", "#F5F3FF", "#6D28D9", "#C4B5FD") {
            hideSuggestions()
            holdSelectCard.visibility = View.GONE
            searchNearbyLocalPoi(category = "car_repair", title = "Nearest Mechanics")
        })
        chipRow.addView(makeChip("🏥 Hospital", "#FEF2F2", "#B91C1C", "#FCA5A5") {
            hideSuggestions()
            holdSelectCard.visibility = View.GONE
            searchNearbyLocalPoi(category = "hospital", title = "Nearest Hospitals")
        })
        chipRow.addView(makeChip("🏠 Home", "#F0FDF4", "#15803D", "#4ADE80") {
            hideSuggestions()
            holdSelectCard.visibility = View.GONE
            goHomeLocation()
        })
        chipRow.addView(makeChip("📌 Set Home", "#FFFFFF", "#1E293B", "#CBD5E1") {
            hideSuggestions()
            holdSelectCard.visibility = View.GONE
            setHomeLocation()
        })
        chipRow.addView(makeChip("📂 GPX", "#FFFFFF", "#1E293B", "#CBD5E1") {
            hideSuggestions()
            holdSelectCard.visibility = View.GONE
            gpxPickerLauncher.launch("*/*")
        })
        chipRow.addView(makeChip("🆘 SOS", "#FEF2F2", "#B91C1C", "#F87171") {
            hideSuggestions()
            holdSelectCard.visibility = View.GONE
            shareSosWhatsApp()
        })

        chipScroll.addView(chipRow)
        topSearchCard.addView(chipScroll)

        suggestionsScroll = ScrollView(this).apply {
            visibility = View.GONE
            background = roundedBg(Color.WHITE, 16, Color.parseColor("#CBD5E1"), 1)
            elevation = dp(12).toFloat()
        }
        suggestionsContainer = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        suggestionsScroll.addView(suggestionsContainer)
        topSearchCard.addView(
            suggestionsScroll,
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(270)).apply { topMargin = dp(4) }
        )

        searchInput.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_SEARCH) {
                triggerTextSearch()
                true
            } else false
        }

        searchInput.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                if (suppressTextWatcher) return
                val q = s?.toString()?.trim() ?: ""
                clearBtn.visibility = if (q.isNotEmpty()) View.VISIBLE else View.GONE
                searchRunnable?.let { handler.removeCallbacks(it) }
                if (q.length < 2) {
                    suggestionsScroll.visibility = View.GONE
                    return
                }
                val r = Runnable { fetchEnhancedSuggestions(q) }
                searchRunnable = r
                handler.postDelayed(r, 200)
            }
            override fun afterTextChanged(s: Editable?) {}
        })

        parent.addView(
            topSearchCard,
            FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.TOP)
        )

        activeTurnBanner = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
            background = roundedBg(Color.parseColor("#059669"), 18, null, 0)
            elevation = dp(8).toFloat()
            setPadding(dp(16), dp(14), dp(16), dp(14))
            setOnClickListener { openStepsSheet() }
        }
        bannerDistText = TextView(this).apply {
            text = "200 m"
            setTextColor(Color.WHITE)
            textSize = 24f
            typeface = Typeface.DEFAULT_BOLD
        }
        bannerRoadText = TextView(this).apply {
            text = "Follow Route"
            setTextColor(Color.parseColor("#ECFDF5"))
            textSize = 14.5f
            typeface = Typeface.DEFAULT_BOLD
        }
        activeTurnBanner.addView(bannerDistText)
        activeTurnBanner.addView(bannerRoadText)
        parent.addView(
            activeTurnBanner,
            FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.TOP).apply {
                setMargins(dp(12), dp(12), dp(12), 0)
            }
        )

        val fabCol = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.END
        }

        val layerBtn = makeLabeledFab("🛰️", "Map") {
            cycleMapViewLayer()
        }
        layerBadgeText = layerBtn.getChildAt(1) as TextView
        fabCol.addView(layerBtn)

        val tiltBtn = makeLabeledFab("🧭", "3D") {
            toggle2D3DMode()
        }
        tiltBadgeText = tiltBtn.getChildAt(1) as TextView
        fabCol.addView(tiltBtn)

        recenterFab = makeLabeledFab("🎯", "Center") {
            recenterOnMyLocation()
        }
        recenterFab.background = roundedBg(Color.parseColor("#E0F2FE"), 14, Color.parseColor("#0284C7"), 2)
        fabCol.addView(recenterFab)

        val voiceBtn = makeLabeledFab("🔊", "Voice") {
            MotoNavBridgeService.voiceEnabled = !MotoNavBridgeService.voiceEnabled
            voiceBadgeText.text = if (MotoNavBridgeService.voiceEnabled) "Voice" else "Muted"
            Toast.makeText(this, if (MotoNavBridgeService.voiceEnabled) "Voice Guidance ON" else "Voice Muted", Toast.LENGTH_SHORT).show()
        }
        voiceBadgeText = voiceBtn.getChildAt(1) as TextView
        fabCol.addView(voiceBtn)

        parent.addView(
            fabCol,
            FrameLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT, Gravity.END or Gravity.CENTER_VERTICAL).apply {
                rightMargin = dp(12)
            }
        )

        val leftHudCol = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }

        val clockBox = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = roundedBg(Color.parseColor("#0F172A"), 14, Color.parseColor("#38BDF8"), 2)
            setPadding(dp(10), dp(6), dp(10), dp(6))
        }
        clockText = TextView(this).apply {
            text = "--:--"
            setTextColor(Color.WHITE)
            textSize = 17f
            typeface = Typeface.DEFAULT_BOLD
        }
        dateWeatherText = TextView(this).apply {
            text = "GPS LIVE"
            setTextColor(Color.parseColor("#BAE6FD"))
            textSize = 9.5f
            typeface = Typeface.DEFAULT_BOLD
        }
        clockBox.addView(clockText)
        clockBox.addView(dateWeatherText)
        leftHudCol.addView(clockBox, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
            bottomMargin = dp(8)
        })

        speedBadge = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            background = roundedBg(Color.WHITE, 30, Color.parseColor("#00A8E8"), 4)
            elevation = dp(6).toFloat()
        }
        speedText = TextView(this).apply {
            text = "0"
            setTextColor(Color.parseColor("#0F172A"))
            textSize = 19f
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
        }
        val kmhLbl = TextView(this).apply {
            text = "km/h"
            setTextColor(Color.parseColor("#64748B"))
            textSize = 9f
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
        }
        speedBadge.addView(speedText)
        speedBadge.addView(kmhLbl)
        leftHudCol.addView(speedBadge, LinearLayout.LayoutParams(dp(60), dp(60)))

        parent.addView(
            leftHudCol,
            FrameLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT, Gravity.START or Gravity.BOTTOM).apply {
                setMargins(dp(12), 0, 0, dp(145))
            }
        )

        holdSelectCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
            background = roundedBg(Color.WHITE, 20, Color.parseColor("#0284C7"), 2)
            elevation = dp(12).toFloat()
            setPadding(dp(16), dp(12), dp(16), dp(12))
        }
        val holdLbl = TextView(this).apply {
            text = "PLACE SELECTED (PRESS & HOLD)"
            setTextColor(Color.parseColor("#0284C7"))
            textSize = 11f
            typeface = Typeface.DEFAULT_BOLD
        }
        holdCoordsText = TextView(this).apply {
            text = "Selected location"
            setTextColor(Color.parseColor("#0F172A"))
            textSize = 14f
            typeface = Typeface.DEFAULT_BOLD
            setPadding(0, dp(4), 0, dp(10))
        }
        val holdBtnRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        val getDirBtn = Button(this).apply {
            text = "Get Directions"
            setTextColor(Color.WHITE)
            textSize = 12.5f
            typeface = Typeface.DEFAULT_BOLD
            background = roundedBg(Color.parseColor("#00A8E8"), 12, null, 0)
            setOnClickListener {
                holdSelectCard.visibility = View.GONE
                previewDirectionsTo(pendingHoldLat, pendingHoldLon, "Pinned Place")
            }
        }
        val dismissHoldBtn = Button(this).apply {
            text = "Dismiss"
            setTextColor(Color.parseColor("#475569"))
            textSize = 12.5f
            background = roundedBg(Color.parseColor("#F1F5F9"), 12, Color.parseColor("#CBD5E1"), 1)
            setOnClickListener {
                holdSelectCard.visibility = View.GONE
                smartTileMap.clearDestinationPin()
            }
        }
        holdBtnRow.addView(getDirBtn, LinearLayout.LayoutParams(0, dp(40), 1f).apply { rightMargin = dp(8) })
        holdBtnRow.addView(dismissHoldBtn, LinearLayout.LayoutParams(dp(90), dp(40)))
        holdSelectCard.addView(holdLbl)
        holdSelectCard.addView(holdCoordsText)
        holdSelectCard.addView(holdBtnRow)
        parent.addView(
            holdSelectCard,
            FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM).apply {
                setMargins(dp(12), 0, dp(12), dp(86))
            }
        )

        idleBottomCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = roundedBg(Color.WHITE, 20, Color.parseColor("#E2E8F0"), 1)
            elevation = dp(8).toFloat()
            setPadding(dp(16), dp(14), dp(16), dp(14))
            setOnClickListener { showWhereIAm() }
        }
        idleTitleText = TextView(this).apply {
            text = "MotoNav Ready"
            setTextColor(Color.parseColor("#059669"))
            textSize = 16.5f
            typeface = Typeface.DEFAULT_BOLD
        }
        idleSubText = TextView(this).apply {
            text = "Press & hold map to select place • Tap Where I Am, Fuel, or ATM"
            setTextColor(Color.parseColor("#475569"))
            textSize = 12f
        }
        idleBottomCard.addView(idleTitleText)
        idleBottomCard.addView(idleSubText)
        parent.addView(
            idleBottomCard,
            FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM).apply {
                setMargins(dp(12), 0, dp(12), dp(10))
            }
        )

        directionsPreviewCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
            background = roundedBg(Color.WHITE, 22, Color.parseColor("#CBD5E1"), 1)
            elevation = dp(10).toFloat()
            setPadding(dp(16), dp(14), dp(16), dp(14))
        }
        val dirHeader = TextView(this).apply {
            text = "DIRECTIONS PREVIEW"
            setTextColor(Color.parseColor("#0284C7"))
            textSize = 11f
            typeface = Typeface.DEFAULT_BOLD
        }
        dirFromText = TextView(this).apply {
            text = "● From: My Current Location"
            setTextColor(Color.parseColor("#334155"))
            textSize = 13f
            setPadding(0, dp(4), 0, dp(2))
        }
        dirToText = TextView(this).apply {
            text = "📍 To: Destination"
            setTextColor(Color.parseColor("#0F172A"))
            textSize = 14.5f
            typeface = Typeface.DEFAULT_BOLD
            setPadding(0, dp(2), 0, dp(6))
        }
        dirEtaDistText = TextView(this).apply {
            text = "Calculating route..."
            setTextColor(Color.parseColor("#059669"))
            textSize = 16f
            typeface = Typeface.DEFAULT_BOLD
            setPadding(0, 0, 0, dp(10))
        }
        val dirBtnRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }

        val startNavBtn = Button(this).apply {
            text = "▶  START"
            setTextColor(Color.WHITE)
            textSize = 13.5f
            typeface = Typeface.DEFAULT_BOLD
            background = roundedBg(Color.parseColor("#059669"), 14, null, 0)
            setOnClickListener {
                holdSelectCard.visibility = View.GONE
                safeStartBridgeService()
                MotoNavBridgeService.instance?.startActiveNavigation()
                recenterOnMyLocation()
            }
        }
        dirBtnRow.addView(startNavBtn, LinearLayout.LayoutParams(0, dp(44), 1f).apply { rightMargin = dp(6) })

        val stepsPreviewBtn = Button(this).apply {
            text = "Steps"
            setTextColor(Color.parseColor("#0284C7"))
            textSize = 13f
            typeface = Typeface.DEFAULT_BOLD
            background = roundedBg(Color.parseColor("#E0F2FE"), 14, Color.parseColor("#7DD3FC"), 1)
            setOnClickListener { openStepsSheet() }
        }
        dirBtnRow.addView(stepsPreviewBtn, LinearLayout.LayoutParams(dp(78), dp(44)).apply { rightMargin = dp(6) })

        val cancelPreviewBtn = Button(this).apply {
            text = "Cancel"
            setTextColor(Color.parseColor("#DC2626"))
            textSize = 13f
            typeface = Typeface.DEFAULT_BOLD
            background = roundedBg(Color.parseColor("#FEF2F2"), 14, Color.parseColor("#FCA5A5"), 1)
            setOnClickListener {
                MotoNavBridgeService.instance?.stopBuiltInNavigation(true)
                clearRouteVisuals()
            }
        }
        dirBtnRow.addView(cancelPreviewBtn, LinearLayout.LayoutParams(dp(82), dp(44)))

        directionsPreviewCard.addView(dirHeader)
        directionsPreviewCard.addView(dirFromText)
        directionsPreviewCard.addView(dirToText)
        directionsPreviewCard.addView(dirEtaDistText)
        directionsPreviewCard.addView(dirBtnRow)
        parent.addView(
            directionsPreviewCard,
            FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM).apply {
                setMargins(dp(12), 0, dp(12), dp(10))
            }
        )

        activeNavCard = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            visibility = View.GONE
            background = roundedBg(Color.WHITE, 20, Color.parseColor("#CBD5E1"), 1)
            elevation = dp(10).toFloat()
            setPadding(dp(16), dp(12), dp(12), dp(12))
        }
        val activeLeft = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        activeEtaText = TextView(this).apply {
            text = "Navigating..."
            setTextColor(Color.parseColor("#059669"))
            textSize = 17f
            typeface = Typeface.DEFAULT_BOLD
        }
        activeRouteNameText = TextView(this).apply {
            text = "Synced with Round HUD"
            setTextColor(Color.parseColor("#475569"))
            textSize = 12f
        }
        activeLeft.addView(activeEtaText)
        activeLeft.addView(activeRouteNameText)
        activeNavCard.addView(activeLeft, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))

        val stepsActiveBtn = Button(this).apply {
            text = "Steps"
            setTextColor(Color.parseColor("#0284C7"))
            textSize = 12.5f
            typeface = Typeface.DEFAULT_BOLD
            background = roundedBg(Color.parseColor("#E0F2FE"), 12, null, 0)
            setOnClickListener { openStepsSheet() }
        }
        activeNavCard.addView(stepsActiveBtn, LinearLayout.LayoutParams(dp(68), dp(42)).apply { rightMargin = dp(6) })

        val endNavBtn = Button(this).apply {
            text = "End"
            setTextColor(Color.WHITE)
            textSize = 13f
            typeface = Typeface.DEFAULT_BOLD
            background = roundedBg(Color.parseColor("#DC2626"), 12, null, 0)
            setOnClickListener {
                MotoNavBridgeService.instance?.stopBuiltInNavigation(true)
                clearRouteVisuals()
            }
        }
        activeNavCard.addView(endNavBtn, LinearLayout.LayoutParams(dp(68), dp(42)))
        parent.addView(
            activeNavCard,
            FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM).apply {
                setMargins(dp(12), 0, dp(12), dp(10))
            }
        )

        nearbySheetCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
            background = roundedBg(Color.WHITE, 22, Color.parseColor("#CBD5E1"), 1)
            elevation = dp(12).toFloat()
            setPadding(dp(14), dp(12), dp(14), dp(12))
        }
        val nearbyTop = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, 0, 0, dp(8))
        }
        nearbyHeaderTitle = TextView(this).apply {
            text = "Nearby Results"
            setTextColor(Color.parseColor("#0F172A"))
            textSize = 15.5f
            typeface = Typeface.DEFAULT_BOLD
        }
        nearbyTop.addView(nearbyHeaderTitle, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        val closeNearbyBtn = Button(this).apply {
            text = "Close"
            setTextColor(Color.WHITE)
            textSize = 11.5f
            background = roundedBg(Color.parseColor("#475569"), 10, null, 0)
            setOnClickListener {
                nearbySheetCard.visibility = View.GONE
                clearPoiMarkers()
            }
        }
        nearbyTop.addView(closeNearbyBtn, LinearLayout.LayoutParams(dp(72), dp(34)))
        nearbySheetCard.addView(nearbyTop)

        val nearbyScroll = ScrollView(this)
        nearbyItemsList = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        nearbyScroll.addView(nearbyItemsList)
        nearbySheetCard.addView(nearbyScroll, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(250)))

        parent.addView(
            nearbySheetCard,
            FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM).apply {
                setMargins(dp(12), 0, dp(12), dp(10))
            }
        )

        stepsSheetCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
            background = roundedBg(Color.WHITE, 22, Color.parseColor("#CBD5E1"), 1)
            elevation = dp(14).toFloat()
            setPadding(dp(14), dp(12), dp(14), dp(12))
        }
        val stepsTop = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, 0, 0, dp(8))
        }
        val stepsTitle = TextView(this).apply {
            text = "Turn-by-Turn Directions"
            setTextColor(Color.parseColor("#0284C7"))
            textSize = 16f
            typeface = Typeface.DEFAULT_BOLD
        }
        stepsTop.addView(stepsTitle, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        val closeStepsBtn = Button(this).apply {
            text = "Close"
            setTextColor(Color.WHITE)
            textSize = 11.5f
            background = roundedBg(Color.parseColor("#475569"), 10, null, 0)
            setOnClickListener { stepsSheetCard.visibility = View.GONE }
        }
        stepsTop.addView(closeStepsBtn, LinearLayout.LayoutParams(dp(72), dp(34)))
        stepsSheetCard.addView(stepsTop)

        val stepsScroll = ScrollView(this)
        stepsItemsList = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        stepsScroll.addView(stepsItemsList)
        stepsSheetCard.addView(stepsScroll, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(280)))

        parent.addView(
            stepsSheetCard,
            FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM).apply {
                setMargins(dp(12), 0, dp(12), dp(10))
            }
        )
    }

    private fun openStepsSheet() {
        stepsItemsList.removeAllViews()
        try {
            val arr = JSONArray(MotoNavBridgeService.stepsListJson)
            if (arr.length() == 0) {
                val empty = TextView(this).apply {
                    text = "No turn steps loaded yet."
                    setTextColor(Color.parseColor("#64748B"))
                    textSize = 13f
                }
                stepsItemsList.addView(empty)
            } else {
                for (i in 0 until arr.length()) {
                    val s = arr.getJSONObject(i)
                    val row = LinearLayout(this).apply {
                        orientation = LinearLayout.HORIZONTAL
                        background = roundedBg(Color.parseColor("#F1F5F9"), 12, null, 0)
                        setPadding(dp(12), dp(10), dp(12), dp(10))
                    }
                    val left = TextView(this).apply {
                        text = "${i + 1}. ${s.optString("dir")} • ${s.optString("road")}"
                        setTextColor(Color.parseColor("#0F172A"))
                        textSize = 13f
                        typeface = Typeface.DEFAULT_BOLD
                    }
                    val right = TextView(this).apply {
                        text = s.optString("dist")
                        setTextColor(Color.parseColor("#0284C7"))
                        textSize = 12.5f
                        typeface = Typeface.DEFAULT_BOLD
                    }
                    row.addView(left, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
                    row.addView(right)
                    stepsItemsList.addView(
                        row,
                        LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                            bottomMargin = dp(6)
                        }
                    )
                }
            }
        } catch (_: Exception) {}
        stepsSheetCard.visibility = View.VISIBLE
    }

    private fun cycleMapViewLayer() {
        mapLayerIndex = (mapLayerIndex + 1) % 4
        val styleNames = listOf("standard-day", "hybrid", "grey-day", "standard-night")
        val shortLabels = listOf("Map", "Sat", "Terrain", "Night")
        val fullNames = listOf("Street Vector View", "Satellite Imagery View", "Terrain Topo View", "Night Dark View")

        layerBadgeText.text = shortLabels[mapLayerIndex]
        smartTileMap.setLayerMode(mapLayerIndex)
        if (mapplsStyleLoaded) {
            try {
                mapplsMap?.setMapplsStyle(styleNames[mapLayerIndex])
            } catch (_: Throwable) {}
        }
        Toast.makeText(this, fullNames[mapLayerIndex], Toast.LENGTH_SHORT).show()
    }

    private fun toggle2D3DMode() {
        is3DTilt = !is3DTilt
        tiltBadgeText.text = if (is3DTilt) "3D" else "2D"
        smartTileMap.set3DMode(is3DTilt)
        val map = mapplsMap
        if (map != null && mapplsStyleLoaded) {
            val curPos = map.cameraPosition
            val target = curPos?.target ?: LatLng(MotoNavBridgeService.liveLat, MotoNavBridgeService.liveLon)
            val zoom = curPos?.zoom ?: 17.5
            val bearing = if (is3DTilt) currentHeadingDeg.toDouble() else 0.0
            val tilt = if (is3DTilt) 55.0 else 0.0
            val newPos = CameraPosition.Builder()
                .target(target)
                .zoom(zoom)
                .tilt(tilt)
                .bearing(bearing)
                .build()
            map.animateCamera(CameraUpdateFactory.newCameraPosition(newPos), 450)
        }
        Toast.makeText(this, if (is3DTilt) "3D Perspective View" else "2D Flat Top View", Toast.LENGTH_SHORT).show()
    }

    private fun recenterOnMyLocation() {
        autoFollow = true
        recenterFab.background = roundedBg(Color.parseColor("#E0F2FE"), 14, Color.parseColor("#0284C7"), 2)
        startLiveLocationUpdates()
        val (lat, lon) = getCurrentBestCoords()
        if (lat == 0.0 && lon == 0.0) {
            Toast.makeText(this, "Waiting for GPS lock...", Toast.LENGTH_SHORT).show()
            return
        }
        smartTileMap.setUserLocation(lat, lon, currentHeadingDeg)
        updateUserMarker(lat, lon)
        val targetZoom = if (MotoNavBridgeService.isRouteActive) 18.0 else 17.5
        zoomToLocation(
            lat,
            lon,
            targetZoom,
            if (is3DTilt) 55.0 else 0.0,
            if (is3DTilt) currentHeadingDeg.toDouble() else 0.0
        )
    }

    private fun zoomToLocation(lat: Double, lon: Double, zoom: Double, tilt: Double, bearing: Double) {
        smartTileMap.setCenter(lat, lon, zoom)
        val map = mapplsMap ?: return
        if (!mapplsStyleLoaded) return
        val pos = CameraPosition.Builder()
            .target(LatLng(lat, lon))
            .zoom(zoom)
            .tilt(tilt)
            .bearing(bearing)
            .build()
        map.animateCamera(CameraUpdateFactory.newCameraPosition(pos), 550)
    }

    private fun updateUserMarker(lat: Double, lon: Double) {
        val map = mapplsMap ?: return
        if (!mapplsStyleLoaded) return
        userPinMarker?.let { map.removeMarker(it) }
        userPinMarker = map.addMarker(
            MarkerOptions()
                .position(LatLng(lat, lon))
                .title("My Location")
        )
    }

    private fun showWhereIAm() {
        recenterOnMyLocation()
        val (lat, lon) = getCurrentBestCoords()
        val dirName = compassCardinal(currentHeadingDeg)
        idleTitleText.text = String.format(Locale.US, "📍 %.5f, %.5f • Facing %s (%d°)", lat, lon, dirName, currentHeadingDeg.toInt())
        idleSubText.text = "Resolving street address..."

        Thread {
            var addressLine = String.format(Locale.US, "Lat %.5f, Lon %.5f", lat, lon)
            try {
                val url = URL("https://nominatim.openstreetmap.org/reverse?format=jsonv2&lat=$lat&lon=$lon")
                val conn = (url.openConnection() as HttpURLConnection).apply {
                    setRequestProperty("User-Agent", "MotoNavCompanion/1.0")
                    connectTimeout = 4500
                    readTimeout = 4500
                }
                if (conn.responseCode == 200) {
                    val json = JSONObject(conn.inputStream.bufferedReader().readText())
                    val disp = json.optString("display_name", "")
                    if (disp.isNotBlank()) addressLine = disp
                }
            } catch (_: Throwable) {}

            runOnUiThread {
                idleTitleText.text = "📍 You Are Here • Facing $dirName (${currentHeadingDeg.toInt()}°)"
                idleSubText.text = addressLine
            }
        }.start()
    }

    private fun compassCardinal(deg: Float): String {
        val dirs = listOf("N", "NE", "E", "SE", "S", "SW", "W", "NW")
        val idx = (((deg + 22.5f) % 360f) / 45f).toInt()
        return dirs[idx.coerceIn(0, 7)]
    }

    private fun triggerTextSearch() {
        hideSuggestions()
        val q = searchInput.text.toString().trim()
        if (q.isEmpty()) return
        safeStartBridgeService()
        dirFromText.text = "● From: My Current Location"
        dirToText.text = "📍 To: $q"
        dirEtaDistText.text = "Finding directions..."
        MotoNavBridgeService.instance?.planFromToRoute("My Location", q)
    }

    private fun fetchEnhancedSuggestions(q: String) {
        val (curLat, curLon) = getCurrentBestCoords()
        Thread {
            val combined = mutableListOf<JSONObject>()
            val seen = HashSet<String>()

            try {
                val enc = URLEncoder.encode(q, "UTF-8")
                val url = URL("https://photon.komoot.io/api/?q=$enc&lat=$curLat&lon=$curLon&limit=10")
                val conn = (url.openConnection() as HttpURLConnection).apply {
                    setRequestProperty("User-Agent", "MotoNavCompanion/1.0")
                    connectTimeout = 4000
                    readTimeout = 4000
                }
                if (conn.responseCode == 200) {
                    val features = JSONObject(conn.inputStream.bufferedReader().readText()).optJSONArray("features") ?: JSONArray()
                    for (i in 0 until features.length()) {
                        val f = features.getJSONObject(i)
                        val coords = f.optJSONObject("geometry")?.optJSONArray("coordinates") ?: continue
                        val pLon = coords.optDouble(0, Double.NaN)
                        val pLat = coords.optDouble(1, Double.NaN)
                        if (pLat.isNaN() || pLon.isNaN()) continue
                        val props = f.optJSONObject("properties") ?: JSONObject()
                        val country = props.optString("countrycode", "IN")
                        if (country.isNotBlank() && !country.equals("IN", true)) continue

                        val key = "${String.format(Locale.US, "%.4f", pLat)},${String.format(Locale.US, "%.4f", pLon)}"
                        if (!seen.add(key)) continue

                        val name = props.optString("name", "").ifBlank { props.optString("street", q) }
                        val parts = listOfNotNull(
                            props.optString("street", "").takeIf { it.isNotBlank() && it != name },
                            props.optString("city", props.optString("district", "")).takeIf { it.isNotBlank() },
                            props.optString("state", "").takeIf { it.isNotBlank() }
                        )
                        val sub = parts.joinToString(", ")
                        val distKm = haversineKm(curLat, curLon, pLat, pLon)
                        combined.add(JSONObject().apply {
                            put("name", name)
                            put("sub", sub)
                            put("lat", pLat)
                            put("lon", pLon)
                            put("distKm", distKm)
                            put("dist", formatDistKm(distKm))
                        })
                    }
                }
            } catch (_: Throwable) {}

            if (combined.size < 6) {
                try {
                    val enc = URLEncoder.encode(q, "UTF-8")
                    val box = "${curLon - 0.6},${curLat - 0.6},${curLon + 0.6},${curLat + 0.6}"
                    val url = URL("https://nominatim.openstreetmap.org/search?format=jsonv2&countrycodes=in&limit=8&q=$enc&viewbox=$box")
                    val conn = (url.openConnection() as HttpURLConnection).apply {
                        setRequestProperty("User-Agent", "MotoNavCompanion/1.0")
                        connectTimeout = 4000
                        readTimeout = 4000
                    }
                    if (conn.responseCode == 200) {
                        val arr = JSONArray(conn.inputStream.bufferedReader().readText())
                        for (i in 0 until arr.length()) {
                            val o = arr.getJSONObject(i)
                            val pLat = o.optDouble("lat", Double.NaN)
                            val pLon = o.optDouble("lon", Double.NaN)
                            if (pLat.isNaN() || pLon.isNaN()) continue
                            val key = "${String.format(Locale.US, "%.4f", pLat)},${String.format(Locale.US, "%.4f", pLon)}"
                            if (!seen.add(key)) continue
                            val disp = o.optString("display_name", q)
                            val shortName = disp.substringBefore(",").trim().ifBlank { q }
                            val distKm = haversineKm(curLat, curLon, pLat, pLon)
                            combined.add(JSONObject().apply {
                                put("name", shortName)
                                put("sub", disp)
                                put("lat", pLat)
                                put("lon", pLon)
                                put("distKm", distKm)
                                put("dist", formatDistKm(distKm))
                            })
                        }
                    }
                } catch (_: Throwable) {}
            }

            combined.sortBy { it.optDouble("distKm", 9999.0) }

            runOnUiThread {
                suggestionsContainer.removeAllViews()
                if (combined.isEmpty() || searchInput.text.toString().trim().length < 2) {
                    suggestionsScroll.visibility = View.GONE
                    return@runOnUiThread
                }
                for (item in combined.take(12)) {
                    val name = item.optString("name", q)
                    val sub = item.optString("sub", "")
                    val dist = item.optString("dist", "")
                    val lat = item.optDouble("lat")
                    val lon = item.optDouble("lon")

                    val row = LinearLayout(this).apply {
                        orientation = LinearLayout.HORIZONTAL
                        gravity = Gravity.CENTER_VERTICAL
                        setPadding(dp(14), dp(10), dp(14), dp(10))
                        setOnClickListener {
                            suppressTextWatcher = true
                            searchInput.setText(name)
                            suppressTextWatcher = false
                            clearBtn.visibility = View.VISIBLE
                            hideSuggestions()
                            previewDirectionsTo(lat, lon, name)
                        }
                    }
                    val textCol = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
                    val t1 = TextView(this).apply {
                        text = "📍 $name"
                        setTextColor(Color.parseColor("#0F172A"))
                        textSize = 13.5f
                        typeface = Typeface.DEFAULT_BOLD
                    }
                    val t2 = TextView(this).apply {
                        text = sub
                        setTextColor(Color.parseColor("#64748B"))
                        textSize = 11f
                        maxLines = 1
                    }
                    textCol.addView(t1)
                    if (sub.isNotEmpty()) textCol.addView(t2)
                    row.addView(textCol, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))

                    val distTag = TextView(this).apply {
                        text = dist
                        setTextColor(Color.parseColor("#0284C7"))
                        textSize = 11.5f
                        typeface = Typeface.DEFAULT_BOLD
                        setPadding(dp(8), 0, 0, 0)
                    }
                    row.addView(distTag)
                    suggestionsContainer.addView(row)
                }
                suggestionsScroll.visibility = View.VISIBLE
            }
        }.start()
    }

    private fun searchNearbyLocalPoi(category: String, title: String) {
        startLiveLocationUpdates()
        val (lat, lon) = getCurrentBestCoords()

        Toast.makeText(this, "Searching $title within 12 km...", Toast.LENGTH_SHORT).show()

        Thread {
            val found = mutableListOf<JSONObject>()
            val seen = HashSet<String>()
            val pool = Executors.newCachedThreadPool()

            val overpassQuery = "[out:json][timeout:8];(node[\"amenity\"=\"$category\"](around:12000,$lat,$lon);way[\"amenity\"=\"$category\"](around:12000,$lat,$lon););out center 20;"
            val encOverpass = URLEncoder.encode(overpassQuery, "UTF-8")
            val mirrors = listOf(
                "https://overpass-api.de/api/interpreter?data=$encOverpass",
                "https://overpass.kumi.systems/api/interpreter?data=$encOverpass",
                "https://lz4.overpass-api.de/api/interpreter?data=$encOverpass"
            )

            val futures = mirrors.map { endpoint ->
                pool.submit<List<JSONObject>> {
                    val localList = mutableListOf<JSONObject>()
                    try {
                        val conn = (URL(endpoint).openConnection() as HttpURLConnection).apply {
                            setRequestProperty("User-Agent", "MotoNavCompanion/1.0")
                            connectTimeout = 4500
                            readTimeout = 4500
                        }
                        if (conn.responseCode == 200) {
                            val elements = JSONObject(conn.inputStream.bufferedReader().readText()).optJSONArray("elements") ?: JSONArray()
                            for (i in 0 until elements.length()) {
                                val el = elements.getJSONObject(i)
                                val tags = el.optJSONObject("tags") ?: JSONObject()
                                val center = el.optJSONObject("center")
                                val pLat = center?.optDouble("lat") ?: el.optDouble("lat", Double.NaN)
                                val pLon = center?.optDouble("lon") ?: el.optDouble("lon", Double.NaN)
                                if (pLat.isNaN() || pLon.isNaN()) continue
                                val dKm = haversineKm(lat, lon, pLat, pLon)
                                if (dKm > 15.0) continue

                                val rawName = tags.optString("name", "")
                                val brand = tags.optString("brand", tags.optString("operator", ""))
                                val name = when {
                                    rawName.isNotBlank() -> rawName
                                    brand.isNotBlank() -> "$brand ${title.removePrefix("Nearest ").removeSuffix("s")}"
                                    else -> title.removePrefix("Nearest ").removeSuffix("s")
                                }
                                val sub = listOfNotNull(
                                    tags.optString("addr:street", "").takeIf { it.isNotBlank() },
                                    tags.optString("addr:suburb", "").takeIf { it.isNotBlank() }
                                ).joinToString(", ").ifBlank { String.format(Locale.US, "%.4f, %.4f", pLat, pLon) }

                                localList.add(JSONObject().apply {
                                    put("name", name)
                                    put("sub", sub)
                                    put("lat", pLat)
                                    put("lon", pLon)
                                    put("distKm", dKm)
                                })
                            }
                        }
                    } catch (_: Throwable) {}
                    localList
                }
            }

            for (f in futures) {
                try {
                    for (item in f.get()) {
                        val key = "${String.format(Locale.US, "%.4f", item.optDouble("lat"))},${String.format(Locale.US, "%.4f", item.optDouble("lon"))}"
                        if (seen.add(key)) found.add(item)
                    }
                } catch (_: Throwable) {}
            }
            pool.shutdown()

            if (found.size < 3) {
                val qStr = when (category) {
                    "fuel" -> "petrol pump"
                    "atm" -> "atm"
                    "car_repair" -> "mechanic"
                    else -> "hospital"
                }
                try {
                    val enc = URLEncoder.encode(qStr, "UTF-8")
                    val box = "${lon - 0.12},${lat - 0.12},${lon + 0.12},${lat + 0.12}"
                    val url = URL("https://nominatim.openstreetmap.org/search?format=jsonv2&countrycodes=in&limit=10&q=$enc&viewbox=$box&bounded=1")
                    val conn = (url.openConnection() as HttpURLConnection).apply {
                        setRequestProperty("User-Agent", "MotoNavCompanion/1.0")
                        connectTimeout = 4500
                        readTimeout = 4500
                    }
                    if (conn.responseCode == 200) {
                        val arr = JSONArray(conn.inputStream.bufferedReader().readText())
                        for (i in 0 until arr.length()) {
                            val o = arr.getJSONObject(i)
                            val pLat = o.optDouble("lat", Double.NaN)
                            val pLon = o.optDouble("lon", Double.NaN)
                            if (pLat.isNaN() || pLon.isNaN()) continue
                            val dKm = haversineKm(lat, lon, pLat, pLon)
                            if (dKm > 15.0) continue
                            val key = "${String.format(Locale.US, "%.4f", pLat)},${String.format(Locale.US, "%.4f", pLon)}"
                            if (!seen.add(key)) continue
                            val disp = o.optString("display_name", title)
                            val shortName = disp.substringBefore(",").trim().ifBlank { title }
                            found.add(JSONObject().apply {
                                put("name", shortName)
                                put("sub", disp)
                                put("lat", pLat)
                                put("lon", pLon)
                                put("distKm", dKm)
                            })
                        }
                    }
                } catch (_: Throwable) {}
            }

            found.sortBy { it.optDouble("distKm", 999.0) }

            runOnUiThread {
                nearbyItemsList.removeAllViews()
                clearPoiMarkers()
                if (found.isEmpty()) {
                    Toast.makeText(this, "No $title found within 15 km.", Toast.LENGTH_LONG).show()
                    return@runOnUiThread
                }

                val pinList = mutableListOf<Pair<Double, Double>>()
                val bounds = LatLngBounds.Builder().include(LatLng(lat, lon))
                nearbyHeaderTitle.text = "$title (${found.size} near you)"
                for (item in found.take(10)) {
                    val name = item.optString("name", title)
                    val sub = item.optString("sub", "")
                    val pLat = item.optDouble("lat")
                    val pLon = item.optDouble("lon")
                    val dKm = item.optDouble("distKm", 0.0)
                    val distLabel = formatDistKm(dKm)

                    pinList.add(Pair(pLat, pLon))
                    val ll = LatLng(pLat, pLon)
                    bounds.include(ll)
                    if (mapplsStyleLoaded) {
                        mapplsMap?.addMarker(
                            MarkerOptions()
                                .position(ll)
                                .title("$name ($distLabel)")
                        )?.let { poiMarkers.add(it) }
                    }

                    val card = LinearLayout(this).apply {
                        orientation = LinearLayout.HORIZONTAL
                        gravity = Gravity.CENTER_VERTICAL
                        background = roundedBg(Color.parseColor("#F8FAFC"), 14, Color.parseColor("#E2E8F0"), 1)
                        setPadding(dp(12), dp(10), dp(10), dp(10))
                    }
                    val infoCol = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
                    val nTxt = TextView(this).apply {
                        text = "$name  •  $distLabel"
                        setTextColor(Color.parseColor("#0F172A"))
                        textSize = 13.5f
                        typeface = Typeface.DEFAULT_BOLD
                    }
                    val sTxt = TextView(this).apply {
                        text = sub
                        setTextColor(Color.parseColor("#64748B"))
                        textSize = 11f
                        maxLines = 1
                    }
                    infoCol.addView(nTxt)
                    if (sub.isNotEmpty()) infoCol.addView(sTxt)
                    card.addView(infoCol, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))

                    val dirBtn = Button(this).apply {
                        text = "Directions"
                        setTextColor(Color.WHITE)
                        textSize = 11.5f
                        typeface = Typeface.DEFAULT_BOLD
                        background = roundedBg(Color.parseColor("#00A8E8"), 10, null, 0)
                        setOnClickListener {
                            nearbySheetCard.visibility = View.GONE
                            clearPoiMarkers()
                            previewDirectionsTo(pLat, pLon, name)
                        }
                    }
                    card.addView(dirBtn, LinearLayout.LayoutParams(dp(92), dp(36)))

                    nearbyItemsList.addView(
                        card,
                        LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                            bottomMargin = dp(8)
                        }
                    )
                }
                smartTileMap.setPoiPins(pinList)
                nearbySheetCard.visibility = View.VISIBLE
                autoFollow = false
                recenterFab.background = roundedBg(Color.WHITE, 14, Color.parseColor("#CBD5E1"), 1)
                smartTileMap.setCenter(lat, lon, 14.5)
                if (mapplsStyleLoaded) {
                    try {
                        mapplsMap?.animateCamera(CameraUpdateFactory.newLatLngBounds(bounds.build(), 120, 260, 120, 320), 650)
                    } catch (_: Throwable) {}
                }
            }
        }.start()
    }

    private fun clearPoiMarkers() {
        smartTileMap.setPoiPins(emptyList())
        val map = mapplsMap ?: return
        for (m in poiMarkers) {
            map.removeMarker(m)
        }
        poiMarkers.clear()
    }

    private fun formatDistKm(dKm: Double): String {
        return if (dKm < 1.0) "${(dKm * 1000).toInt()} m" else String.format(Locale.US, "%.1f km", dKm)
    }

    private fun haversineKm(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Double {
        val results = FloatArray(1)
        Location.distanceBetween(lat1, lon1, lat2, lon2, results)
        return results[0] / 1000.0
    }

    private fun previewDirectionsTo(lat: Double, lon: Double, label: String) {
        safeStartBridgeService()
        smartTileMap.setDestinationPin(lat, lon)
        dirFromText.text = "● From: My Current Location"
        dirToText.text = "📍 To: $label"
        dirEtaDistText.text = "Calculating route..."
        MotoNavBridgeService.instance?.routeToCoordinates(lat, lon, label, autoStart = false)
    }

    private fun setHomeLocation() {
        val sp = getSharedPreferences(MotoNavBridgeService.PREFS_NAME, Context.MODE_PRIVATE)
        val (curLat, curLon) = getCurrentBestCoords()
        val lat = if (MotoNavBridgeService.selectedPinLat != 0.0) MotoNavBridgeService.selectedPinLat else curLat
        val lon = if (MotoNavBridgeService.selectedPinLon != 0.0) MotoNavBridgeService.selectedPinLon else curLon
        val lbl = MotoNavBridgeService.selectedPinLabel.ifBlank { "Home" }
        val obj = JSONObject().apply {
            put("lat", lat)
            put("lon", lon)
            put("label", lbl)
        }
        sp.edit().putString("place_Home", obj.toString()).apply()
        Toast.makeText(this, "Home saved!", Toast.LENGTH_SHORT).show()
    }

    private fun goHomeLocation() {
        val sp = getSharedPreferences(MotoNavBridgeService.PREFS_NAME, Context.MODE_PRIVATE)
        val raw = sp.getString("place_Home", "") ?: ""
        if (raw.isNotEmpty()) {
            val obj = JSONObject(raw)
            previewDirectionsTo(obj.getDouble("lat"), obj.getDouble("lon"), "Home: " + obj.optString("label", "Home"))
        } else {
            setHomeLocation()
        }
    }

    private fun shareSosWhatsApp() {
        val (lat, lon) = getCurrentBestCoords()
        val msg = "SOS / Live Bike Location from MotoNav: https://maps.google.com/?q=$lat,$lon"
        val url = "https://api.whatsapp.com/send?text=" + URLEncoder.encode(msg, "UTF-8")
        try {
            startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
        } catch (_: Exception) {}
    }

    private fun formatDuration(sec: Long): String {
        val hrs = sec / 3600L
        val mins = (sec % 3600L) / 60L
        val s = sec % 60L
        return if (hrs > 0) String.format(Locale.US, "%dh %02dm %02ds", hrs, mins, s)
        else String.format(Locale.US, "%02dm %02ds", mins, s)
    }

    private fun buildStatsTab(): ScrollView {
        val scroll = ScrollView(this).apply { setBackgroundColor(Color.parseColor("#0B1120")) }
        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14), dp(14), dp(14), dp(28))
        }
        val title = TextView(this).apply {
            text = "TRIP, JOURNEY & ELEVATION TELEMETRY"
            setTextColor(Color.parseColor("#38BDF8"))
            textSize = 18f
            typeface = Typeface.DEFAULT_BOLD
            setPadding(0, 0, 0, dp(10))
        }
        col.addView(title)

        val tripCard = makeSmartCard("TOTAL TRIP & CUMULATIVE JOURNEY")
        tripOverviewText = TextView(this).apply {
            setTextColor(Color.WHITE)
            textSize = 14.5f
            setLineSpacing(6f, 1.15f)
        }
        tripCard.addView(tripOverviewText)
        col.addView(tripCard)

        val journeyCard = makeSmartCard("ACTIVE JOURNEY & SPEED METRICS")
        journeyDetailText = TextView(this).apply {
            setTextColor(Color.parseColor("#E2E8F0"))
            textSize = 14f
            setLineSpacing(6f, 1.15f)
        }
        journeyCard.addView(journeyDetailText)
        col.addView(journeyCard)

        val elevCard = makeSmartCard("ELEVATION GAIN, LOSS & HEADING")
        elevationDetailText = TextView(this).apply {
            setTextColor(Color.parseColor("#4ADE80"))
            textSize = 14f
            setLineSpacing(6f, 1.15f)
        }
        elevCard.addView(elevationDetailText)
        col.addView(elevCard)

        val resetBtn = Button(this).apply {
            text = "Reset Trip & Journey Counters"
            setTextColor(Color.WHITE)
            textSize = 13f
            typeface = Typeface.DEFAULT_BOLD
            background = roundedBg(Color.parseColor("#DC2626"), 12, null, 0)
            setOnClickListener {
                MotoNavBridgeService.instance?.resetTripStats()
                Toast.makeText(this@MainActivity, "Trip & journey counters reset", Toast.LENGTH_SHORT).show()
            }
        }
        col.addView(resetBtn, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(44)))

        scroll.addView(col)
        return scroll
    }

    private fun buildSmartHudTab(): ScrollView {
        val scroll = ScrollView(this).apply { setBackgroundColor(Color.parseColor("#0B1120")) }
        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14), dp(14), dp(14), dp(28))
        }

        val headerCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = roundedBg(Color.parseColor("#111827"), 18, Color.parseColor("#1E293B"), 1)
            setPadding(dp(16), dp(14), dp(16), dp(14))
        }
        val hdrTitle = TextView(this).apply {
            text = "ROUND HUD SMART CONTROL"
            setTextColor(Color.parseColor("#38BDF8"))
            textSize = 18f
            typeface = Typeface.DEFAULT_BOLD
        }
        val hdrSub = TextView(this).apply {
            text = "ESP32 MTU-512 Sync • Trip & Elevation Mirror • Cluster Skins"
            setTextColor(Color.parseColor("#94A3B8"))
            textSize = 12f
        }
        headerCard.addView(hdrTitle)
        headerCard.addView(hdrSub)
        col.addView(headerCard, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
            bottomMargin = dp(12)
        })

        val bleCard = makeSmartCard("1. BLUETOOTH HUD CONNECTION & LIVE TELEMETRY")
        bleStatusText = TextView(this).apply {
            text = "Status: Idle"
            setTextColor(Color.parseColor("#4ADE80"))
            textSize = 14f
            typeface = Typeface.DEFAULT_BOLD
        }
        savedBleText = TextView(this).apply {
            text = "Saved HUD: None"
            setTextColor(Color.parseColor("#94A3B8"))
            textSize = 11.5f
            setPadding(0, dp(2), 0, dp(6))
        }
        hudTelemetryMirrorText = TextView(this).apply {
            text = "Trip: 0.00 km • Journey: 0.00 km • Elev: +0m / -0m"
            setTextColor(Color.parseColor("#F8FAFC"))
            textSize = 12f
            setPadding(0, 0, 0, dp(8))
        }
        bleCard.addView(bleStatusText)
        bleCard.addView(savedBleText)
        bleCard.addView(hudTelemetryMirrorText)

        val bleBtnRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        val scanBtn = Button(this).apply {
            text = "🔍 Scan ESP32"
            setTextColor(Color.WHITE)
            textSize = 12.5f
            typeface = Typeface.DEFAULT_BOLD
            background = roundedBg(Color.parseColor("#0284C7"), 12, null, 0)
            setOnClickListener {
                safeStartBridgeService()
                MotoNavBridgeService.instance?.startBleScan(clearOld = true)
            }
        }
        val forgetBtn = Button(this).apply {
            text = "Forget Saved"
            setTextColor(Color.parseColor("#FCA5A5"))
            textSize = 12f
            background = roundedBg(Color.parseColor("#1E293B"), 12, Color.parseColor("#475569"), 1)
            setOnClickListener { MotoNavBridgeService.instance?.forgetSavedBleDevice() }
        }
        bleBtnRow.addView(scanBtn, LinearLayout.LayoutParams(0, dp(40), 1f).apply { rightMargin = dp(8) })
        bleBtnRow.addView(forgetBtn, LinearLayout.LayoutParams(dp(116), dp(40)))
        bleCard.addView(bleBtnRow)

        bleDevicesContainer = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, dp(10), 0, dp(4))
        }
        bleCard.addView(bleDevicesContainer)
        col.addView(bleCard)

        val skinCard = makeSmartCard("2. ROUND HUD CLUSTER SKIN")
        val skinNames = listOf("Pulsar Blue", "Beeline Gold", "KTM Orange", "Ninja Green", "Ducati Red", "Stealth White")
        skinButtons = mutableListOf()
        for (rowIdx in 0..1) {
            val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            for (colIdx in 0..2) {
                val idx = rowIdx * 3 + colIdx
                val btn = TextView(this).apply {
                    text = skinNames[idx]
                    setTextColor(Color.WHITE)
                    textSize = 11.5f
                    typeface = Typeface.DEFAULT_BOLD
                    gravity = Gravity.CENTER
                    setPadding(dp(4), dp(10), dp(4), dp(10))
                    background = roundedBg(Color.parseColor("#0F172A"), 10, Color.parseColor("#334155"), 1)
                    setOnClickListener {
                        MotoNavBridgeService.instance?.saveSettings(
                            MotoNavBridgeService.speedLimitKmh,
                            MotoNavBridgeService.nightModeOverride,
                            MotoNavBridgeService.clock24h,
                            idx
                        )
                        updateSmartHudSelections()
                    }
                }
                skinButtons.add(btn)
                row.addView(btn, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                    if (colIdx < 2) rightMargin = dp(6)
                })
            }
            skinCard.addView(row, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = dp(6)
            })
        }
        col.addView(skinCard)

        val prefCard = makeSmartCard("3. SPEED ALERT, CLOCK & HUD THEME")
        val clockRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        clock12Btn = makeToggleChip("12-Hour AM/PM") {
            MotoNavBridgeService.instance?.saveSettings(
                MotoNavBridgeService.speedLimitKmh,
                MotoNavBridgeService.nightModeOverride,
                false,
                MotoNavBridgeService.clusterSkinIdx
            )
            updateSmartHudSelections()
        }
        clock24Btn = makeToggleChip("24-Hour Clock") {
            MotoNavBridgeService.instance?.saveSettings(
                MotoNavBridgeService.speedLimitKmh,
                MotoNavBridgeService.nightModeOverride,
                true,
                MotoNavBridgeService.clusterSkinIdx
            )
            updateSmartHudSelections()
        }
        clockRow.addView(clock12Btn, LinearLayout.LayoutParams(0, dp(38), 1f).apply { rightMargin = dp(6) })
        clockRow.addView(clock24Btn, LinearLayout.LayoutParams(0, dp(38), 1f))
        prefCard.addView(clockRow, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
            bottomMargin = dp(8)
        })

        val limits = listOf(60, 80, 100, 120)
        limitButtons = mutableListOf()
        val limitRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        limits.forEachIndexed { i, lim ->
            val b = makeToggleChip("$lim km/h") {
                MotoNavBridgeService.instance?.saveSettings(
                    lim,
                    MotoNavBridgeService.nightModeOverride,
                    MotoNavBridgeService.clock24h,
                    MotoNavBridgeService.clusterSkinIdx
                )
                updateSmartHudSelections()
            }
            limitButtons.add(b)
            limitRow.addView(b, LinearLayout.LayoutParams(0, dp(38), 1f).apply {
                if (i < limits.size - 1) rightMargin = dp(6)
            })
        }
        prefCard.addView(limitRow, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
            bottomMargin = dp(8)
        })

        val themeLabels = listOf("Auto Sunset", "Day Mode", "Night Mode")
        themeButtons = mutableListOf()
        val themeRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        themeLabels.forEachIndexed { idx, lbl ->
            val b = makeToggleChip(lbl) {
                MotoNavBridgeService.instance?.saveSettings(
                    MotoNavBridgeService.speedLimitKmh,
                    idx,
                    MotoNavBridgeService.clock24h,
                    MotoNavBridgeService.clusterSkinIdx
                )
                updateSmartHudSelections()
            }
            themeButtons.add(b)
            themeRow.addView(b, LinearLayout.LayoutParams(0, dp(38), 1f).apply {
                if (idx < themeLabels.size - 1) rightMargin = dp(6)
            })
        }
        prefCard.addView(themeRow)
        col.addView(prefCard)

        val srvCard = makeSmartCard("4. BIKE SERVICE INTERVALS (KM)")
        chainIntInput = makeNumberInput(MotoNavBridgeService.chainIntervalKm.toString())
        chainDoneInput = makeNumberInput(MotoNavBridgeService.chainDoneKm.toInt().toString())
        oilIntInput = makeNumberInput(MotoNavBridgeService.oilIntervalKm.toString())
        oilDoneInput = makeNumberInput(MotoNavBridgeService.oilDoneKm.toInt().toString())
        filterIntInput = makeNumberInput(MotoNavBridgeService.filterIntervalKm.toString())
        filterDoneInput = makeNumberInput(MotoNavBridgeService.filterDoneKm.toInt().toString())

        srvCard.addView(makeServiceRow("Chain Lube (Interval / Done)", chainIntInput, chainDoneInput))
        srvCard.addView(makeServiceRow("Engine Oil (Interval / Done)", oilIntInput, oilDoneInput))
        srvCard.addView(makeServiceRow("Air Filter (Interval / Done)", filterIntInput, filterDoneInput))

        val saveSrvBtn = Button(this).apply {
            text = "Sync Service Intervals to HUD"
            setTextColor(Color.WHITE)
            textSize = 13f
            typeface = Typeface.DEFAULT_BOLD
            background = roundedBg(Color.parseColor("#059669"), 12, null, 0)
            setOnClickListener {
                val cI = chainIntInput.text.toString().toIntOrNull() ?: 500
                val cD = chainDoneInput.text.toString().toDoubleOrNull() ?: 0.0
                val oI = oilIntInput.text.toString().toIntOrNull() ?: 3000
                val oD = oilDoneInput.text.toString().toDoubleOrNull() ?: 0.0
                val fI = filterIntInput.text.toString().toIntOrNull() ?: 6000
                val fD = filterDoneInput.text.toString().toDoubleOrNull() ?: 0.0
                MotoNavBridgeService.instance?.saveServiceConfig(cI, cD, oI, oD, fI, fD)
                Toast.makeText(this@MainActivity, "Service intervals synced to HUD!", Toast.LENGTH_SHORT).show()
            }
        }
        srvCard.addView(saveSrvBtn, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(42)).apply {
            topMargin = dp(8)
        })
        col.addView(srvCard)

        val sysCard = makeSmartCard("5. SYSTEM PERMISSIONS & LIVE PACKET")
        val permBtn = Button(this).apply {
            text = "Grant GPS, Bluetooth & Call Permissions"
            setTextColor(Color.WHITE)
            textSize = 12.5f
            background = roundedBg(Color.parseColor("#1E293B"), 12, Color.parseColor("#334155"), 1)
            setOnClickListener { requestAllPermissions() }
        }
        val notifBtn = Button(this).apply {
            text = "Enable WhatsApp & Music Notification Access"
            setTextColor(Color.WHITE)
            textSize = 12.5f
            background = roundedBg(Color.parseColor("#1E293B"), 12, Color.parseColor("#334155"), 1)
            setOnClickListener { startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)) }
        }
        lastPacketText = TextView(this).apply {
            text = "Packet: Waiting..."
            setTextColor(Color.parseColor("#38BDF8"))
            textSize = 10.5f
            typeface = Typeface.MONOSPACE
            background = roundedBg(Color.parseColor("#090D16"), 10, Color.parseColor("#1E293B"), 1)
            setPadding(dp(10), dp(8), dp(10), dp(8))
        }
        sysCard.addView(permBtn, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(42)).apply { bottomMargin = dp(8) })
        sysCard.addView(notifBtn, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(42)).apply { bottomMargin = dp(8) })
        sysCard.addView(lastPacketText)
        col.addView(sysCard)

        scroll.addView(col)
        updateSmartHudSelections()
        return scroll
    }

    private fun makeSmartCard(heading: String): LinearLayout {
        return LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = roundedBg(Color.parseColor("#111827"), 18, Color.parseColor("#1E293B"), 1)
            setPadding(dp(14), dp(14), dp(14), dp(14))
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = dp(12)
            }
            addView(TextView(this@MainActivity).apply {
                text = heading
                setTextColor(Color.parseColor("#94A3B8"))
                textSize = 11f
                typeface = Typeface.DEFAULT_BOLD
                setPadding(0, 0, 0, dp(8))
            })
        }
    }

    private fun makeToggleChip(label: String, onClick: () -> Unit): TextView {
        return TextView(this).apply {
            text = label
            setTextColor(Color.WHITE)
            textSize = 11.5f
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            background = roundedBg(Color.parseColor("#0F172A"), 10, Color.parseColor("#334155"), 1)
            setOnClickListener { onClick() }
        }
    }

    private fun makeNumberInput(initial: String): EditText {
        return EditText(this).apply {
            setText(initial)
            setTextColor(Color.WHITE)
            textSize = 12.5f
            gravity = Gravity.END
            inputType = InputType.TYPE_CLASS_NUMBER
            background = roundedBg(Color.parseColor("#0F172A"), 8, Color.parseColor("#334155"), 1)
            setPadding(dp(8), dp(6), dp(8), dp(6))
        }
    }

    private fun makeServiceRow(label: String, intBox: EditText, doneBox: EditText): LinearLayout {
        return LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(4), 0, dp(4))
            addView(TextView(this@MainActivity).apply {
                text = label
                setTextColor(Color.parseColor("#E2E8F0"))
                textSize = 12.5f
            }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
            addView(intBox, LinearLayout.LayoutParams(dp(68), dp(36)).apply { rightMargin = dp(6) })
            addView(doneBox, LinearLayout.LayoutParams(dp(68), dp(36)))
        }
    }

    private fun updateSmartHudSelections() {
        val activeBg = roundedBg(Color.parseColor("#0C4A6E"), 10, Color.parseColor("#38BDF8"), 2)
        val idleBg = roundedBg(Color.parseColor("#0F172A"), 10, Color.parseColor("#334155"), 1)

        skinButtons.forEachIndexed { i, b ->
            b.background = if (i == MotoNavBridgeService.clusterSkinIdx) activeBg else idleBg
        }
        clock12Btn.background = if (!MotoNavBridgeService.clock24h) activeBg else idleBg
        clock24Btn.background = if (MotoNavBridgeService.clock24h) activeBg else idleBg

        val limits = listOf(60, 80, 100, 120)
        limitButtons.forEachIndexed { i, b ->
            b.background = if (limits[i] == MotoNavBridgeService.speedLimitKmh) activeBg else idleBg
        }
        themeButtons.forEachIndexed { i, b ->
            b.background = if (i == MotoNavBridgeService.nightModeOverride) activeBg else idleBg
        }
    }

    private fun buildBottomNavBar(): LinearLayout {
        val bar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setBackgroundColor(Color.WHITE)
            elevation = dp(10).toFloat()
        }
        fun navBtn(label: String, onClick: () -> Unit): TextView {
            return TextView(this).apply {
                text = label
                setTextColor(Color.parseColor("#0F172A"))
                textSize = 12.5f
                typeface = Typeface.DEFAULT_BOLD
                gravity = Gravity.CENTER
                setOnClickListener { onClick() }
            }
        }
        bar.addView(navBtn("🗺️ Map") {
            mapPageContainer.visibility = View.VISIBLE
            statsPageScroll.visibility = View.GONE
            hudPageScroll.visibility = View.GONE
        }, LinearLayout.LayoutParams(0, dp(60), 1f))

        bar.addView(navBtn("📊 Trips") {
            mapPageContainer.visibility = View.GONE
            statsPageScroll.visibility = View.VISIBLE
            hudPageScroll.visibility = View.GONE
        }, LinearLayout.LayoutParams(0, dp(60), 1f))

        bar.addView(navBtn("🏍️ Round HUD") {
            mapPageContainer.visibility = View.GONE
            statsPageScroll.visibility = View.GONE
            hudPageScroll.visibility = View.VISIBLE
            updateSmartHudSelections()
        }, LinearLayout.LayoutParams(0, dp(60), 1f))

        return FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, dp(60), Gravity.BOTTOM).let { lp ->
            bar.layoutParams = lp
            bar
        }
    }

    private fun startTelemetryLoop() {
        val dateFmt = SimpleDateFormat("EEE dd MMM", Locale.US)

        handler.post(object : Runnable {
            override fun run() {
                val now = Date()
                val timeFmt = if (MotoNavBridgeService.clock24h) {
                    SimpleDateFormat("HH:mm", Locale.US)
                } else {
                    SimpleDateFormat("hh:mm a", Locale.US)
                }
                clockText.text = timeFmt.format(now)
                dateWeatherText.text = "${dateFmt.format(now).uppercase()} • ${MotoNavBridgeService.weatherSummary}"

                val spd = MotoNavBridgeService.liveSpeedKmh
                speedText.text = spd.toString()
                speedBadge.background = roundedBg(
                    if (spd > MotoNavBridgeService.speedLimitKmh) Color.parseColor("#FEF2F2") else Color.WHITE,
                    30,
                    if (spd > MotoNavBridgeService.speedLimitKmh) Color.parseColor("#DC2626") else Color.parseColor("#00A8E8"),
                    4
                )

                val tripKm = MotoNavBridgeService.tripDistanceMeters / 1000.0
                val totalJourneyKm = MotoNavBridgeService.totalJourneyMeters / 1000.0
                val activeJourneyKm = MotoNavBridgeService.activeJourneyMeters / 1000.0
                val avgSpd = if (MotoNavBridgeService.movingTimeSeconds > 5L) {
                    ((tripKm / (MotoNavBridgeService.movingTimeSeconds / 3600.0))).toInt()
                } else 0
                val journeyAvgSpd = if (MotoNavBridgeService.activeJourneySeconds > 5L) {
                    ((activeJourneyKm / (MotoNavBridgeService.activeJourneySeconds / 3600.0))).toInt()
                } else 0

                tripOverviewText.text = String.format(
                    Locale.US,
                    "Total Distance Covered: %.2f km\nTotal Journey Odometer: %.2f km\nTotal Duration: %s\nMoving Time: %s",
                    tripKm,
                    totalJourneyKm,
                    formatDuration(MotoNavBridgeService.totalDurationSeconds),
                    formatDuration(MotoNavBridgeService.movingTimeSeconds)
                )

                journeyDetailText.text = String.format(
                    Locale.US,
                    "Current Speed: %d km/h (Limit %d km/h)\nMax Speed: %d km/h  •  Avg Speed: %d km/h\nActive Route Distance: %.2f km\nActive Route Duration: %s  •  Route Max: %d km/h (Avg %d km/h)",
                    spd,
                    MotoNavBridgeService.speedLimitKmh,
                    MotoNavBridgeService.maxSpeedKmh,
                    avgSpd,
                    activeJourneyKm,
                    formatDuration(MotoNavBridgeService.activeJourneySeconds),
                    MotoNavBridgeService.activeJourneyMaxSpeedKmh,
                    journeyAvgSpd
                )

                elevationDetailText.text = String.format(
                    Locale.US,
                    "Elevation Gain: +%d m  •  Elevation Loss: -%d m\nCurrent Altitude: %d m  •  GPS Accuracy: %d m\nFront Heading: %s (%d°)",
                    MotoNavBridgeService.elevationGainMeters.toInt(),
                    MotoNavBridgeService.elevationLossMeters.toInt(),
                    MotoNavBridgeService.liveAltMeters,
                    MotoNavBridgeService.liveAccuracyMeters,
                    compassCardinal(currentHeadingDeg),
                    currentHeadingDeg.toInt()
                )

                bleStatusText.text = "Status: ${MotoNavBridgeService.statusText}"
                savedBleText.text = if (MotoNavBridgeService.savedBleAddress.isNotBlank()) {
                    "Saved HUD: ${MotoNavBridgeService.savedBleAddress} (Auto-Connect ON)"
                } else {
                    "Saved HUD: None"
                }
                hudTelemetryMirrorText.text = String.format(
                    Locale.US,
                    "Trip: %.2f km • Journey: %.2f km • Max %d / Avg %d km/h • Elev +%dm / -%dm",
                    tripKm,
                    totalJourneyKm,
                    MotoNavBridgeService.maxSpeedKmh,
                    avgSpd,
                    MotoNavBridgeService.elevationGainMeters.toInt(),
                    MotoNavBridgeService.elevationLossMeters.toInt()
                )
                lastPacketText.text = "TX: ${MotoNavBridgeService.lastSentJson}"
                refreshBleList()

                if (MotoNavBridgeService.isRouteActive) {
                    topSearchCard.visibility = View.GONE
                    holdSelectCard.visibility = View.GONE
                    activeTurnBanner.visibility = View.VISIBLE
                    idleBottomCard.visibility = View.GONE
                    directionsPreviewCard.visibility = View.GONE
                    activeNavCard.visibility = View.VISIBLE

                    val parts = MotoNavBridgeService.nextTurnBanner.split("•")
                    bannerDistText.text = parts.getOrNull(0)?.trim() ?: "Follow Route"
                    bannerRoadText.text = parts.getOrNull(1)?.trim() ?: MotoNavBridgeService.routeSummaryTitle
                    activeEtaText.text = MotoNavBridgeService.etaSummary.ifBlank { MotoNavBridgeService.navStatusText }
                    activeRouteNameText.text = "${MotoNavBridgeService.routeSummaryTitle} • HUD: ${MotoNavBridgeService.statusText}"
                } else if (MotoNavBridgeService.isRoutePreview) {
                    topSearchCard.visibility = View.VISIBLE
                    holdSelectCard.visibility = View.GONE
                    activeTurnBanner.visibility = View.GONE
                    idleBottomCard.visibility = View.GONE
                    directionsPreviewCard.visibility = View.VISIBLE
                    activeNavCard.visibility = View.GONE

                    dirToText.text = "📍 To: ${MotoNavBridgeService.routeSummaryTitle.ifBlank { "Destination" }}"
                    dirEtaDistText.text = MotoNavBridgeService.etaSummary.ifBlank { "Route Ready" }
                } else {
                    topSearchCard.visibility = View.VISIBLE
                    activeTurnBanner.visibility = View.GONE
                    idleBottomCard.visibility = View.VISIBLE
                    directionsPreviewCard.visibility = View.GONE
                    activeNavCard.visibility = View.GONE

                    val (lat, lon) = getCurrentBestCoords()
                    if (!idleTitleText.text.startsWith("📍 You Are")) {
                        idleTitleText.text = "Heading ${compassCardinal(currentHeadingDeg)} (${currentHeadingDeg.toInt()}°)"
                        idleSubText.text = String.format(
                            Locale.US,
                            "GPS: %.4f, %.4f (%dm) • HUD: %s",
                            lat, lon, MotoNavBridgeService.liveAccuracyMeters, MotoNavBridgeService.statusText
                        )
                    }
                }

                syncRoutePolylineOnMap()
                handler.postDelayed(this, 1000L)
            }
        })
    }

    private fun refreshBleList() {
        val devs = MotoNavBridgeService.discoveredDevices.values.toList()
        if (devs.isEmpty()) return
        bleDevicesContainer.removeAllViews()
        for (obj in devs) {
            val name = obj.optString("name", "ESP32")
            val addr = obj.optString("address", "")
            val rssi = obj.optInt("rssi", 0)
            val isConn = addr == MotoNavBridgeService.connectedDeviceAddress
            val btn = Button(this).apply {
                text = if (isConn) "✓ Connected: $name ($addr)" else "Connect: $name ($addr • ${rssi}dBm)"
                setTextColor(Color.WHITE)
                textSize = 12f
                background = roundedBg(if (isConn) Color.parseColor("#059669") else Color.parseColor("#1E293B"), 10, null, 0)
                setOnClickListener { MotoNavBridgeService.instance?.connectToDeviceAddress(addr) }
            }
            bleDevicesContainer.addView(
                btn,
                LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                    bottomMargin = dp(6)
                }
            )
        }
    }

    override fun onMapReady(map: MapplsMap) {
        this.mapplsMap = map
        map.uiSettings?.apply {
            isCompassEnabled = false
            isLogoEnabled = true
        }
        map.addOnCameraMoveStartedListener { reason ->
            if (reason == MapplsMap.OnCameraMoveStartedListener.REASON_API_GESTURE) {
                autoFollow = false
                recenterFab.background = roundedBg(Color.WHITE, 14, Color.parseColor("#CBD5E1"), 1)
            }
        }
        map.addOnMapLongClickListener { point ->
            hideSuggestions()
            pendingHoldLat = point.latitude
            pendingHoldLon = point.longitude
            smartTileMap.setDestinationPin(point.latitude, point.longitude)
            holdCoordsText.text = String.format(Locale.US, "Selected: %.5f, %.5f", point.latitude, point.longitude)
            holdSelectCard.visibility = View.VISIBLE
            true
        }
        map.addOnMapClickListener { _ ->
            hideSuggestions()
            holdSelectCard.visibility = View.GONE
            false
        }

        map.getStyle { style ->
            mapplsStyleLoaded = true
            mapView.visibility = View.VISIBLE
            enableLocationPuck(style)
            val (lat, lon) = getCurrentBestCoords()
            if (lat != 0.0 && lon != 0.0) {
                updateUserMarker(lat, lon)
                zoomToLocation(lat, lon, 17.5, if (is3DTilt) 50.0 else 0.0, currentHeadingDeg.toDouble())
            }
        }
    }

    override fun onMapError(errorCode: Int, errorMessage: String?) {
        mapplsStyleLoaded = false
        mapView.visibility = View.GONE
    }

    @SuppressLint("MissingPermission")
    private fun enableLocationPuck(style: Style) {
        val map = mapplsMap ?: return
        if (!hasLocationPermission()) return
        try {
            val options = LocationComponentActivationOptions.builder(this, style)
                .useDefaultLocationEngine(true)
                .build()
            map.locationComponent.apply {
                activateLocationComponent(options)
                isLocationComponentEnabled = true
                cameraMode = CameraMode.TRACKING_GPS
                renderMode = RenderMode.GPS
            }
        } catch (_: Throwable) {}
    }

    private fun syncRoutePolylineOnMap() {
        val polyJson = MotoNavBridgeService.activeRoutePolylineJson
        if (polyJson.isNotEmpty() && polyJson != lastPolyStr) {
            try {
                val arr = JSONArray(polyJson)
                if (arr.length() > 1) {
                    val pts = ArrayList<LatLng>(arr.length())
                    val tilePts = ArrayList<Pair<Double, Double>>(arr.length())
                    val bounds = LatLngBounds.Builder()
                    for (i in 0 until arr.length()) {
                        val pair = arr.getJSONArray(i)
                        val pLat = pair.getDouble(0)
                        val pLon = pair.getDouble(1)
                        val ll = LatLng(pLat, pLon)
                        pts.add(ll)
                        tilePts.add(Pair(pLat, pLon))
                        bounds.include(ll)
                    }
                    smartTileMap.setRoutePoints(tilePts)
                    smartTileMap.setDestinationPin(tilePts.last().first, tilePts.last().second)

                    val map = mapplsMap
                    if (map != null && mapplsStyleLoaded) {
                        clearRouteVisuals()
                        activePolyline = map.addPolyline(
                            PolylineOptions()
                                .addAll(pts)
                                .color(Color.parseColor("#00A8E8"))
                                .width(8f)
                        )
                        destMarker = map.addMarker(
                            MarkerOptions()
                                .position(pts.last())
                                .title(MotoNavBridgeService.routeSummaryTitle)
                        )
                        map.animateCamera(CameraUpdateFactory.newLatLngBounds(bounds.build(), 120, 260, 120, 320), 750)
                    }
                    lastPolyStr = polyJson
                    autoFollow = false
                    recenterFab.background = roundedBg(Color.WHITE, 14, Color.parseColor("#CBD5E1"), 1)
                    val mid = tilePts[tilePts.size / 2]
                    smartTileMap.setCenter(mid.first, mid.second, 13.5)
                } else if (arr.length() == 0) {
                    clearRouteVisuals()
                }
            } catch (_: Throwable) {}
        }
    }

    private fun clearRouteVisuals() {
        smartTileMap.setRoutePoints(emptyList())
        smartTileMap.clearDestinationPin()
        val map = mapplsMap
        if (map != null) {
            activePolyline?.let { map.removePolyline(it) }
            destMarker?.let { map.removeMarker(it) }
        }
        activePolyline = null
        destMarker = null
        lastPolyStr = ""
    }

    private fun makeChip(label: String, bgHex: String, textHex: String, borderHex: String, onClick: () -> Unit): TextView {
        return TextView(this).apply {
            text = label
            setTextColor(Color.parseColor(textHex))
            textSize = 12f
            typeface = Typeface.DEFAULT_BOLD
            background = roundedBg(Color.parseColor(bgHex), 20, Color.parseColor(borderHex), 1)
            setPadding(dp(12), dp(7), dp(12), dp(7))
            setOnClickListener { onClick() }
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                rightMargin = dp(7)
            }
        }
    }

    private fun makeLabeledFab(icon: String, sub: String, onClick: () -> Unit): LinearLayout {
        return LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            background = roundedBg(Color.WHITE, 14, Color.parseColor("#CBD5E1"), 1)
            elevation = dp(6).toFloat()
            setPadding(dp(4), dp(4), dp(4), dp(4))
            setOnClickListener { onClick() }
            layoutParams = LinearLayout.LayoutParams(dp(50), dp(50)).apply {
                bottomMargin = dp(8)
            }
            addView(TextView(this@MainActivity).apply {
                text = icon
                textSize = 16f
                gravity = Gravity.CENTER
            })
            addView(TextView(this@MainActivity).apply {
                text = sub
                setTextColor(Color.parseColor("#0284C7"))
                textSize = 9f
                typeface = Typeface.DEFAULT_BOLD
                gravity = Gravity.CENTER
            })
        }
    }

    private fun roundedBg(fillColor: Int, radiusDp: Int, strokeColor: Int?, strokeWidthDp: Int): GradientDrawable {
        return GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            setColor(fillColor)
            cornerRadius = dp(radiusDp).toFloat()
            if (strokeColor != null && strokeWidthDp > 0) {
                setStroke(dp(strokeWidthDp), strokeColor)
            }
        }
    }

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

    private fun hideKeyboard() {
        val imm = getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
        imm?.hideSoftInputFromWindow(searchInput.windowToken, 0)
    }

    private fun hasLocationPermission(): Boolean {
        return ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED ||
               ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED
    }

    private fun safeStartBridgeService() {
        try {
            val intent = Intent(this, MotoNavBridgeService::class.java)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                startForegroundService(intent)
            } else {
                startService(intent)
            }
        } catch (_: Throwable) {}
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (hasLocationPermission()) {
            startLiveLocationUpdates()
            safeStartBridgeService()
            recenterOnMyLocation()
            mapplsMap?.getStyle { style -> enableLocationPuck(style) }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleIncomingShareIntent(intent)
    }

    private fun handleIncomingShareIntent(intent: Intent?) {
        if (intent?.action == Intent.ACTION_SEND && intent.type == "text/plain") {
            val sharedText = intent.getStringExtra(Intent.EXTRA_TEXT) ?: return
            val cleanQuery = sharedText.lines()
                .firstOrNull { it.isNotBlank() && !it.startsWith("http") }
                ?.trim() ?: sharedText
            handler.postDelayed({
                MotoNavBridgeService.instance?.planFromToRoute("My Location", cleanQuery)
            }, 900L)
        }
    }

    private fun requestAllPermissions() {
        val perms = mutableListOf(
            Manifest.permission.ACCESS_FINE_LOCATION,
            Manifest.permission.ACCESS_COARSE_LOCATION,
            Manifest.permission.READ_PHONE_STATE,
            Manifest.permission.READ_CALL_LOG,
            Manifest.permission.READ_CONTACTS,
            Manifest.permission.ANSWER_PHONE_CALLS,
            Manifest.permission.SEND_SMS
        )
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            perms.add(Manifest.permission.BLUETOOTH_SCAN)
            perms.add(Manifest.permission.BLUETOOTH_CONNECT)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            perms.add(Manifest.permission.POST_NOTIFICATIONS)
        }
        ActivityCompat.requestPermissions(this, perms.toTypedArray(), 101)
    }

    override fun onStart() {
        super.onStart()
        mapView.onStart()
    }

    override fun onResume() {
        super.onResume()
        mapView.onResume()
        startLiveLocationUpdates()
        sensorManager?.getDefaultSensor(Sensor.TYPE_ROTATION_VECTOR)?.let {
            sensorManager?.registerListener(this, it, SensorManager.SENSOR_DELAY_UI)
        }
    }

    override fun onPause() {
        try { locationManager?.removeUpdates(gpsListener) } catch (_: Throwable) {}
        try { sensorManager?.unregisterListener(this) } catch (_: Throwable) {}
        mapView.onPause()
        super.onPause()
    }

    override fun onStop() {
        mapView.onStop()
        super.onStop()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        mapView.onSaveInstanceState(outState)
    }

    override fun onLowMemory() {
        super.onLowMemory()
        mapView.onLowMemory()
    }

    override fun onDestroy() {
        try { locationManager?.removeUpdates(gpsListener) } catch (_: Throwable) {}
        mapView.onDestroy()
        super.onDestroy()
    }

    private class SmartTileMapView(context: Context) : View(context) {
        private var centerLat = 22.5726
        private var centerLon = 88.3639
        private var zoom = 16.5
        private var layerMode = 0
        private var tilt3D = true

        private var userLat: Double? = null
        private var userLon: Double? = null
        private var headingDeg = 0f
        private var displayHeadingDeg = 0f

        private var destLat: Double? = null
        private var destLon: Double? = null
        private var routePts: List<Pair<Double, Double>> = emptyList()
        private var poiPts: List<Pair<Double, Double>> = emptyList()

        var onSingleTap: ((Double, Double) -> Unit)? = null
        var onPressAndHold: ((Double, Double) -> Unit)? = null
        var onUserPanned: (() -> Unit)? = null

        private val tileCache = object : LruCache<String, Bitmap>(320) {}
        private val inFlight = ConcurrentHashMap<String, Boolean>()
        private val tilePool = Executors.newFixedThreadPool(8)
        private val holdHandler = Handler(Looper.getMainLooper())
        private var holdRunnable: Runnable? = null
        private var triggeredLongHold = false

        private val scroller = OverScroller(context)
        private var velocityTracker: VelocityTracker? = null
        private var lastFlingX = 0
        private var lastFlingY = 0

        private var lastTouchX = 0f
        private var lastTouchY = 0f
        private var downX = 0f
        private var downY = 0f
        private var initialPinchDist = 0f

        private val tilePaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        private val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val horizonFadePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#660F172A")
            style = Paint.Style.FILL
        }
        private val routePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#00A8E8")
            strokeWidth = 13f
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
        }
        private val conePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#440284C7")
            style = Paint.Style.FILL
        }
        private val userDotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#0284C7")
            style = Paint.Style.FILL
        }
        private val userBorderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            strokeWidth = 5f
            style = Paint.Style.STROKE
        }
        private val destPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#DC2626") }
        private val poiPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#EA580C") }

        init {
            setLayerType(LAYER_TYPE_HARDWARE, null)
        }

        fun setCenter(lat: Double, lon: Double, z: Double) {
            scroller.forceFinished(true)
            centerLat = lat
            centerLon = lon
            zoom = z.coerceIn(4.0, 18.0)
            postInvalidateOnAnimation()
        }

        fun setUserLocation(lat: Double, lon: Double, heading: Float) {
            userLat = lat
            userLon = lon
            headingDeg = heading
            postInvalidateOnAnimation()
        }

        fun setHeading(heading: Float) {
            headingDeg = heading
            postInvalidateOnAnimation()
        }

        fun setLayerMode(mode: Int) {
            layerMode = mode
            tileCache.evictAll()
            postInvalidateOnAnimation()
        }

        fun set3DMode(is3D: Boolean) {
            tilt3D = is3D
            postInvalidateOnAnimation()
        }

        fun setDestinationPin(lat: Double, lon: Double) {
            destLat = lat
            destLon = lon
            postInvalidateOnAnimation()
        }

        fun clearDestinationPin() {
            destLat = null
            destLon = null
            postInvalidateOnAnimation()
        }

        fun setRoutePoints(pts: List<Pair<Double, Double>>) {
            routePts = pts
            postInvalidateOnAnimation()
        }

        fun setPoiPins(pts: List<Pair<Double, Double>>) {
            poiPts = pts
            postInvalidateOnAnimation()
        }

        override fun computeScroll() {
            if (scroller.computeScrollOffset()) {
                val dx = (scroller.currX - lastFlingX).toFloat()
                val dy = (scroller.currY - lastFlingY).toFloat()
                lastFlingX = scroller.currX
                lastFlingY = scroller.currY
                val zInt = zoom.toInt().coerceIn(3, 18)
                val tilePx = 256.0 * 2.0.pow(zoom - zInt)
                val newTx = lonToTileX(centerLon, zInt) - dx / tilePx
                val newTy = latToTileY(centerLat, zInt) - dy / tilePx
                centerLon = tileXToLon(newTx, zInt)
                centerLat = tileYToLat(newTy, zInt)
                postInvalidateOnAnimation()
            }
        }

        private fun lonToTileX(lon: Double, z: Int): Double = (lon + 180.0) / 360.0 * (1 shl z)
        private fun latToTileY(lat: Double, z: Int): Double {
            val rad = Math.toRadians(lat.coerceIn(-85.0, 85.0))
            return (1.0 - ln(tan(rad) + 1.0 / cos(rad)) / Math.PI) / 2.0 * (1 shl z)
        }

        private fun tileXToLon(tx: Double, z: Int): Double = tx / (1 shl z) * 360.0 - 180.0
        private fun tileYToLat(ty: Double, z: Int): Double {
            val n = Math.PI - 2.0 * Math.PI * ty / (1 shl z)
            return Math.toDegrees(atan2(0.5 * (Math.exp(n) - Math.exp(-n)), 1.0))
        }

        private fun tileUrlFor(z: Int, x: Int, y: Int): String {
            return when (layerMode) {
                1 -> "https://server.arcgisonline.com/ArcGIS/rest/services/World_Imagery/MapServer/tile/$z/$y/$x"
                2 -> "https://tile.opentopomap.org/$z/$x/$y.png"
                3 -> "https://a.basemaps.cartocdn.com/dark_all/$z/$x/$y.png"
                else -> "https://a.tile.openstreetmap.org/$z/$x/$y.png"
            }
        }

        private fun getOrFetchTile(z: Int, x: Int, y: Int): Bitmap? {
            val maxT = 1 shl z
            val wx = ((x % maxT) + maxT) % maxT
            if (y < 0 || y >= maxT) return null
            val key = "$layerMode/$z/$wx/$y"
            tileCache.get(key)?.let { return it }
            if (inFlight.putIfAbsent(key, true) == null) {
                tilePool.execute {
                    try {
                        val url = URL(tileUrlFor(z, wx, y))
                        val conn = (url.openConnection() as HttpURLConnection).apply {
                            setRequestProperty("User-Agent", "MotoNavCompanion/1.0")
                            connectTimeout = 3500
                            readTimeout = 3500
                        }
                        if (conn.responseCode == 200) {
                            val bmp = BitmapFactory.decodeStream(conn.inputStream)
                            if (bmp != null) {
                                tileCache.put(key, bmp)
                                postInvalidateOnAnimation()
                            }
                        }
                    } catch (_: Throwable) {
                    } finally {
                        inFlight.remove(key)
                    }
                }
            }
            return null
        }

        private fun projectX(x: Float, y: Float): Float {
            if (!tilt3D || height <= 0) return x
            val factor = (y / height.toFloat()).coerceIn(0f, 1f)
            val widthScale = 0.72f + 0.28f * factor
            return width / 2f + (x - width / 2f) * widthScale
        }

        private fun projectY(y: Float): Float {
            if (!tilt3D || height <= 0) return y
            val norm = (y / height.toFloat()).coerceIn(0f, 1f)
            val curved = norm.toDouble().pow(1.28).toFloat()
            return height * (0.14f + 0.86f * curved)
        }

        private fun unprojectX(px: Float, py: Float): Float {
            if (!tilt3D || height <= 0) return px
            val norm = ((py - height * 0.14f) / (height * 0.86f)).coerceIn(0.01f, 1f)
            val factor = norm.toDouble().pow(1.0 / 1.28).toFloat()
            val widthScale = 0.72f + 0.28f * factor
            return width / 2f + (px - width / 2f) / widthScale
        }

        private fun unprojectY(py: Float): Float {
            if (!tilt3D || height <= 0) return py
            val norm = ((py - height * 0.14f) / (height * 0.86f)).coerceIn(0f, 1f)
            val origNorm = norm.toDouble().pow(1.0 / 1.28).toFloat()
            return origNorm * height
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            if (width <= 0 || height <= 0) return

            var diff = headingDeg - displayHeadingDeg
            while (diff < -180f) diff += 360f
            while (diff > 180f) diff -= 360f
            if (abs(diff) > 0.4f) {
                displayHeadingDeg = (displayHeadingDeg + diff * 0.25f + 360f) % 360f
                postInvalidateOnAnimation()
            } else {
                displayHeadingDeg = headingDeg
            }

            bgPaint.color = if (layerMode == 3) Color.parseColor("#0F172A") else Color.parseColor("#E2E8F0")
            canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), bgPaint)

            val zInt = zoom.toInt().coerceIn(3, 18)
            val tilePx = (256.0 * 2.0.pow(zoom - zInt)).toFloat()
            val centerTx = lonToTileX(centerLon, zInt)
            val centerTy = latToTileY(centerLat, zInt)

            val cols = (width / tilePx).toInt() + 4
            val rows = (height / tilePx).toInt() + 4
            val startX = centerTx.toInt() - cols / 2
            val startY = centerTy.toInt() - rows / 2

            for (tx in startX..(startX + cols)) {
                for (ty in startY..(startY + rows)) {
                    val left = (width / 2.0 + (tx - centerTx) * tilePx).toFloat()
                    val top = (height / 2.0 + (ty - centerTy) * tilePx).toFloat()
                    val dst = RectF(left, top, left + tilePx + 1f, top + tilePx + 1f)
                    val bmp = getOrFetchTile(zInt, tx, ty)
                    if (bmp != null) {
                        canvas.drawBitmap(bmp, null, dst, tilePaint)
                    } else if (zInt > 4) {
                        val maxT = 1 shl (zInt - 1)
                        val pwx = (((tx shr 1) % maxT) + maxT) % maxT
                        val pty = ty shr 1
                        val parentBmp = tileCache.get("$layerMode/${zInt - 1}/$pwx/$pty")
                        if (parentBmp != null) {
                            val half = parentBmp.width / 2
                            val sx = (tx and 1) * half
                            val sy = (ty and 1) * half
                            val srcRect = Rect(sx, sy, sx + half, sy + half)
                            canvas.drawBitmap(parentBmp, srcRect, dst, tilePaint)
                        }
                    }
                }
            }

            if (tilt3D) {
                canvas.drawRect(0f, 0f, width.toFloat(), height * 0.14f, horizonFadePaint)
            }

            fun toScreenX(lon: Double, rawY: Float): Float {
                val x = (width / 2.0 + (lonToTileX(lon, zInt) - centerTx) * tilePx).toFloat()
                return projectX(x, rawY)
            }

            if (routePts.size > 1) {
                val path = Path()
                routePts.forEachIndexed { idx, pt ->
                    val rawY = (height / 2.0 + (latToTileY(pt.first, zInt) - centerTy) * tilePx).toFloat()
                    val sx = toScreenX(pt.second, rawY)
                    val sy = projectY(rawY)
                    if (idx == 0) path.moveTo(sx, sy) else path.lineTo(sx, sy)
                }
                canvas.drawPath(path, routePaint)
            }

            for (pt in poiPts) {
                val rawY = (height / 2.0 + (latToTileY(pt.first, zInt) - centerTy) * tilePx).toFloat()
                val px = toScreenX(pt.second, rawY)
                val py = projectY(rawY)
                canvas.drawCircle(px, py, 14f, poiPaint)
                canvas.drawCircle(px, py, 14f, userBorderPaint)
            }

            val dLat = destLat
            val dLon = destLon
            if (dLat != null && dLon != null) {
                val rawY = (height / 2.0 + (latToTileY(dLat, zInt) - centerTy) * tilePx).toFloat()
                val dx = toScreenX(dLon, rawY)
                val dy = projectY(rawY)
                canvas.drawCircle(dx, dy, 18f, destPaint)
                canvas.drawCircle(dx, dy, 18f, userBorderPaint)
            }

            val uLat = userLat ?: centerLat
            val uLon = userLon ?: centerLon
            val uRawY = (height / 2.0 + (latToTileY(uLat, zInt) - centerTy) * tilePx).toFloat()
            val ux = toScreenX(uLon, uRawY)
            val uy = projectY(uRawY)

            canvas.save()
            canvas.translate(ux, uy)
            canvas.rotate(displayHeadingDeg)

            val cone = Path().apply {
                moveTo(0f, 0f)
                lineTo(-42f, -95f)
                lineTo(42f, -95f)
                close()
            }
            canvas.drawPath(cone, conePaint)

            canvas.drawCircle(0f, 0f, 20f, userDotPaint)
            canvas.drawCircle(0f, 0f, 20f, userBorderPaint)
            val arrow = Path().apply {
                moveTo(0f, -13f)
                lineTo(-9f, 7f)
                lineTo(0f, 2f)
                lineTo(9f, 7f)
                close()
            }
            val arrowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE }
            canvas.drawPath(arrow, arrowPaint)
            canvas.restore()
        }

        private fun screenToLatLon(sx: Float, sy: Float, zInt: Int, tilePx: Double): Pair<Double, Double> {
            val origY = unprojectY(sy)
            val origX = unprojectX(sx, origY)
            val tapTx = lonToTileX(centerLon, zInt) + (origX - width / 2.0) / tilePx
            val tapTy = latToTileY(centerLat, zInt) + (origY - height / 2.0) / tilePx
            return Pair(tileYToLat(tapTy, zInt), tileXToLon(tapTx, zInt))
        }

        private fun cancelHoldTimer() {
            holdRunnable?.let { holdHandler.removeCallbacks(it) }
            holdRunnable = null
        }

        @SuppressLint("ClickableViewAccessibility")
        override fun onTouchEvent(event: MotionEvent): Boolean {
            val zInt = zoom.toInt().coerceIn(3, 18)
            val tilePx = 256.0 * 2.0.pow(zoom - zInt)

            if (velocityTracker == null) velocityTracker = VelocityTracker.obtain()
            velocityTracker?.addMovement(event)

            if (event.pointerCount == 2) {
                cancelHoldTimer()
                scroller.forceFinished(true)
                val dx = event.getX(0) - event.getX(1)
                val dy = event.getY(0) - event.getY(1)
                val dist = Math.hypot(dx.toDouble(), dy.toDouble()).toFloat()
                if (initialPinchDist > 10f && dist > 10f) {
                    val ratio = dist / initialPinchDist
                    zoom = (zoom + ln(ratio.toDouble()) / ln(2.0)).coerceIn(4.0, 18.0)
                    postInvalidateOnAnimation()
                }
                initialPinchDist = dist
                return true
            } else {
                initialPinchDist = 0f
            }

            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    scroller.forceFinished(true)
                    lastTouchX = event.x
                    lastTouchY = event.y
                    downX = event.x
                    downY = event.y
                    triggeredLongHold = false
                    cancelHoldTimer()
                    val r = Runnable {
                        triggeredLongHold = true
                        val (lat, lon) = screenToLatLon(downX, downY, zInt, tilePx)
                        onPressAndHold?.invoke(lat, lon)
                    }
                    holdRunnable = r
                    holdHandler.postDelayed(r, 450L)
                    return true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = event.x - lastTouchX
                    val dy = event.y - lastTouchY
                    val distFromDown = Math.hypot((event.x - downX).toDouble(), (event.y - downY).toDouble())
                    if (distFromDown > 14.0) {
                        cancelHoldTimer()
                    }
                    if (!triggeredLongHold && Math.hypot(dx.toDouble(), dy.toDouble()) > 2.0) {
                        val newTx = lonToTileX(centerLon, zInt) - dx / tilePx
                        val newTy = latToTileY(centerLat, zInt) - dy / tilePx
                        centerLon = tileXToLon(newTx, zInt)
                        centerLat = tileYToLat(newTy, zInt)
                        lastTouchX = event.x
                        lastTouchY = event.y
                        onUserPanned?.invoke()
                        postInvalidateOnAnimation()
                    }
                    return true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    cancelHoldTimer()
                    if (!triggeredLongHold && event.actionMasked == MotionEvent.ACTION_UP) {
                        val moved = Math.hypot((event.x - downX).toDouble(), (event.y - downY).toDouble())
                        if (moved < 14.0) {
                            val (lat, lon) = screenToLatLon(event.x, event.y, zInt, tilePx)
                            onSingleTap?.invoke(lat, lon)
                        } else {
                            velocityTracker?.computeCurrentVelocity(1000)
                            val vx = (velocityTracker?.xVelocity ?: 0f).toInt()
                            val vy = (velocityTracker?.yVelocity ?: 0f).toInt()
                            lastFlingX = 0
                            lastFlingY = 0
                            scroller.fling(0, 0, vx, vy, -4000, 4000, -4000, 4000)
                            postInvalidateOnAnimation()
                        }
                    }
                    velocityTracker?.recycle()
                    velocityTracker = null
                    return true
                }
            }
            return super.onTouchEvent(event)
        }
    }
}