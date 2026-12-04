package com.motonav.bridge

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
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
import com.mappls.sdk.services.api.autosuggest.MapplsAutoSuggest
import com.mappls.sdk.services.api.autosuggest.MapplsAutosuggestManager
import com.mappls.sdk.services.api.nearby.MapplsNearby
import com.mappls.sdk.services.api.nearby.MapplsNearbyManager
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class MainActivity : AppCompatActivity(), OnMapReadyCallback {

    private lateinit var mapView: MapView
    private var mapplsMap: MapplsMap? = null

    private var mapLayerIndex = 0 // 0=Map, 1=Satellite, 2=Terrain, 3=Night
    private var is3DTilt = true
    private var autoFollow = true
    private var initialZoomDone = false
    private var lastPolyStr = ""

    private var activePolyline: Polyline? = null
    private var destMarker: Marker? = null
    private var userPinMarker: Marker? = null
    private val poiMarkers = mutableListOf<Marker>()

    private var locationManager: LocationManager? = null
    private val handler = Handler(Looper.getMainLooper())
    private var searchRunnable: Runnable? = null

    // Top Search & Suggestions
    private lateinit var topSearchCard: LinearLayout
    private lateinit var searchInput: EditText
    private lateinit var clearBtn: TextView
    private lateinit var suggestionsContainer: LinearLayout
    private lateinit var suggestionsScroll: ScrollView

    // Active Turn Banner
    private lateinit var activeTurnBanner: LinearLayout
    private lateinit var bannerDistText: TextView
    private lateinit var bannerRoadText: TextView

    // Right FABs & Left Speed/Clock HUD
    private lateinit var layerBadgeText: TextView
    private lateinit var tiltBadgeText: TextView
    private lateinit var recenterFab: LinearLayout
    private lateinit var voiceBadgeText: TextView
    private lateinit var clockText: TextView
    private lateinit var dateWeatherText: TextView
    private lateinit var speedText: TextView
    private lateinit var speedBadge: LinearLayout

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

    private lateinit var stepsSheetCard: LinearLayout
    private lateinit var stepsItemsList: LinearLayout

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
            MotoNavBridgeService.liveLat = loc.latitude
            MotoNavBridgeService.liveLon = loc.longitude
            MotoNavBridgeService.hasRealGps = true
            if (loc.hasAccuracy()) MotoNavBridgeService.liveAccuracyMeters = loc.accuracy.toInt()
            if (loc.hasAltitude()) MotoNavBridgeService.liveAltMeters = loc.altitude.toInt()
            if (loc.hasBearing() && loc.speed > 1.0f) MotoNavBridgeService.liveBearing = loc.bearing

            updateUserMarker(loc.latitude, loc.longitude)

            if (!initialZoomDone) {
                initialZoomDone = true
                zoomToLocation(loc.latitude, loc.longitude, 17.5, if (is3DTilt) 50.0 else 0.0, 0.0)
            } else if (autoFollow) {
                zoomToLocation(
                    loc.latitude,
                    loc.longitude,
                    if (MotoNavBridgeService.isRouteActive) 18.0 else 17.5,
                    if (is3DTilt) 55.0 else 0.0,
                    if (is3DTilt) MotoNavBridgeService.liveBearing.toDouble() else 0.0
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

        val root = FrameLayout(this).apply {
            setBackgroundColor(Color.parseColor("#0F172A"))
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

    private fun buildMapOverlayControls(parent: FrameLayout) {
        // 1. TOP MAPPLS SEARCH BAR + QUICK PILLS + SUGGESTIONS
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
            hint = "Search Mappls places, PIN, eLoc..."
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

        // Quick Category Pills
        val chipScroll = HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
            setPadding(0, dp(8), 0, dp(4))
        }
        val chipRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }

        chipRow.addView(makeChip("📍 Where I Am", "#EFF6FF", "#1D4ED8", "#93C5FD") {
            showWhereIAm()
        })
        chipRow.addView(makeChip("⛽ Petrol Pump", "#FFF7ED", "#C2410C", "#FB923C") {
            searchNearbyLocalPoi(category = "fuel", mapplsKeyword = "petrol pump", title = "Nearest Petrol Pumps")
        })
        chipRow.addView(makeChip("🏧 ATM", "#F0F9FF", "#0369A1", "#38BDF8") {
            searchNearbyLocalPoi(category = "atm", mapplsKeyword = "atm", title = "Nearest ATMs")
        })
        chipRow.addView(makeChip("🔧 Mechanic", "#F5F3FF", "#6D28D9", "#C4B5FD") {
            searchNearbyLocalPoi(category = "car_repair", mapplsKeyword = "bike repair mechanic", title = "Nearest Mechanics")
        })
        chipRow.addView(makeChip("🏥 Hospital", "#FEF2F2", "#B91C1C", "#FCA5A5") {
            searchNearbyLocalPoi(category = "hospital", mapplsKeyword = "hospital", title = "Nearest Hospitals")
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

        // Enhanced Autosuggest Dropdown List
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

        // 2. ACTIVE TURN-BY-TURN GREEN BANNER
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
            text = "Follow Mappls Route"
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

        // 3. RIGHT FLOATING CONTROLS: MAP LAYERS (SAT/TERRAIN/NIGHT), 2D/3D, RECENTER, VOICE
        val fabCol = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.END
        }

        // Layer Switcher Button
        val layerBtn = makeLabeledFab("🛰️", "Map") {
            cycleMapViewLayer()
        }
        layerBadgeText = layerBtn.getChildAt(1) as TextView
        fabCol.addView(layerBtn)

        // 2D / 3D Tilt Toggle Button
        val tiltBtn = makeLabeledFab("🧭", "3D") {
            toggle2D3DMode()
        }
        tiltBadgeText = tiltBtn.getChildAt(1) as TextView
        fabCol.addView(tiltBtn)

        // Recenter My Location Button (Zooms in to 17.5x)
        recenterFab = makeLabeledFab("🎯", "Center") {
            recenterOnMyLocation()
        }
        recenterFab.background = roundedBg(Color.parseColor("#E0F2FE"), 14, Color.parseColor("#0284C7"), 2)
        fabCol.addView(recenterFab)

        // Voice Button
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

        // 4. LEFT CLOCK + SPEEDOMETER BADGE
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
            text = "MAPPLS LIVE"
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

        // 5A. IDLE BOTTOM STATUS CARD
        idleBottomCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = roundedBg(Color.WHITE, 20, Color.parseColor("#E2E8F0"), 1)
            elevation = dp(8).toFloat()
            setPadding(dp(16), dp(14), dp(16), dp(14))
            setOnClickListener { showWhereIAm() }
        }
        idleTitleText = TextView(this).apply {
            text = "Mappls Ready"
            setTextColor(Color.parseColor("#059669"))
            textSize = 16.5f
            typeface = Typeface.DEFAULT_BOLD
        }
        idleSubText = TextView(this).apply {
            text = "Tap Where I Am, Petrol Pump, ATM, or search a place"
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

        // 5B. MAPPLS DIRECTIONS PREVIEW CARD (Step 1: Directions First -> Then Start)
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

        // 5C. ACTIVE NAVIGATION BOTTOM CARD (Step 2: Running)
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

        // 5D. NEARBY PETROL PUMP / ATM / MECHANIC / HOSPITAL LIST SHEET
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

        // 5E. TURN-BY-TURN STEPS SHEET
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

    // DIRECT MAPPLS STYLE SWITCHER: MAP -> SATELLITE -> TERRAIN -> NIGHT
    private fun cycleMapViewLayer() {
        val map = mapplsMap
        if (map == null) {
            Toast.makeText(this, "Map still loading, please wait...", Toast.LENGTH_SHORT).show()
            return
        }
        mapLayerIndex = (mapLayerIndex + 1) % 4
        val styleNames = listOf("standard-day", "hybrid", "grey-day", "standard-night")
        val shortLabels = listOf("Map", "Sat", "Terrain", "Night")
        val fullNames = listOf("Mappls Vector Day", "Satellite Hybrid View", "Terrain / Grey View", "Mappls Night Mode")

        layerBadgeText.text = shortLabels[mapLayerIndex]
        try {
            map.setMapplsStyle(styleNames[mapLayerIndex])
            Toast.makeText(this, fullNames[mapLayerIndex], Toast.LENGTH_SHORT).show()
        } catch (t: Throwable) {
            Toast.makeText(this, "Style switch: ${t.message}", Toast.LENGTH_SHORT).show()
        }
    }

    // DIRECT 2D / 3D TILT TOGGLE
    private fun toggle2D3DMode() {
        is3DTilt = !is3DTilt
        tiltBadgeText.text = if (is3DTilt) "3D" else "2D"
        val map = mapplsMap ?: return
        val curPos = map.cameraPosition
        val target = curPos?.target ?: LatLng(MotoNavBridgeService.liveLat, MotoNavBridgeService.liveLon)
        val zoom = curPos?.zoom ?: 17.5
        val bearing = if (is3DTilt) MotoNavBridgeService.liveBearing.toDouble() else 0.0
        val tilt = if (is3DTilt) 55.0 else 0.0
        val newPos = CameraPosition.Builder()
            .target(target)
            .zoom(zoom)
            .tilt(tilt)
            .bearing(bearing)
            .build()
        map.animateCamera(CameraUpdateFactory.newCameraPosition(newPos), 450)
        Toast.makeText(this, if (is3DTilt) "3D Perspective View" else "2D Flat Top View", Toast.LENGTH_SHORT).show()
    }

    // DIRECT RECENTER & ZOOM IN TO 17.5x ON YOUR LOCATION
    private fun recenterOnMyLocation() {
        autoFollow = true
        recenterFab.background = roundedBg(Color.parseColor("#E0F2FE"), 14, Color.parseColor("#0284C7"), 2)
        startLiveLocationUpdates()
        val (lat, lon) = getCurrentBestCoords()
        if (lat == 0.0 && lon == 0.0) {
            Toast.makeText(this, "Waiting for GPS lock...", Toast.LENGTH_SHORT).show()
            return
        }
        updateUserMarker(lat, lon)
        val targetZoom = if (MotoNavBridgeService.isRouteActive) 18.0 else 17.5
        zoomToLocation(
            lat,
            lon,
            targetZoom,
            if (is3DTilt) 55.0 else 0.0,
            if (is3DTilt) MotoNavBridgeService.liveBearing.toDouble() else 0.0
        )
    }

    private fun zoomToLocation(lat: Double, lon: Double, zoom: Double, tilt: Double, bearing: Double) {
        val map = mapplsMap ?: return
        val pos = CameraPosition.Builder()
            .target(LatLng(lat, lon))
            .zoom(zoom)
            .tilt(tilt)
            .bearing(bearing)
            .build()
        map.animateCamera(CameraUpdateFactory.newCameraPosition(pos), 600)
    }

    private fun updateUserMarker(lat: Double, lon: Double) {
        val map = mapplsMap ?: return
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
        idleTitleText.text = String.format(Locale.US, "📍 %.5f, %.5f", lat, lon)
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
                idleTitleText.text = "📍 You Are Here"
                idleSubText.text = addressLine
            }
        }.start()
    }

    private fun triggerTextSearch() {
        hideKeyboard()
        val q = searchInput.text.toString().trim()
        if (q.isEmpty()) return
        suggestionsScroll.visibility = View.GONE
        safeStartBridgeService()
        dirFromText.text = "● From: My Current Location"
        dirToText.text = "📍 To: $q"
        dirEtaDistText.text = "Finding Mappls directions..."
        MotoNavBridgeService.instance?.planFromToRoute("My Location", q)
    }

    // ENHANCED SEARCH SUGGESTIONS (MAPPLS AUTOSUGGEST + LOCAL NOMINATIM)
    private fun fetchEnhancedSuggestions(q: String) {
        val (curLat, curLon) = getCurrentBestCoords()
        Thread {
            val combined = JSONArray()
            val seen = HashSet<String>()

            // 1. Native Mappls AutoSuggest SDK biased to user's GPS
            try {
                val req = MapplsAutoSuggest.builder()
                    .query(q)
                    .setLocation(curLat, curLon)
                    .build()
                val resp = MapplsAutosuggestManager.newInstance(req).executeCall()
                val locs = resp?.body()?.suggestedLocations
                if (!locs.isNullOrEmpty()) {
                    for (item in locs.take(10)) {
                        val pLat = item.latitude ?: continue
                        val pLon = item.longitude ?: continue
                        val name = item.placeName ?: q
                        val key = "${String.format(Locale.US, "%.4f", pLat)},${String.format(Locale.US, "%.4f", pLon)}"
                        if (!seen.add(key)) continue
                        val distKm = haversineKm(curLat, curLon, pLat, pLon)
                        combined.put(JSONObject().apply {
                            put("name", name)
                            put("sub", item.placeAddress ?: "")
                            put("lat", pLat)
                            put("lon", pLon)
                            put("dist", formatDistKm(distKm))
                        })
                    }
                }
            } catch (_: Throwable) {}

            // 2. Nominatim India Fallback
            if (combined.length() < 4) {
                try {
                    val enc = URLEncoder.encode(q, "UTF-8")
                    val box = "${curLon - 0.5},${curLat - 0.5},${curLon + 0.5},${curLat + 0.5}"
                    val url = URL("https://nominatim.openstreetmap.org/search?format=jsonv2&countrycodes=in&limit=10&q=$enc&viewbox=$box")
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
                            val key = "${String.format(Locale.US, "%.4f", pLat)},${String.format(Locale.US, "%.4f", pLon)}"
                            if (!seen.add(key)) continue
                            val disp = o.optString("display_name", q)
                            val shortName = disp.substringBefore(",").trim().ifBlank { q }
                            val distKm = haversineKm(curLat, curLon, pLat, pLon)
                            combined.put(JSONObject().apply {
                                put("name", shortName)
                                put("sub", disp)
                                put("lat", pLat)
                                put("lon", pLon)
                                put("dist", formatDistKm(distKm))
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

    // STRICTLY LOCAL (< 25 KM) NEARBY PETROL PUMP / ATM / MECHANIC / HOSPITAL SEARCH
    private fun searchNearbyLocalPoi(category: String, mapplsKeyword: String, title: String) {
        hideKeyboard()
        suggestionsScroll.visibility = View.GONE
        startLiveLocationUpdates()
        val (lat, lon) = getCurrentBestCoords()

        Toast.makeText(this, "Finding $title within 15 km...", Toast.LENGTH_SHORT).show()

        Thread {
            val found = mutableListOf<JSONObject>()
            val seen = HashSet<String>()

            // 1. Native Mappls Nearby API (10 km radius around user's exact GPS)
            try {
                val req = MapplsNearby.builder()
                    .setLocation(lat, lon)
                    .keyword(mapplsKeyword)
                    .radius(10000)
                    .build()
                val resp = MapplsNearbyManager.newInstance(req).executeCall()
                val locs = resp?.body()?.suggestedLocations
                if (!locs.isNullOrEmpty()) {
                    for (loc in locs.take(10)) {
                        val pLat = loc.latitude ?: continue
                        val pLon = loc.longitude ?: continue
                        val dKm = haversineKm(lat, lon, pLat, pLon)
                        if (dKm > 25.0) continue // Discard anything far away
                        val key = "${String.format(Locale.US, "%.4f", pLat)},${String.format(Locale.US, "%.4f", pLon)}"
                        if (!seen.add(key)) continue
                        found.add(JSONObject().apply {
                            put("name", loc.placeName ?: title)
                            put("sub", loc.placeAddress ?: "")
                            put("lat", pLat)
                            put("lon", pLon)
                            put("distKm", dKm)
                        })
                    }
                }
            } catch (_: Throwable) {}

            // 2. Bounded Nominatim Local Search (bounded=1 inside ±0.14 deg ≈ 15 km box)
            if (found.size < 4) {
                val queries = when (category) {
                    "fuel" -> listOf("petrol pump", "fuel", "IndianOil", "HP petrol", "Bharat Petroleum")
                    "atm" -> listOf("atm", "SBI ATM", "HDFC ATM", "ICICI ATM", "Axis ATM")
                    "car_repair" -> listOf("mechanic", "motorcycle repair", "bike service")
                    else -> listOf("hospital", "clinic")
                }
                val box = "${lon - 0.14},${lat - 0.14},${lon + 0.14},${lat + 0.14}"
                for (q in queries) {
                    try {
                        val enc = URLEncoder.encode(q, "UTF-8")
                        val url = URL("https://nominatim.openstreetmap.org/search?format=jsonv2&countrycodes=in&limit=10&q=$enc&viewbox=$box&bounded=1")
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
                                val dKm = haversineKm(lat, lon, pLat, pLon)
                                if (dKm > 25.0) continue // Never show 1200 km results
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
                    if (found.size >= 8) break
                }
            }

            // Sort strictly nearest first
            found.sortBy { it.optDouble("distKm", 999.0) }

            runOnUiThread {
                nearbyItemsList.removeAllViews()
                clearPoiMarkers()
                if (found.isEmpty()) {
                    Toast.makeText(this, "No $title found within 15 km of your GPS.", Toast.LENGTH_LONG).show()
                    return@runOnUiThread
                }

                val bounds = LatLngBounds.Builder().include(LatLng(lat, lon))
                nearbyHeaderTitle.text = "$title (${found.size} near you)"
                for (item in found.take(8)) {
                    val name = item.optString("name", title)
                    val sub = item.optString("sub", "")
                    val pLat = item.optDouble("lat")
                    val pLon = item.optDouble("lon")
                    val dKm = item.optDouble("distKm", 0.0)
                    val distLabel = formatDistKm(dKm)

                    val ll = LatLng(pLat, pLon)
                    bounds.include(ll)
                    mapplsMap?.addMarker(
                        MarkerOptions()
                            .position(ll)
                            .title("$name ($distLabel)")
                    )?.let { poiMarkers.add(it) }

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
                nearbySheetCard.visibility = View.VISIBLE
                autoFollow = false
                recenterFab.background = roundedBg(Color.WHITE, 14, Color.parseColor("#CBD5E1"), 1)
                try {
                    mapplsMap?.animateCamera(CameraUpdateFactory.newLatLngBounds(bounds.build(), 120, 260, 120, 320), 700)
                } catch (_: Throwable) {}
            }
        }.start()
    }

    private fun clearPoiMarkers() {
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
        bar.addView(navBtn("🗺️ Mappls") {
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
                    if (!idleTitleText.text.startsWith("📍 You Are")) {
                        idleTitleText.text = if (MotoNavBridgeService.hasRealGps) "GPS Locked" else MotoNavBridgeService.navStatusText
                        idleSubText.text = String.format(
                            Locale.US,
                            "You: %.4f, %.4f (%dm) • ESP32: %s",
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
            previewDirectionsTo(point.latitude, point.longitude, "Pinned Location")
            true
        }

        val (lat, lon) = getCurrentBestCoords()
        if (lat != 0.0 && lon != 0.0) {
            initialZoomDone = true
            updateUserMarker(lat, lon)
            zoomToLocation(lat, lon, 17.5, if (is3DTilt) 50.0 else 0.0, 0.0)
        }

        map.getStyle { style -> enableLocationPuck(style) }
    }

    override fun onMapError(errorCode: Int, errorMessage: String?) {
        Toast.makeText(this, "Mappls ($errorCode): $errorMessage", Toast.LENGTH_LONG).show()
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
        val map = mapplsMap ?: return
        val polyJson = MotoNavBridgeService.activeRoutePolylineJson
        if (polyJson.isNotEmpty() && polyJson != lastPolyStr) {
            try {
                val arr = JSONArray(polyJson)
                if (arr.length() > 1) {
                    val pts = ArrayList<LatLng>(arr.length())
                    val bounds = LatLngBounds.Builder()
                    for (i in 0 until arr.length()) {
                        val pair = arr.getJSONArray(i)
                        val ll = LatLng(pair.getDouble(0), pair.getDouble(1))
                        pts.add(ll)
                        bounds.include(ll)
                    }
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
                    lastPolyStr = polyJson
                    autoFollow = false
                    recenterFab.background = roundedBg(Color.WHITE, 14, Color.parseColor("#CBD5E1"), 1)
                    map.animateCamera(CameraUpdateFactory.newLatLngBounds(bounds.build(), 120, 260, 120, 260), 750)
                } else if (arr.length() == 0) {
                    clearRouteVisuals()
                }
            } catch (_: Throwable) {}
        }
    }

    private fun clearRouteVisuals() {
        val map = mapplsMap ?: return
        activePolyline?.let { map.removePolyline(it) }
        destMarker?.let { map.removeMarker(it) }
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
}