package com.motonav.bridge

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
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
import android.text.TextWatcher
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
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
import kotlin.math.cos
import kotlin.math.ln
import kotlin.math.tan

class MainActivity : AppCompatActivity(), OnMapReadyCallback {

    private lateinit var mapView: MapView
    private var mapplsMap: MapplsMap? = null
    private lateinit var fallbackMapView: FallbackMapCanvas

    private var mapLayerIndex = 0 // 0 = Default, 1 = Sat/Hybrid, 2 = Terrain
    private var is3DTilt = true
    private var autoFollow = true
    private var initialCentered = false
    private var lastPolyStr = ""
    private var routePolylineRef: Any? = null
    private var destMarkerRef: Any? = null
    private var myLocMarkerRef: Any? = null
    private val nearbyMarkers = mutableListOf<Any>()

    private var locationManager: LocationManager? = null
    private val handler = Handler(Looper.getMainLooper())
    private var searchRunnable: Runnable? = null

    // UI Views
    private lateinit var topSearchCard: LinearLayout
    private lateinit var searchInput: EditText
    private lateinit var clearBtn: TextView
    private lateinit var suggestionsContainer: LinearLayout
    private lateinit var suggestionsScroll: ScrollView

    private lateinit var activeTurnBanner: LinearLayout
    private lateinit var bannerDistText: TextView
    private lateinit var bannerRoadText: TextView

    private lateinit var layerBadgeText: TextView
    private lateinit var clockText: TextView
    private lateinit var dateWeatherText: TextView
    private lateinit var speedText: TextView
    private lateinit var speedBadge: LinearLayout
    private lateinit var recenterFab: TextView

    // Bottom Cards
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

    // Tab Pages
    private lateinit var mapPageContainer: FrameLayout
    private lateinit var statsPageScroll: ScrollView
    private lateinit var hudPageScroll: ScrollView
    private lateinit var statSummaryText: TextView
    private lateinit var bleStatusText: TextView
    private lateinit var bleDevicesContainer: LinearLayout

    private val gpsListener = object : LocationListener {
        override fun onLocationChanged(loc: Location) {
            if (loc.latitude == 0.0 && loc.longitude == 0.0) return
            val prevLat = MotoNavBridgeService.liveLat
            val prevLon = MotoNavBridgeService.liveLon
            MotoNavBridgeService.liveLat = loc.latitude
            MotoNavBridgeService.liveLon = loc.longitude
            MotoNavBridgeService.hasRealGps = true
            if (loc.hasAccuracy()) {
                MotoNavBridgeService.liveAccuracyMeters = loc.accuracy.toInt()
            }
            if (loc.hasAltitude()) {
                MotoNavBridgeService.liveAltMeters = loc.altitude.toInt()
            }
            if (loc.hasBearing() && loc.speed > 0.8f) {
                MotoNavBridgeService.liveBearing = loc.bearing
            }
            val spdKmh = if (loc.hasSpeed() && loc.speed > 0.8f) (loc.speed * 3.6f).toInt() else 0
            MotoNavBridgeService.liveSpeedKmh = spdKmh
            if (spdKmh > MotoNavBridgeService.maxSpeedKmh) {
                MotoNavBridgeService.maxSpeedKmh = spdKmh
            }
            if (prevLat != 0.0 && prevLon != 0.0 && spdKmh > 1) {
                val dist = FloatArray(1)
                Location.distanceBetween(prevLat, prevLon, loc.latitude, loc.longitude, dist)
                if (dist[0] in 2.0f..500.0f) {
                    MotoNavBridgeService.tripDistanceMeters += dist[0].toDouble()
                }
            }
            fallbackMapView.setCenter(loc.latitude, loc.longitude, fallbackMapView.zoom)
            fallbackMapView.setUserLocation(loc.latitude, loc.longitude)
            if (!initialCentered || autoFollow) {
                initialCentered = true
                recenterMapCamera()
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

        val root = FrameLayout(this).apply {
            setBackgroundColor(Color.parseColor("#E2E8F0"))
        }

        mapPageContainer = FrameLayout(this)

        mapView = MapView(this)
        mapPageContainer.addView(
            mapView,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
        )

        fallbackMapView = FallbackMapCanvas(this).apply {
            onPinTapped = { lat, lon ->
                previewDirectionsTo(lat, lon, "Pinned Location")
            }
            onUserPanned = {
                autoFollow = false
                recenterFab.background = roundedBg(Color.WHITE, 14, Color.parseColor("#CBD5E1"), 1)
            }
        }
        mapPageContainer.addView(
            fallbackMapView,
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

        hudPageScroll = buildHudTab()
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

    @SuppressLint("MissingPermission")
    private fun startLiveLocationUpdates() {
        if (!hasLocationPermission()) return
        try {
            val lm = getSystemService(Context.LOCATION_SERVICE) as? LocationManager ?: return
            locationManager = lm
            for (p in listOf(LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER, LocationManager.PASSIVE_PROVIDER)) {
                val last = lm.getLastKnownLocation(p)
                if (last != null && last.latitude != 0.0 && last.longitude != 0.0) {
                    MotoNavBridgeService.liveLat = last.latitude
                    MotoNavBridgeService.liveLon = last.longitude
                    MotoNavBridgeService.hasRealGps = true
                    if (last.hasAccuracy()) MotoNavBridgeService.liveAccuracyMeters = last.accuracy.toInt()
                    fallbackMapView.setCenter(last.latitude, last.longitude, 15.5)
                    fallbackMapView.setUserLocation(last.latitude, last.longitude)
                    break
                }
            }
            if (lm.isProviderEnabled(LocationManager.GPS_PROVIDER)) {
                lm.requestLocationUpdates(LocationManager.GPS_PROVIDER, 1500L, 1f, gpsListener, Looper.getMainLooper())
            }
            if (lm.isProviderEnabled(LocationManager.NETWORK_PROVIDER)) {
                lm.requestLocationUpdates(LocationManager.NETWORK_PROVIDER, 2500L, 3f, gpsListener, Looper.getMainLooper())
            }
        } catch (_: Throwable) {}
    }

    private fun getCurrentBestCoords(): Pair<Double, Double> {
        if (MotoNavBridgeService.liveLat != 0.0 && MotoNavBridgeService.liveLon != 0.0) {
            return Pair(MotoNavBridgeService.liveLat, MotoNavBridgeService.liveLon)
        }
        startLiveLocationUpdates()
        if (MotoNavBridgeService.liveLat != 0.0 && MotoNavBridgeService.liveLon != 0.0) {
            return Pair(MotoNavBridgeService.liveLat, MotoNavBridgeService.liveLon)
        }
        return Pair(22.5726, 88.3639)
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
            elevation = dp(6).toFloat()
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
            hint = "Search places, PIN, petrol pump, ATM..."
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
                searchInput.setText("")
                suggestionsScroll.visibility = View.GONE
                clearBtn.visibility = View.GONE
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

        chipRow.addView(makeChip("📍 My Location", "#EFF6FF", "#1D4ED8", "#93C5FD") {
            showWhereIAm()
        })
        chipRow.addView(makeChip("⛽ Petrol Pump", "#FFF7ED", "#C2410C", "#FB923C") {
            searchNearbyFuelOrAtm(isFuel = true, title = "Nearby Petrol Pumps")
        })
        chipRow.addView(makeChip("🏧 ATM", "#F0F9FF", "#0369A1", "#38BDF8") {
            searchNearbyFuelOrAtm(isFuel = false, title = "Nearby ATMs")
        })
        chipRow.addView(makeChip("🏠 Home", "#F0FDF4", "#15803D", "#4ADE80") {
            goHomeLocation()
        })
        chipRow.addView(makeChip("📌 Set Home", "#FFFFFF", "#1E293B", "#CBD5E1") {
            setHomeLocation()
        })
        chipRow.addView(makeChip("📂 GPX", "#FFFFFF", "#1E293B", "#CBD5E1") {
            gpxPickerLauncher.launch("*/*")
        })
        chipRow.addView(makeChip("🆘 SOS", "#FEF2F2", "#B91C1C", "#F87171") {
            shareSosWhatsApp()
        })

        chipScroll.addView(chipRow)
        topSearchCard.addView(chipScroll)

        suggestionsScroll = ScrollView(this).apply {
            visibility = View.GONE
            background = roundedBg(Color.WHITE, 16, Color.parseColor("#CBD5E1"), 1)
            elevation = dp(10).toFloat()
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
                val q = s?.toString()?.trim() ?: ""
                clearBtn.visibility = if (q.isNotEmpty()) View.VISIBLE else View.GONE
                searchRunnable?.let { handler.removeCallbacks(it) }
                if (q.length < 2) {
                    suggestionsScroll.visibility = View.GONE
                    return
                }
                val r = Runnable { fetchEnhancedSuggestions(q) }
                searchRunnable = r
                handler.postDelayed(r, 220)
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

        val layerBtn = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            background = roundedBg(Color.WHITE, 14, Color.parseColor("#CBD5E1"), 1)
            elevation = dp(6).toFloat()
            setPadding(dp(6), dp(4), dp(6), dp(4))
            setOnClickListener { cycleMapViewLayer() }
        }
        val layerIcon = TextView(this).apply {
            text = "🛰️"
            textSize = 16f
            gravity = Gravity.CENTER
        }
        layerBadgeText = TextView(this).apply {
            text = "Map"
            setTextColor(Color.parseColor("#0284C7"))
            textSize = 9f
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
        }
        layerBtn.addView(layerIcon)
        layerBtn.addView(layerBadgeText)
        fabCol.addView(layerBtn, LinearLayout.LayoutParams(dp(48), dp(48)).apply { bottomMargin = dp(8) })

        fabCol.addView(makeFab("🧭") {
            is3DTilt = !is3DTilt
            recenterMapCamera()
            Toast.makeText(this, if (is3DTilt) "3D Tilt View" else "2D Top View", Toast.LENGTH_SHORT).show()
        })

        recenterFab = makeFab("🎯") {
            autoFollow = true
            recenterFab.background = roundedBg(Color.parseColor("#E0F2FE"), 14, Color.parseColor("#0284C7"), 2)
            startLiveLocationUpdates()
            recenterMapCamera()
            updateMyLocationPin()
            val (lat, lon) = getCurrentBestCoords()
            Toast.makeText(this, String.format(Locale.US, "Location: %.4f, %.4f", lat, lon), Toast.LENGTH_SHORT).show()
        }
        recenterFab.background = roundedBg(Color.parseColor("#E0F2FE"), 14, Color.parseColor("#0284C7"), 2)
        fabCol.addView(recenterFab)

        fabCol.addView(makeFab("🔊") {
            MotoNavBridgeService.voiceEnabled = !MotoNavBridgeService.voiceEnabled
            Toast.makeText(this, if (MotoNavBridgeService.voiceEnabled) "Voice Guidance ON" else "Voice Muted", Toast.LENGTH_SHORT).show()
        })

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
            text = "LIVE GPS"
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

        idleBottomCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = roundedBg(Color.WHITE, 20, Color.parseColor("#E2E8F0"), 1)
            elevation = dp(8).toFloat()
            setPadding(dp(16), dp(14), dp(16), dp(14))
            setOnClickListener { showWhereIAm() }
        }
        idleTitleText = TextView(this).apply {
            text = "Ready to Ride"
            setTextColor(Color.parseColor("#059669"))
            textSize = 16.5f
            typeface = Typeface.DEFAULT_BOLD
        }
        idleSubText = TextView(this).apply {
            text = "Tap My Location, Petrol Pump, ATM, or search a place"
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
            text = "▶  START NAVIGATION"
            setTextColor(Color.WHITE)
            textSize = 13.5f
            typeface = Typeface.DEFAULT_BOLD
            background = roundedBg(Color.parseColor("#059669"), 14, null, 0)
            setOnClickListener {
                safeStartBridgeService()
                MotoNavBridgeService.instance?.startActiveNavigation()
                autoFollow = true
                recenterMapCamera()
            }
        }
        dirBtnRow.addView(startNavBtn, LinearLayout.LayoutParams(0, dp(44), 1f).apply { rightMargin = dp(8) })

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
        dirBtnRow.addView(cancelPreviewBtn, LinearLayout.LayoutParams(dp(90), dp(44)))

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

        val endNavBtn = Button(this).apply {
            text = "End"
            setTextColor(Color.WHITE)
            textSize = 13f
            typeface = Typeface.DEFAULT_BOLD
            background = roundedBg(Color.parseColor("#DC2626"), 14, null, 0)
            setOnClickListener {
                MotoNavBridgeService.instance?.stopBuiltInNavigation(true)
                clearRouteVisuals()
            }
        }
        activeNavCard.addView(endNavBtn, LinearLayout.LayoutParams(dp(76), dp(42)))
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
                clearNearbyMarkers()
            }
        }
        nearbyTop.addView(closeNearbyBtn, LinearLayout.LayoutParams(dp(72), dp(34)))
        nearbySheetCard.addView(nearbyTop)

        val nearbyScroll = ScrollView(this)
        nearbyItemsList = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        nearbyScroll.addView(nearbyItemsList)
        nearbySheetCard.addView(nearbyScroll, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(240)))

        parent.addView(
            nearbySheetCard,
            FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM).apply {
                setMargins(dp(12), 0, dp(12), dp(10))
            }
        )
    }

    private fun cycleMapViewLayer() {
        val map = mapplsMap
        mapLayerIndex = (mapLayerIndex + 1) % 3
        val styleNames = listOf("standard-day", "hybrid", "grey-day")
        val labels = listOf("Map", "Sat", "Terrain")
        val toastLabels = listOf("Mappls Vector View", "Satellite / Hybrid View", "Terrain / Grey View")

        layerBadgeText.text = labels[mapLayerIndex]
        fallbackMapView.setLayerMode(mapLayerIndex)
        if (map != null) {
            try {
                map.javaClass.getMethod("setMapplsStyle", String::class.java).invoke(map, styleNames[mapLayerIndex])
            } catch (_: Throwable) {}
        }
        Toast.makeText(this, toastLabels[mapLayerIndex], Toast.LENGTH_SHORT).show()
    }

    private fun showWhereIAm() {
        autoFollow = true
        recenterFab.background = roundedBg(Color.parseColor("#E0F2FE"), 14, Color.parseColor("#0284C7"), 2)
        startLiveLocationUpdates()
        val (lat, lon) = getCurrentBestCoords()
        fallbackMapView.setCenter(lat, lon, 16.0)
        fallbackMapView.setUserLocation(lat, lon)
        recenterMapCamera()
        updateMyLocationPin()

        idleTitleText.text = String.format(Locale.US, "📍 %.5f, %.5f", lat, lon)
        idleSubText.text = "Fetching your street address..."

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
                idleTitleText.text = "📍 My Current Location"
                idleSubText.text = addressLine
            }
        }.start()
    }

    private fun updateMyLocationPin() {
        val (lat, lon) = getCurrentBestCoords()
        if (lat == 0.0 && lon == 0.0) return
        fallbackMapView.setUserLocation(lat, lon)
        val map = mapplsMap ?: return
        try {
            val markerClass = Class.forName("com.mappls.sdk.maps.annotations.Marker")
            myLocMarkerRef?.let {
                map.javaClass.getMethod("removeMarker", markerClass).invoke(map, it)
            }
            val latLngClass = Class.forName("com.mappls.sdk.maps.geometry.LatLng")
            val latLng = latLngClass.getConstructor(Double::class.javaPrimitiveType, Double::class.javaPrimitiveType).newInstance(lat, lon)
            val markerOptClass = Class.forName("com.mappls.sdk.maps.annotations.MarkerOptions")
            val markerOpt = markerOptClass.getConstructor().newInstance()
            markerOptClass.getMethod("position", latLngClass).invoke(markerOpt, latLng)
            markerOptClass.getMethod("title", String::class.java).invoke(markerOpt, "My Location")
            myLocMarkerRef = map.javaClass.getMethod("addMarker", markerOptClass).invoke(map, markerOpt)
        } catch (_: Throwable) {}
    }

    private fun triggerTextSearch() {
        hideKeyboard()
        val q = searchInput.text.toString().trim()
        if (q.isEmpty()) return
        suggestionsScroll.visibility = View.GONE
        safeStartBridgeService()
        dirFromText.text = "● From: My Current Location"
        dirToText.text = "📍 To: $q"
        dirEtaDistText.text = "Finding directions..."
        MotoNavBridgeService.instance?.planFromToRoute("My Location", q)
    }

    private fun fetchEnhancedSuggestions(q: String) {
        val (curLat, curLon) = getCurrentBestCoords()
        Thread {
            val combined = JSONArray()

            // 1. Mappls AutoSuggest
            try {
                val reqClass = Class.forName("com.mappls.sdk.services.api.autosuggest.MapplsAutoSuggest")
                val builder = reqClass.getMethod("builder").invoke(null)
                val bClass = builder.javaClass
                bClass.getMethod("query", String::class.java).invoke(builder, q)
                bClass.getMethod("setLocation", Double::class.javaObjectType, Double::class.javaObjectType)
                    .invoke(builder, curLat, curLon)
                val request = bClass.getMethod("build").invoke(builder)

                val mgrClass = Class.forName("com.mappls.sdk.services.api.autosuggest.MapplsAutosuggestManager")
                val mgr = mgrClass.getMethod("newInstance", reqClass).invoke(null, request)
                val resp = mgrClass.getMethod("executeCall").invoke(mgr)
                val body = resp?.javaClass?.getMethod("body")?.invoke(resp)
                val locs = body?.javaClass?.getMethod("getSuggestedLocations")?.invoke(body) as? List<*>
                if (!locs.isNullOrEmpty()) {
                    for (item in locs.take(10)) {
                        if (item == null) continue
                        val pName = item.javaClass.getMethod("getPlaceName").invoke(item) as? String ?: q
                        val pAddr = item.javaClass.getMethod("getPlaceAddress").invoke(item) as? String ?: ""
                        val pLat = item.javaClass.getMethod("getLatitude").invoke(item) as? Double ?: continue
                        val pLon = item.javaClass.getMethod("getLongitude").invoke(item) as? Double ?: continue
                        val distKm = haversineKm(curLat, curLon, pLat, pLon)
                        combined.put(JSONObject().apply {
                            put("name", pName)
                            put("sub", pAddr)
                            put("lat", pLat)
                            put("lon", pLon)
                            put("dist", String.format(Locale.US, "%.1f km", distKm))
                        })
                    }
                }
            } catch (_: Throwable) {}

            // 2. Nominatim India fallback so search suggestions always return rich results
            if (combined.length() < 4) {
                try {
                    val enc = URLEncoder.encode(q, "UTF-8")
                    val url = URL("https://nominatim.openstreetmap.org/search?format=jsonv2&countrycodes=in&limit=10&q=$enc&viewbox=${curLon - 0.6},${curLat + 0.6},${curLon + 0.6},${curLat - 0.6}")
                    val conn = (url.openConnection() as HttpURLConnection).apply {
                        setRequestProperty("User-Agent", "MotoNavCompanion/1.0")
                        connectTimeout = 5000
                        readTimeout = 5000
                    }
                    if (conn.responseCode == 200) {
                        val arr = JSONArray(conn.inputStream.bufferedReader().readText())
                        for (i in 0 until arr.length()) {
                            val o = arr.getJSONObject(i)
                            val pLat = o.optDouble("lat")
                            val pLon = o.optDouble("lon")
                            val disp = o.optString("display_name", q)
                            val shortName = disp.substringBefore(",").trim().ifBlank { q }
                            val distKm = haversineKm(curLat, curLon, pLat, pLon)
                            combined.put(JSONObject().apply {
                                put("name", shortName)
                                put("sub", disp)
                                put("lat", pLat)
                                put("lon", pLon)
                                put("dist", String.format(Locale.US, "%.1f km", distKm))
                            })
                        }
                    }
                } catch (_: Throwable) {}
            }

            runOnUiThread {
                suggestionsContainer.removeAllViews()
                if (combined.length() == 0) {
                    suggestionsScroll.visibility = View.GONE
                    return@runOnUiThread
                }
                for (i in 0 until minOf(combined.length(), 12)) {
                    val item = combined.getJSONObject(i)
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
                            hideKeyboard()
                            suggestionsScroll.visibility = View.GONE
                            searchInput.setText(name)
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

    private fun searchNearbyFuelOrAtm(isFuel: Boolean, title: String) {
        hideKeyboard()
        suggestionsScroll.visibility = View.GONE
        startLiveLocationUpdates()
        val (lat, lon) = getCurrentBestCoords()
        val keyword = if (isFuel) "petrol pump" else "atm"
        val osmTag = if (isFuel) "fuel" else "atm"

        Toast.makeText(this, "Finding $title near you...", Toast.LENGTH_SHORT).show()

        Thread {
            val found = mutableListOf<JSONObject>()

            // 1. Mappls Nearby
            try {
                val reqClass = Class.forName("com.mappls.sdk.services.api.nearby.MapplsNearby")
                val builder = reqClass.getMethod("builder").invoke(null)
                val bClass = builder.javaClass
                bClass.getMethod("setLocation", Double::class.javaObjectType, Double::class.javaObjectType)
                    .invoke(builder, lat, lon)
                bClass.getMethod("keyword", String::class.java).invoke(builder, keyword)
                bClass.getMethod("radius", Int::class.javaObjectType).invoke(builder, 10000)
                val request = bClass.getMethod("build").invoke(builder)

                val mgrClass = Class.forName("com.mappls.sdk.services.api.nearby.MapplsNearbyManager")
                val mgr = mgrClass.getMethod("newInstance", reqClass).invoke(null, request)
                val resp = mgrClass.getMethod("executeCall").invoke(mgr)
                val body = resp?.javaClass?.getMethod("body")?.invoke(resp)
                val locs = body?.javaClass?.getMethod("getSuggestedLocations")?.invoke(body) as? List<*>
                if (!locs.isNullOrEmpty()) {
                    for (loc in locs.take(8)) {
                        if (loc == null) continue
                        val pName = loc.javaClass.getMethod("getPlaceName").invoke(loc) as? String ?: title
                        val pAddr = loc.javaClass.getMethod("getPlaceAddress").invoke(loc) as? String ?: ""
                        val pLat = loc.javaClass.getMethod("getLatitude").invoke(loc) as? Double ?: continue
                        val pLon = loc.javaClass.getMethod("getLongitude").invoke(loc) as? Double ?: continue
                        val distKm = haversineKm(lat, lon, pLat, pLon)
                        found.add(JSONObject().apply {
                            put("name", pName)
                            put("sub", pAddr)
                            put("lat", pLat)
                            put("lon", pLon)
                            put("distKm", distKm)
                        })
                    }
                }
            } catch (_: Throwable) {}

            // 2. Overpass API radius search (within 10,000 m)
            if (found.isEmpty()) {
                try {
                    val overpassQuery = "[out:json][timeout:10];(node[\"amenity\"=\"$osmTag\"](around:10000,$lat,$lon);way[\"amenity\"=\"$osmTag\"](around:10000,$lat,$lon););out center 20;"
                    val url = URL("https://overpass-api.de/api/interpreter?data=" + URLEncoder.encode(overpassQuery, "UTF-8"))
                    val conn = (url.openConnection() as HttpURLConnection).apply {
                        setRequestProperty("User-Agent", "MotoNavCompanion/1.0")
                        connectTimeout = 7000
                        readTimeout = 7000
                    }
                    if (conn.responseCode == 200) {
                        val rootJson = JSONObject(conn.inputStream.bufferedReader().readText())
                        val elements = rootJson.optJSONArray("elements") ?: JSONArray()
                        for (i in 0 until elements.length()) {
                            val el = elements.getJSONObject(i)
                            val tags = el.optJSONObject("tags") ?: JSONObject()
                            val center = el.optJSONObject("center")
                            val pLat = center?.optDouble("lat") ?: el.optDouble("lat", Double.NaN)
                            val pLon = center?.optDouble("lon") ?: el.optDouble("lon", Double.NaN)
                            if (pLat.isNaN() || pLon.isNaN()) continue

                            val brand = tags.optString("brand", "")
                            val operator = tags.optString("operator", "")
                            val rawName = tags.optString("name", "")
                            val displayName = when {
                                rawName.isNotBlank() -> rawName
                                brand.isNotBlank() -> "$brand ${if (isFuel) "Petrol Pump" else "ATM"}"
                                operator.isNotBlank() -> "$operator ${if (isFuel) "Fuel Station" else "ATM"}"
                                else -> if (isFuel) "Petrol Pump" else "ATM"
                            }
                            val street = tags.optString("addr:street", tags.optString("addr:full", ""))
                            val distKm = haversineKm(lat, lon, pLat, pLon)
                            found.add(JSONObject().apply {
                                put("name", displayName)
                                put("sub", street.ifBlank { String.format(Locale.US, "%.4f, %.4f", pLat, pLon) })
                                put("lat", pLat)
                                put("lon", pLon)
                                put("distKm", distKm)
                            })
                        }
                    }
                } catch (_: Throwable) {}
            }

            // 3. Nominatim nearby search fallback
            if (found.isEmpty()) {
                try {
                    val qEnc = URLEncoder.encode(if (isFuel) "petrol pump" else "atm", "UTF-8")
                    val url = URL("https://nominatim.openstreetmap.org/search?format=jsonv2&countrycodes=in&limit=8&q=$qEnc&viewbox=${lon - 0.15},${lat + 0.15},${lon + 0.15},${lat - 0.15}&bounded=1")
                    val conn = (url.openConnection() as HttpURLConnection).apply {
                        setRequestProperty("User-Agent", "MotoNavCompanion/1.0")
                        connectTimeout = 5000
                        readTimeout = 5000
                    }
                    if (conn.responseCode == 200) {
                        val arr = JSONArray(conn.inputStream.bufferedReader().readText())
                        for (i in 0 until arr.length()) {
                            val o = arr.getJSONObject(i)
                            val pLat = o.optDouble("lat")
                            val pLon = o.optDouble("lon")
                            val disp = o.optString("display_name", title)
                            val shortName = disp.substringBefore(",").trim().ifBlank { title }
                            val distKm = haversineKm(lat, lon, pLat, pLon)
                            found.add(JSONObject().apply {
                                put("name", shortName)
                                put("sub", disp)
                                put("lat", pLat)
                                put("lon", pLon)
                                put("distKm", distKm)
                            })
                        }
                    }
                } catch (_: Throwable) {}
            }

            found.sortBy { it.optDouble("distKm", 999.0) }

            runOnUiThread {
                nearbyItemsList.removeAllViews()
                clearNearbyMarkers()
                if (found.isEmpty()) {
                    Toast.makeText(this, "No $title found nearby. Check internet & GPS.", Toast.LENGTH_LONG).show()
                    return@runOnUiThread
                }

                val pinCoords = mutableListOf<Pair<Double, Double>>()
                nearbyHeaderTitle.text = "$title (${found.size} found)"
                for (item in found.take(8)) {
                    val name = item.optString("name", title)
                    val sub = item.optString("sub", "")
                    val pLat = item.optDouble("lat")
                    val pLon = item.optDouble("lon")
                    val dKm = item.optDouble("distKm", 0.0)
                    val distLabel = if (dKm < 1.0) "${(dKm * 1000).toInt()} m" else String.format(Locale.US, "%.1f km", dKm)

                    pinCoords.add(Pair(pLat, pLon))
                    addNearbyPinOnMap(pLat, pLon, "$name ($distLabel)")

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
                            clearNearbyMarkers()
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
                fallbackMapView.setNearbyPins(pinCoords)
                nearbySheetCard.visibility = View.VISIBLE
                autoFollow = false
                moveCameraTo(lat, lon, 13.5, 25.0, 0.0)
            }
        }.start()
    }

    private fun addNearbyPinOnMap(lat: Double, lon: Double, label: String) {
        val map = mapplsMap ?: return
        try {
            val latLngClass = Class.forName("com.mappls.sdk.maps.geometry.LatLng")
            val latLng = latLngClass.getConstructor(Double::class.javaPrimitiveType, Double::class.javaPrimitiveType).newInstance(lat, lon)
            val markerOptClass = Class.forName("com.mappls.sdk.maps.annotations.MarkerOptions")
            val markerOpt = markerOptClass.getConstructor().newInstance()
            markerOptClass.getMethod("position", latLngClass).invoke(markerOpt, latLng)
            markerOptClass.getMethod("title", String::class.java).invoke(markerOpt, label)
            val m = map.javaClass.getMethod("addMarker", markerOptClass).invoke(map, markerOpt)
            if (m != null) nearbyMarkers.add(m)
        } catch (_: Throwable) {}
    }

    private fun clearNearbyMarkers() {
        fallbackMapView.setNearbyPins(emptyList())
        val map = mapplsMap ?: return
        try {
            val markerClass = Class.forName("com.mappls.sdk.maps.annotations.Marker")
            for (m in nearbyMarkers) {
                map.javaClass.getMethod("removeMarker", markerClass).invoke(map, m)
            }
        } catch (_: Throwable) {}
        nearbyMarkers.clear()
    }

    private fun haversineKm(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Double {
        val results = FloatArray(1)
        Location.distanceBetween(lat1, lon1, lat2, lon2, results)
        return results[0] / 1000.0
    }

    private fun previewDirectionsTo(lat: Double, lon: Double, label: String) {
        safeStartBridgeService()
        fallbackMapView.setDestinationPin(lat, lon)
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

    private fun buildStatsTab(): ScrollView {
        val scroll = ScrollView(this).apply { setBackgroundColor(Color.parseColor("#0F172A")) }
        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(16), dp(16), dp(24))
        }
        val title = TextView(this).apply {
            text = "Ride Telemetry & Odometer"
            setTextColor(Color.parseColor("#38BDF8"))
            textSize = 20f
            typeface = Typeface.DEFAULT_BOLD
        }
        statSummaryText = TextView(this).apply {
            text = "Speed: 0 km/h\nTrip: 0.00 km"
            setTextColor(Color.WHITE)
            textSize = 16f
            setPadding(0, dp(16), 0, dp(16))
        }
        val resetBtn = Button(this).apply {
            text = "Reset Live Odometer"
            setTextColor(Color.WHITE)
            background = roundedBg(Color.parseColor("#DC2626"), 12, null, 0)
            setOnClickListener { MotoNavBridgeService.instance?.resetTripStats() }
        }
        col.addView(title)
        col.addView(statSummaryText)
        col.addView(resetBtn)
        scroll.addView(col)
        return scroll
    }

    private fun buildHudTab(): ScrollView {
        val scroll = ScrollView(this).apply { setBackgroundColor(Color.parseColor("#0F172A")) }
        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(16), dp(16), dp(24))
        }
        val title = TextView(this).apply {
            text = "ESP32 Round HUD Pairing"
            setTextColor(Color.parseColor("#38BDF8"))
            textSize = 20f
            typeface = Typeface.DEFAULT_BOLD
        }
        bleStatusText = TextView(this).apply {
            text = "Tap Scan to find ESP32 HUD"
            setTextColor(Color.parseColor("#4ADE80"))
            textSize = 14f
            setPadding(0, dp(10), 0, dp(10))
        }
        val scanBtn = Button(this).apply {
            text = "🔍 Scan Bluetooth Devices"
            setTextColor(Color.WHITE)
            background = roundedBg(Color.parseColor("#00A8E8"), 12, null, 0)
            setOnClickListener {
                safeStartBridgeService()
                MotoNavBridgeService.instance?.startBleScan(clearOld = true)
            }
        }
        bleDevicesContainer = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, dp(10), 0, dp(12))
        }
        val permBtn = Button(this).apply {
            text = "Grant GPS & Bluetooth Permissions"
            setTextColor(Color.WHITE)
            background = roundedBg(Color.parseColor("#1E293B"), 12, null, 0)
            setOnClickListener { requestAllPermissions() }
        }
        val notifBtn = Button(this).apply {
            text = "Enable WhatsApp & Media Notification Access"
            setTextColor(Color.WHITE)
            background = roundedBg(Color.parseColor("#1E293B"), 12, null, 0)
            setOnClickListener { startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)) }
        }
        col.addView(title)
        col.addView(bleStatusText)
        col.addView(scanBtn)
        col.addView(bleDevicesContainer)
        col.addView(permBtn, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { bottomMargin = dp(8) })
        col.addView(notifBtn)
        scroll.addView(col)
        return scroll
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
        }, LinearLayout.LayoutParams(0, dp(60), 1f))

        return FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, dp(60), Gravity.BOTTOM).let { lp ->
            bar.layoutParams = lp
            bar
        }
    }

    private fun startTelemetryLoop() {
        val timeFmt = SimpleDateFormat("hh:mm a", Locale.US)
        val dateFmt = SimpleDateFormat("EEE dd MMM", Locale.US)

        handler.post(object : Runnable {
            override fun run() {
                val now = Date()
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
                statSummaryText.text = String.format(
                    Locale.US,
                    "Current Speed: %d km/h\nMax Speed: %d km/h\nTrip Distance: %.2f km\nAltitude: %d m\nGPS Accuracy: %d m",
                    spd, MotoNavBridgeService.maxSpeedKmh, tripKm,
                    MotoNavBridgeService.liveAltMeters, MotoNavBridgeService.liveAccuracyMeters
                )

                bleStatusText.text = "HUD: ${MotoNavBridgeService.statusText}"
                refreshBleList()

                if (MotoNavBridgeService.isRouteActive) {
                    topSearchCard.visibility = View.GONE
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
                    if (!idleTitleText.text.startsWith("📍 My Current")) {
                        idleTitleText.text = if (MotoNavBridgeService.hasRealGps) "GPS Active" else MotoNavBridgeService.navStatusText
                        idleSubText.text = String.format(
                            Locale.US,
                            "You: %.4f, %.4f (%dm) • ESP32: %s",
                            lat, lon, MotoNavBridgeService.liveAccuracyMeters, MotoNavBridgeService.statusText
                        )
                    }
                }

                syncNativeMapVisuals()
                handler.postDelayed(this, 900L)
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
            val isConn = addr == MotoNavBridgeService.connectedDeviceAddress
            val btn = Button(this).apply {
                text = if (isConn) "✓ Connected: $name ($addr)" else "Connect: $name ($addr)"
                setTextColor(Color.WHITE)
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
        try {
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
            map.addOnMapClickListener { point ->
                try {
                    val pLat = point.javaClass.getField("latitude").getDouble(point)
                    val pLon = point.javaClass.getField("longitude").getDouble(point)
                    previewDirectionsTo(pLat, pLon, "Pinned Location")
                } catch (_: Throwable) {}
                true
            }
            val (lat, lon) = getCurrentBestCoords()
            moveCameraTo(lat, lon, 16.0, 45.0, 0.0)
            updateMyLocationPin()
            map.getStyle { style -> enableLocationPuck(style) }
        } catch (_: Throwable) {}
    }

    override fun onMapError(errorCode: Int, errorMessage: String?) {
        fallbackMapView.visibility = View.VISIBLE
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
            // Hide fallback canvas once native style + puck are enabled
            fallbackMapView.visibility = View.GONE
        } catch (_: Throwable) {
            fallbackMapView.visibility = View.VISIBLE
        }
    }

    private fun moveCameraTo(lat: Double, lon: Double, zoom: Double, tilt: Double, bearing: Double) {
        fallbackMapView.setCenter(lat, lon, zoom)
        val map = mapplsMap ?: return
        try {
            val latLngClass = Class.forName("com.mappls.sdk.maps.geometry.LatLng")
            val latLng = latLngClass.getConstructor(Double::class.javaPrimitiveType, Double::class.javaPrimitiveType).newInstance(lat, lon)
            val builderClass = Class.forName("com.mappls.sdk.maps.camera.CameraPosition\$Builder")
            val builder = builderClass.getConstructor().newInstance()
            builderClass.getMethod("target", latLngClass).invoke(builder, latLng)
            builderClass.getMethod("zoom", Double::class.javaPrimitiveType).invoke(builder, zoom)
            builderClass.getMethod("tilt", Double::class.javaPrimitiveType).invoke(builder, tilt)
            builderClass.getMethod("bearing", Double::class.javaPrimitiveType).invoke(builder, bearing)
            val camPos = builderClass.getMethod("build").invoke(builder)
            val factoryClass = Class.forName("com.mappls.sdk.maps.camera.CameraUpdateFactory")
            val camUpdate = factoryClass.getMethod("newCameraPosition", camPos.javaClass).invoke(null, camPos)
            map.javaClass.getMethod("animateCamera", camUpdate.javaClass, Int::class.javaPrimitiveType).invoke(map, camUpdate, 600)
        } catch (_: Throwable) {}
    }

    private fun recenterMapCamera() {
        val (lat, lon) = getCurrentBestCoords()
        if (lat == 0.0 && lon == 0.0) return
        moveCameraTo(
            lat,
            lon,
            if (MotoNavBridgeService.isRouteActive) 17.2 else 16.0,
            if (is3DTilt) 55.0 else 0.0,
            if (is3DTilt) MotoNavBridgeService.liveBearing.toDouble() else 0.0
        )
    }

    private fun syncNativeMapVisuals() {
        val lat = MotoNavBridgeService.liveLat
        val lon = MotoNavBridgeService.liveLon

        if (MotoNavBridgeService.hasRealGps && lat != 0.0 && lon != 0.0) {
            fallbackMapView.setUserLocation(lat, lon)
            if (!initialCentered) {
                initialCentered = true
                recenterMapCamera()
                updateMyLocationPin()
            } else if (autoFollow) {
                recenterMapCamera()
                updateMyLocationPin()
            }
        }

        val polyJson = MotoNavBridgeService.activeRoutePolylineJson
        if (polyJson.isNotEmpty() && polyJson != lastPolyStr) {
            try {
                val arr = JSONArray(polyJson)
                if (arr.length() > 1) {
                    val routePts = ArrayList<Pair<Double, Double>>(arr.length())
                    for (i in 0 until arr.length()) {
                        val pair = arr.getJSONArray(i)
                        routePts.add(Pair(pair.getDouble(0), pair.getDouble(1)))
                    }
                    fallbackMapView.setRoutePoints(routePts)
                    fallbackMapView.setDestinationPin(routePts.last().first, routePts.last().second)

                    val map = mapplsMap
                    if (map != null) {
                        val latLngClass = Class.forName("com.mappls.sdk.maps.geometry.LatLng")
                        val ctor = latLngClass.getConstructor(Double::class.javaPrimitiveType, Double::class.javaPrimitiveType)
                        val ptsList = ArrayList<Any>(arr.length())
                        for (i in 0 until arr.length()) {
                            val pair = arr.getJSONArray(i)
                            ptsList.add(ctor.newInstance(pair.getDouble(0), pair.getDouble(1)))
                        }
                        clearRouteVisuals()
                        val polyOptClass = Class.forName("com.mappls.sdk.maps.annotations.PolylineOptions")
                        val polyOpt = polyOptClass.getConstructor().newInstance()
                        polyOptClass.getMethod("addAll", Iterable::class.java).invoke(polyOpt, ptsList)
                        polyOptClass.getMethod("color", Int::class.javaPrimitiveType).invoke(polyOpt, Color.parseColor("#00A8E8"))
                        polyOptClass.getMethod("width", Float::class.javaPrimitiveType).invoke(polyOpt, 8f)
                        routePolylineRef = map.javaClass.getMethod("addPolyline", polyOptClass).invoke(map, polyOpt)

                        val markerOptClass = Class.forName("com.mappls.sdk.maps.annotations.MarkerOptions")
                        val markerOpt = markerOptClass.getConstructor().newInstance()
                        markerOptClass.getMethod("position", latLngClass).invoke(markerOpt, ptsList.last())
                        markerOptClass.getMethod("title", String::class.java).invoke(markerOpt, MotoNavBridgeService.routeSummaryTitle)
                        destMarkerRef = map.javaClass.getMethod("addMarker", markerOptClass).invoke(map, markerOpt)
                    }

                    lastPolyStr = polyJson
                    autoFollow = false
                    recenterFab.background = roundedBg(Color.WHITE, 14, Color.parseColor("#CBD5E1"), 1)
                    val mid = routePts[routePts.size / 2]
                    moveCameraTo(mid.first, mid.second, 13.5, 25.0, 0.0)
                } else if (arr.length() == 0) {
                    clearRouteVisuals()
                }
            } catch (_: Throwable) {}
        }
    }

    private fun clearRouteVisuals() {
        fallbackMapView.setRoutePoints(emptyList())
        fallbackMapView.clearDestinationPin()
        val map = mapplsMap
        if (map != null) {
            try {
                routePolylineRef?.let {
                    val polyClass = Class.forName("com.mappls.sdk.maps.annotations.Polyline")
                    map.javaClass.getMethod("removePolyline", polyClass).invoke(map, it)
                }
                destMarkerRef?.let {
                    val markerClass = Class.forName("com.mappls.sdk.maps.annotations.Marker")
                    map.javaClass.getMethod("removeMarker", markerClass).invoke(map, it)
                }
            } catch (_: Throwable) {}
        }
        routePolylineRef = null
        destMarkerRef = null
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

    private fun makeFab(icon: String, onClick: () -> Unit): TextView {
        return TextView(this).apply {
            text = icon
            textSize = 18f
            gravity = Gravity.CENTER
            background = roundedBg(Color.WHITE, 14, Color.parseColor("#CBD5E1"), 1)
            elevation = dp(6).toFloat()
            setOnClickListener { onClick() }
            layoutParams = LinearLayout.LayoutParams(dp(48), dp(48)).apply {
                bottomMargin = dp(8)
            }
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
            recenterMapCamera()
            updateMyLocationPin()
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
    }

    override fun onPause() {
        try { locationManager?.removeUpdates(gpsListener) } catch (_: Throwable) {}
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

    private class FallbackMapCanvas(context: Context) : View(context) {
        var centerLat: Double = 22.5726
        var centerLon: Double = 88.3639
        var zoom: Double = 15.5
        private var layerMode: Int = 0
        private var userLat: Double? = null
        private var userLon: Double? = null
        private var destLat: Double? = null
        private var destLon: Double? = null
        private var routePts: List<Pair<Double, Double>> = emptyList()
        private var nearbyPts: List<Pair<Double, Double>> = emptyList()

        var onPinTapped: ((Double, Double) -> Unit)? = null
        var onUserPanned: (() -> Unit)? = null

        private var lastTouchX = 0f
        private var lastTouchY = 0f
        private var downX = 0f
        private var downY = 0f

        private val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val gridPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { strokeWidth = 2f }
        private val routePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#00A8E8")
            strokeWidth = 12f
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
        }
        private val userDotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#1D4ED8") }
        private val userRingPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#333B82F6") }
        private val destPinPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#DC2626") }
        private val nearbyPinPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#EA580C") }
        private val labelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#334155")
            textSize = 28f
            typeface = Typeface.DEFAULT_BOLD
        }

        fun setCenter(lat: Double, lon: Double, z: Double) {
            centerLat = lat
            centerLon = lon
            zoom = z.coerceIn(4.0, 19.0)
            invalidate()
        }

        fun setUserLocation(lat: Double, lon: Double) {
            userLat = lat
            userLon = lon
            invalidate()
        }

        fun setDestinationPin(lat: Double, lon: Double) {
            destLat = lat
            destLon = lon
            invalidate()
        }

        fun clearDestinationPin() {
            destLat = null
            destLon = null
            invalidate()
        }

        fun setRoutePoints(pts: List<Pair<Double, Double>>) {
            routePts = pts
            invalidate()
        }

        fun setNearbyPins(pts: List<Pair<Double, Double>>) {
            nearbyPts = pts
            invalidate()
        }

        fun setLayerMode(mode: Int) {
            layerMode = mode
            invalidate()
        }

        private fun degPerPx(): Double {
            val scale = 256.0 * Math.pow(2.0, zoom)
            return 360.0 / scale
        }

        private fun latToMercY(lat: Double): Double {
            val rad = Math.toRadians(lat.coerceIn(-85.0, 85.0))
            return ln(tan(Math.PI / 4.0 + rad / 2.0))
        }

        private fun lonToX(lon: Double): Float {
            val degSpan = degPerPx() * width
            return (width / 2.0 + ((lon - centerLon) / degSpan) * width).toFloat()
        }

        private fun latToY(lat: Double): Float {
            val scalePx = 256.0 * Math.pow(2.0, zoom) / (2.0 * Math.PI)
            val dy = (latToMercY(lat) - latToMercY(centerLat)) * scalePx
            return (height / 2.0 - dy).toFloat()
        }

        private fun xToLon(x: Float): Double {
            val degSpan = degPerPx() * width
            return centerLon + ((x - width / 2.0) / width) * degSpan
        }

        private fun yToLat(y: Float): Double {
            val scalePx = 256.0 * Math.pow(2.0, zoom) / (2.0 * Math.PI)
            val mercY = latToMercY(centerLat) + ((height / 2.0 - y) / scalePx)
            return Math.toDegrees(2.0 * Math.atan(Math.exp(mercY)) - Math.PI / 2.0)
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            bgPaint.color = when (layerMode) {
                1 -> Color.parseColor("#1E293B")
                2 -> Color.parseColor("#E5E7EB")
                else -> Color.parseColor("#F1F5F9")
            }
            canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), bgPaint)

            gridPaint.color = when (layerMode) {
                1 -> Color.parseColor("#334155")
                else -> Color.parseColor("#CBD5E1")
            }
            val step = 120f
            var x = (width % step) / 2f
            while (x < width) {
                canvas.drawLine(x, 0f, x, height.toFloat(), gridPaint)
                x += step
            }
            var y = (height % step) / 2f
            while (y < height) {
                canvas.drawLine(0f, y, width.toFloat(), y, gridPaint)
                y += step
            }

            labelPaint.color = if (layerMode == 1) Color.parseColor("#94A3B8") else Color.parseColor("#475569")
            canvas.drawText(
                String.format(Locale.US, "Map View • %.4f, %.4f", centerLat, centerLon),
                28f,
                height - 190f,
                labelPaint
            )

            if (routePts.size > 1) {
                val path = android.graphics.Path()
                routePts.forEachIndexed { idx, pt ->
                    val px = lonToX(pt.second)
                    val py = latToY(pt.first)
                    if (idx == 0) path.moveTo(px, py) else path.lineTo(px, py)
                }
                canvas.drawPath(path, routePaint)
            }

            for (pt in nearbyPts) {
                val px = lonToX(pt.second)
                val py = latToY(pt.first)
                canvas.drawCircle(px, py, 14f, nearbyPinPaint)
            }

            val dLat = destLat
            val dLon = destLon
            if (dLat != null && dLon != null) {
                val px = lonToX(dLon)
                val py = latToY(dLat)
                canvas.drawCircle(px, py, 18f, destPinPaint)
            }

            val uLat = userLat ?: centerLat
            val uLon = userLon ?: centerLon
            val ux = lonToX(uLon)
            val uy = latToY(uLat)
            canvas.drawCircle(ux, uy, 36f, userRingPaint)
            canvas.drawCircle(ux, uy, 14f, userDotPaint)
        }

        @SuppressLint("ClickableViewAccessibility")
        override fun onTouchEvent(event: MotionEvent): Boolean {
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    lastTouchX = event.x
                    lastTouchY = event.y
                    downX = event.x
                    downY = event.y
                    return true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = event.x - lastTouchX
                    val dy = event.y - lastTouchY
                    if (Math.hypot(dx.toDouble(), dy.toDouble()) > 4.0) {
                        centerLon = xToLon(width / 2f - dx)
                        centerLat = yToLat(height / 2f - dy)
                        lastTouchX = event.x
                        lastTouchY = event.y
                        onUserPanned?.invoke()
                        invalidate()
                    }
                    return true
                }
                MotionEvent.ACTION_UP -> {
                    val moved = Math.hypot((event.x - downX).toDouble(), (event.y - downY).toDouble())
                    if (moved < 14.0) {
                        val tappedLat = yToLat(event.y)
                        val tappedLon = xToLon(event.x)
                        setDestinationPin(tappedLat, tappedLon)
                        onPinTapped?.invoke(tappedLat, tappedLon)
                    }
                    return true
                }
            }
            return super.onTouchEvent(event)
        }
    }
}