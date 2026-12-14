package com.smoothrec.app

import android.Manifest
import android.animation.ValueAnimator
import android.app.Activity
import android.app.AlertDialog
import android.app.Dialog
import android.content.ActivityNotFoundException
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.database.ContentObserver
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.media.projection.MediaProjectionConfig
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.provider.MediaStore
import android.provider.Settings
import android.util.Log
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.view.animation.DecelerateInterpolator
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import com.smoothrec.app.encoder.CaptureSizeResolver
import com.smoothrec.app.integration.CaptureGateway
import com.smoothrec.app.integration.CaptureSettingsAdapter
import com.smoothrec.app.integration.CaptureSettingsAdaptation
import com.smoothrec.app.integration.CaptureSettingsSelection
import com.smoothrec.app.library.RecordingLibrary
import com.smoothrec.app.recording.AppLanguageOption
import com.smoothrec.app.recording.CaptureModeOption
import com.smoothrec.app.recording.RecordingPreferences
import com.smoothrec.app.ui.LocaleHelper
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

class MainActivity : Activity() {
    private enum class Page {
        HOME,
        SETTINGS,
        LIBRARY,
        GAMING_MONITOR,
        GAMING_SETTINGS,
        WELCOME,
        CREDITS,
        UPDATER,
    }

    private enum class GamingMetric {
        CAPTURE_FPS,
        ENCODER_FPS,
        PROCESS_CPU,
        PROCESS_RAM,
        DEVICE_TEMPERATURE,
        THERMAL_STATUS,
        DROPPED_FRAMES,
        RECORDING_STATUS,
    }

    private fun isGamingModeEnabled(): Boolean =
        preferences.getBoolean(KEY_GAMING_MODE, false)

    private lateinit var preferences: SharedPreferences
    private lateinit var pageHost: FrameLayout
    private lateinit var backdrop: LiquidBackdropView
    private var page = Page.HOME
    private var palette = GlassPalette.light()
    private var captureSnapshot = CaptureGateway.Snapshot()
    private var captureObserverId: Long? = null
    private var pendingProjectionAfterOverlaySettings = false
    private var pendingPermissionRationale = false
    private var pendingProjectionRationale = false
    private var pendingOverlayRationale = false
    private var activityStarted = false
    private var libraryObserverRegistered = false
    private var libraryLoadGeneration = 0
    private var welcomeReturnsToSettings = false
    private var libraryContainer: LinearLayout? = null
    private var libraryVideos: List<RecordingLibrary.Video> = emptyList()
    private var libraryLoading = false
    private var libraryError: String? = null
    private val libraryCards = LinkedHashMap<Uri, View>()
    private val libraryThumbnails = LinkedHashMap<Uri, ImageView>()
    private val loadingThumbnailUris = mutableSetOf<Uri>()
    private val loadedThumbnailUris = mutableSetOf<Uri>()
    private val libraryExecutor: ExecutorService = Executors.newFixedThreadPool(2)
    private val libraryObserver = object : ContentObserver(Handler(Looper.getMainLooper())) {
        override fun onChange(selfChange: Boolean, uri: Uri?) {
            if (page == Page.LIBRARY) refreshLibrary()
        }
    }
    private var systemThermalStatus: Int? = null
    private var lastGamingMetricsUpdateMs = 0L
    private val mainHandler = Handler(Looper.getMainLooper())
    private val gamingMetricValues = mutableMapOf<GamingMetric, TextView>()
    private val gamingModeStatusLabels = mutableListOf<TextView>()
    private val gamingEffectiveStateLabels = mutableListOf<TextView>()
    private val gamingEffectLabels = mutableListOf<TextView>()
    private val gamingMonitorRefresh = object : Runnable {
        override fun run() {
            if (!activityStarted || page != Page.GAMING_MONITOR) return
            systemThermalStatus = readSystemThermalStatus()
            updateGamingMetrics()
            mainHandler.postDelayed(this, GAMING_MONITOR_REFRESH_MS)
        }
    }

    override fun attachBaseContext(newBase: android.content.Context) {
        super.attachBaseContext(LocaleHelper.wrap(newBase))
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        preferences = getSharedPreferences(PREFERENCES_NAME, MODE_PRIVATE)
        pendingProjectionAfterOverlaySettings =
            savedInstanceState?.getBoolean(STATE_PENDING_OVERLAY_SETTINGS) == true
        pendingPermissionRationale =
            savedInstanceState?.getBoolean(STATE_PENDING_PERMISSION_RATIONALE) == true
        pendingProjectionRationale =
            savedInstanceState?.getBoolean(STATE_PENDING_PROJECTION_RATIONALE) == true
        pendingOverlayRationale =
            savedInstanceState?.getBoolean(STATE_PENDING_OVERLAY_RATIONALE) == true
        welcomeReturnsToSettings =
            savedInstanceState?.getBoolean(STATE_WELCOME_RETURNS_TO_SETTINGS) == true
        CaptureGateway.initialize(this)
        captureSnapshot = CaptureGateway.currentSnapshot()
        palette = currentPalette()
        applySystemBars()

        val root = FrameLayout(this)
        root.layoutDirection = View.LAYOUT_DIRECTION_LOCALE
        backdrop = LiquidBackdropView(this, palette)
        applyVisualEffects()
        root.addView(
            backdrop,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT,
            ),
        )

        pageHost = FrameLayout(this).apply {
            layoutDirection = View.LAYOUT_DIRECTION_LOCALE
            clipChildren = false
            clipToPadding = false
            setOnApplyWindowInsetsListener { view, insets ->
                val insetPadding = if (
                    android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.R
                ) {
                    val systemBars = insets.getInsets(
                        android.view.WindowInsets.Type.systemBars() or
                            android.view.WindowInsets.Type.displayCutout(),
                    )
                    intArrayOf(
                        systemBars.left,
                        systemBars.top,
                        systemBars.right,
                        systemBars.bottom,
                    )
                } else {
                    @Suppress("DEPRECATION")
                    intArrayOf(
                        insets.systemWindowInsetLeft,
                        insets.systemWindowInsetTop,
                        insets.systemWindowInsetRight,
                        insets.systemWindowInsetBottom,
                    )
                }
                view.setPadding(insetPadding[0], insetPadding[1], insetPadding[2], insetPadding[3])
                insets
            }
        }
        root.addView(
            pageHost,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT,
            ),
        )
        setContentView(root)
        root.requestApplyInsets()

        page = savedInstanceState
            ?.getString(STATE_PAGE)
            ?.let { runCatching { Page.valueOf(it) }.getOrNull() }
            ?: if (preferences.getBoolean(KEY_WELCOME_COMPLETED, false)) {
                Page.HOME
            } else {
                Page.WELCOME
            }
        showPage(page, animate = false)
        when {
            pendingPermissionRationale -> mainHandler.post { requestCapturePermissions() }
            pendingProjectionRationale -> mainHandler.post { requestScreenCapture() }
            pendingOverlayRationale -> mainHandler.post { showOverlayPermissionRationale() }
        }
    }

    override fun onStart() {
        super.onStart()
        activityStarted = true
        captureObserverId = CaptureGateway.observe(::onCaptureSnapshot)
        registerLibraryObserver()
        startGamingMonitorRefresh()
    }

    override fun onStop() {
        activityStarted = false
        mainHandler.removeCallbacks(gamingMonitorRefresh)
        captureObserverId?.let(CaptureGateway::removeObserver)
        captureObserverId = null
        unregisterLibraryObserver()
        super.onStop()
    }

    override fun onResume() {
        super.onResume()
        if (page == Page.LIBRARY) refreshLibrary()
        if (pendingProjectionAfterOverlaySettings) {
            pendingProjectionAfterOverlaySettings = false
            requestScreenCapture()
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putString(STATE_PAGE, page.name)
        outState.putBoolean(STATE_PENDING_OVERLAY_SETTINGS, pendingProjectionAfterOverlaySettings)
        outState.putBoolean(STATE_PENDING_PERMISSION_RATIONALE, pendingPermissionRationale)
        outState.putBoolean(STATE_PENDING_PROJECTION_RATIONALE, pendingProjectionRationale)
        outState.putBoolean(STATE_PENDING_OVERLAY_RATIONALE, pendingOverlayRationale)
        outState.putBoolean(STATE_WELCOME_RETURNS_TO_SETTINGS, welcomeReturnsToSettings)
        super.onSaveInstanceState(outState)
    }

    override fun onDestroy() {
        libraryLoadGeneration += 1
        libraryExecutor.shutdownNow()
        super.onDestroy()
    }

    @Deprecated("Use Activity Result APIs when a dependency-free contract is available.")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != REQUEST_SCREEN_CAPTURE) return
        if (resultCode != RESULT_OK || data == null) {
            CaptureGateway.updateUiState(CaptureGateway.State.IDLE)
            Toast.makeText(this, R.string.capture_projection_denied, Toast.LENGTH_SHORT).show()
            return
        }
        when (val adaptation = CaptureSettingsAdapter.adapt(this, currentCaptureSettings())) {
            is CaptureSettingsAdaptation.Unsupported -> {
                CaptureGateway.updateUiState(CaptureGateway.State.IDLE)
                Toast.makeText(this, adaptation.reason, Toast.LENGTH_LONG).show()
            }
            is CaptureSettingsAdaptation.Supported -> {
                adaptation.warning?.let {
                    Toast.makeText(this, it, Toast.LENGTH_LONG).show()
                }
                CaptureGateway.startNewSession(this, resultCode, data, adaptation.settings)
            }
        }
    }

    @Deprecated("Required for the platform permission request without adding dependencies.")
    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<out String>,
        grantResults: IntArray,
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode != REQUEST_CAPTURE_PERMISSIONS) return
        // POST_NOTIFICATIONS es opcional: su denegación no impide grabar. Solo
        // las permisos esenciales (audio y almacenamiento heredado) bloquean.
        val deniedCore = permissions.indices.any { index ->
            permissions[index] != Manifest.permission.POST_NOTIFICATIONS &&
                grantResults.getOrNull(index) != PackageManager.PERMISSION_GRANTED
        }
        if (!deniedCore) {
            requestOptionalOverlayPermission()
        } else {
            CaptureGateway.updateUiState(CaptureGateway.State.IDLE)
            Toast.makeText(this, R.string.capture_permission_denied, Toast.LENGTH_LONG).show()
        }
    }

    private fun currentPalette(): GlassPalette {
        val dark = when (preferences.getString(KEY_THEME, THEME_SYSTEM)) {
            THEME_LIGHT, THEME_CLEAR -> false
            THEME_DARK, THEME_SHADOW -> true
            else -> resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK ==
                Configuration.UI_MODE_NIGHT_YES
        }
        return if (dark) GlassPalette.dark() else GlassPalette.light()
    }

    /** Los diálogos del sistema deben seguir la paleta activa, no el tema claro base. */
    private fun dialogBuilder(): AlertDialog.Builder {
        val themed = if (palette.isDark) {
            android.view.ContextThemeWrapper(this, R.style.Theme_SmoothRec_Dark_Dialog)
        } else {
            this
        }
        return AlertDialog.Builder(themed)
    }

    private fun onCaptureSnapshot(snapshot: CaptureGateway.Snapshot) {
        val stateChanged = captureSnapshot.state != snapshot.state
        captureSnapshot = snapshot
        applyVisualEffects()
        refreshGamingModeStatus()
        if (stateChanged && ::pageHost.isInitialized) {
            showPage(page, animate = false)
        } else if (page == Page.GAMING_MONITOR) {
            updateGamingMetrics()
        }
    }

    private fun currentCaptureSettings() = CaptureSettingsSelection(
        resolution = currentResolutionKey(),
        fps = preferences.getString(KEY_FPS, DEFAULT_FPS).orEmpty(),
        quality = preferences.getString(KEY_QUALITY, DEFAULT_QUALITY).orEmpty(),
        audioSource = preferences.getString(KEY_AUDIO_SOURCE, DEFAULT_AUDIO_SOURCE).orEmpty(),
        channels = currentAudioChannelsKey(),
        microphoneEnabled = preferences.getBoolean(KEY_MICROPHONE, false),
        watermarkEnabled = preferences.getBoolean(KEY_WATERMARK, false),
        theme = currentThemeKey(),
        captureMode = currentCaptureModeKey(),
        duration = currentDurationKey(),
        bubbleOpacity = preferences.getInt(KEY_BUBBLE_OPACITY, DEFAULT_BUBBLE_OPACITY),
        safetyAlertsEnabled = preferences.getBoolean(KEY_SAFETY_ALERTS, true),
        stopOnLowStorage = preferences.getBoolean(KEY_STOP_LOW_STORAGE, false),
    )

    private fun onRecordButtonPressed() {
        when (captureSnapshot.state) {
            CaptureGateway.State.RECORDING,
            CaptureGateway.State.PAUSED,
            -> CaptureGateway.stopRecording(this)

            CaptureGateway.State.READY -> CaptureGateway.startRecording(this)
            CaptureGateway.State.STOPPED -> CaptureGateway.startRecording(this)

            CaptureGateway.State.AWAITING_PERMISSION,
            CaptureGateway.State.AWAITING_OVERLAY,
            CaptureGateway.State.AWAITING_PROJECTION,
            CaptureGateway.State.STARTING,
            CaptureGateway.State.STOPPING,
            -> Unit

            CaptureGateway.State.ERROR -> {
                if (captureSnapshot.sessionActive) {
                    CaptureGateway.endSession(this)
                } else {
                    requestCapturePermissions()
                }
            }

            CaptureGateway.State.IDLE -> requestCapturePermissions()
        }
    }

    private fun requestCapturePermissions() {
        val required = buildList {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M &&
                checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED
            ) {
                add(Manifest.permission.RECORD_AUDIO)
            }
            if (Build.VERSION.SDK_INT in Build.VERSION_CODES.M..Build.VERSION_CODES.P &&
                checkSelfPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE) !=
                PackageManager.PERMISSION_GRANTED
            ) {
                add(Manifest.permission.WRITE_EXTERNAL_STORAGE)
            }
        }
        val notifications = if (
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            listOf(Manifest.permission.POST_NOTIFICATIONS)
        } else {
            emptyList()
        }
        if (required.isEmpty()) {
            pendingPermissionRationale = false
            if (notifications.isNotEmpty()) {
                // Se pide junto al inicio, pero negarla no bloquea la grabación.
                requestPermissions(
                    notifications.toTypedArray(),
                    REQUEST_CAPTURE_PERMISSIONS,
                )
            } else {
                requestOptionalOverlayPermission()
            }
            return
        }
        val previouslyRequested = preferences.getBoolean(KEY_CAPTURE_PERMISSION_REQUESTED, false)
        val canRequestAgain = required.any(::shouldShowRequestPermissionRationale)
        if (previouslyRequested && !canRequestAgain) {
            pendingPermissionRationale = false
            CaptureGateway.updateUiState(CaptureGateway.State.IDLE)
            dialogBuilder()
                .setTitle(R.string.capture_permission_title)
                .setMessage(R.string.capture_permission_message)
                .setPositiveButton(R.string.open_app_settings) { _, _ ->
                    startActivity(
                        Intent(
                            Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                            Uri.parse("package:$packageName"),
                        ),
                    )
                }
                .setNegativeButton(android.R.string.cancel, null)
                .show()
            return
        }

        val reasons = buildList {
            if (Manifest.permission.RECORD_AUDIO in required) {
                add(getString(R.string.capture_audio_permission_reason))
            }
            if (Manifest.permission.WRITE_EXTERNAL_STORAGE in required) {
                add(getString(R.string.capture_storage_permission_reason))
            }
            if (notifications.isNotEmpty()) {
                add(getString(R.string.capture_notification_permission_reason))
            }
        }
        pendingPermissionRationale = true
        CaptureGateway.updateUiState(CaptureGateway.State.AWAITING_PERMISSION)
        dialogBuilder()
            .setTitle(R.string.capture_permission_title)
            .setMessage(reasons.joinToString("\n\n"))
            .setPositiveButton(R.string.capture_permission_continue) { _, _ ->
                pendingPermissionRationale = false
                preferences.edit().putBoolean(KEY_CAPTURE_PERMISSION_REQUESTED, true).apply()
                requestPermissions(
                    (required + notifications).toTypedArray(),
                    REQUEST_CAPTURE_PERMISSIONS,
                )
            }
            .setNegativeButton(android.R.string.cancel) { _, _ ->
                pendingPermissionRationale = false
                CaptureGateway.updateUiState(CaptureGateway.State.IDLE)
            }
            .setOnCancelListener {
                pendingPermissionRationale = false
                CaptureGateway.updateUiState(CaptureGateway.State.IDLE)
            }
            .show()
    }

    private fun requestOptionalOverlayPermission() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.M ||
            Settings.canDrawOverlays(this) ||
            preferences.getBoolean(KEY_OVERLAY_PERMISSION_PROMPTED, false)
        ) {
            requestScreenCapture()
            return
        }
        preferences.edit().putBoolean(KEY_OVERLAY_PERMISSION_PROMPTED, true).apply()
        CaptureGateway.updateUiState(CaptureGateway.State.AWAITING_OVERLAY)
        showOverlayPermissionRationale()
    }

    private fun showOverlayPermissionRationale() {
        pendingOverlayRationale = true
        dialogBuilder()
            .setTitle(R.string.capture_overlay_title)
            .setMessage(R.string.capture_overlay_message)
            .setPositiveButton(R.string.capture_overlay_enable) { _, _ ->
                pendingOverlayRationale = false
                pendingProjectionAfterOverlaySettings = true
                try {
                    startActivity(
                        Intent(
                            Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                            Uri.parse("package:$packageName"),
                        ),
                    )
                } catch (_: ActivityNotFoundException) {
                    pendingProjectionAfterOverlaySettings = false
                    Toast.makeText(
                        this,
                        R.string.capture_overlay_unavailable,
                        Toast.LENGTH_LONG,
                    ).show()
                    requestScreenCapture()
                }
            }
            .setNegativeButton(R.string.capture_overlay_continue) { _, _ ->
                pendingOverlayRationale = false
                requestScreenCapture()
            }
            .setOnCancelListener {
                pendingOverlayRationale = false
                requestScreenCapture()
            }
            .show()
    }

    private fun requestScreenCapture() {
        val manager = getSystemService(MediaProjectionManager::class.java)
        if (manager == null) {
            pendingProjectionRationale = false
            CaptureGateway.updateUiState(
                CaptureGateway.State.ERROR,
                getString(R.string.capture_start_failed, "MediaProjection unavailable"),
            )
            return
        }
        CaptureGateway.updateUiState(CaptureGateway.State.AWAITING_PROJECTION)
        pendingProjectionRationale = true
        dialogBuilder()
            .setTitle(R.string.capture_projection_rationale_title)
            .setMessage(R.string.capture_projection_rationale)
            .setPositiveButton(R.string.capture_projection_continue) { _, _ ->
                pendingProjectionRationale = false
                val consentIntent =
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                        val config = if (currentCaptureModeKey() ==
                            CaptureModeOption.FULL_SCREEN.key
                        ) {
                            MediaProjectionConfig.createConfigForDefaultDisplay()
                        } else {
                            MediaProjectionConfig.createConfigForUserChoice()
                        }
                        manager.createScreenCaptureIntent(config)
                    } else {
                        // Android 6–13 solo permite capturar la pantalla completa.
                        manager.createScreenCaptureIntent()
                    }
                try {
                    startActivityForResult(consentIntent, REQUEST_SCREEN_CAPTURE)
                } catch (exception: ActivityNotFoundException) {
                    CaptureGateway.updateUiState(
                        CaptureGateway.State.ERROR,
                        getString(
                            R.string.capture_start_failed,
                            exception.localizedMessage ?: exception.javaClass.simpleName,
                        ),
                    )
                } catch (exception: SecurityException) {
                    CaptureGateway.updateUiState(
                        CaptureGateway.State.ERROR,
                        getString(
                            R.string.capture_start_failed,
                            exception.localizedMessage ?: exception.javaClass.simpleName,
                        ),
                    )
                }
            }
            .setNegativeButton(android.R.string.cancel) { _, _ ->
                pendingProjectionRationale = false
                CaptureGateway.updateUiState(CaptureGateway.State.IDLE)
            }
            .setOnCancelListener {
                pendingProjectionRationale = false
                CaptureGateway.updateUiState(CaptureGateway.State.IDLE)
            }
            .show()
    }

    private fun applySystemBars() {
        palette = currentPalette()
        window.statusBarColor = Color.TRANSPARENT
        window.navigationBarColor = Color.TRANSPARENT
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.R) {
            window.setDecorFitsSystemWindows(false)
        }
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.Q) {
            window.isNavigationBarContrastEnforced = false
            window.isStatusBarContrastEnforced = false
        }

        var flags = View.SYSTEM_UI_FLAG_LAYOUT_STABLE or
            View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN or
            View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
        if (!palette.isDark) {
            flags = flags or View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR
            if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O) {
                flags = flags or View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR
            }
        }
        window.decorView.systemUiVisibility = flags
    }

    @Suppress("DEPRECATION")
    override fun onBackPressed() {
        when (page) {
            Page.HOME -> super.onBackPressed()
            Page.GAMING_SETTINGS -> showPage(Page.GAMING_MONITOR, animate = true)
            Page.WELCOME -> if (welcomeReturnsToSettings) {
                showPage(Page.SETTINGS, animate = true)
            } else {
                super.onBackPressed()
            }
            Page.GAMING_MONITOR,
            Page.SETTINGS,
            Page.LIBRARY,
            Page.CREDITS,
            Page.UPDATER,
            -> showPage(Page.HOME, animate = true)
        }
    }

    private fun showPage(target: Page, animate: Boolean) {
        page = target
        if (target != Page.LIBRARY) libraryContainer = null
        if (target == Page.GAMING_MONITOR) lastGamingMetricsUpdateMs = 0L
        mainHandler.removeCallbacks(gamingMonitorRefresh)
        if (target == Page.GAMING_MONITOR) startGamingMonitorRefresh()
        gamingMetricValues.clear()
        gamingModeStatusLabels.clear()
        gamingEffectiveStateLabels.clear()
        gamingEffectLabels.clear()
        val scrollView = ScrollView(this).apply {
            layoutDirection = View.LAYOUT_DIRECTION_LOCALE
            isFillViewport = true
            clipToPadding = false
            overScrollMode = View.OVER_SCROLL_NEVER
            setBackgroundColor(Color.TRANSPARENT)
        }
        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(22.dp, 20.dp, 22.dp, 28.dp)
        }
        scrollView.addView(
            content,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ),
        )

        content.addView(buildHeader(target))
        content.addView(space(24))

        when (target) {
            Page.HOME -> buildHome(content)
            Page.SETTINGS -> buildSettings(content)
            Page.LIBRARY -> buildLibrary(content)
            Page.GAMING_MONITOR -> buildGamingMonitor(content)
            Page.GAMING_SETTINGS -> buildGamingSettings(content)
            Page.WELCOME -> buildWelcome(content)
            Page.CREDITS -> buildCredits(content)
            Page.UPDATER -> buildUpdater(content)
        }

        val oldPages = (0 until pageHost.childCount).map(pageHost::getChildAt)
        pageHost.addView(
            scrollView,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT,
            ),
        )
        if (target == Page.LIBRARY) {
            scrollView.setOnScrollChangeListener { view, _, _, _, _ ->
                if (view is ScrollView && !isFinishing && !isDestroyed) {
                    loadVisibleThumbnails(view)
                }
            }
            scrollView.post {
                if (!isFinishing && !isDestroyed) loadVisibleThumbnails(scrollView)
            }
        }

        if (animate && animationsAllowed()) {
            scrollView.alpha = 0f
            scrollView.translationX = 12.dp.toFloat()
            scrollView.animate()
                .alpha(1f)
                .translationX(0f)
                .setDuration(PAGE_ANIMATION_MS)
                .setInterpolator(DecelerateInterpolator())
                .start()
            oldPages.forEach { oldPage ->
                oldPage.animate()
                    .alpha(0f)
                    .translationX((-10).dp.toFloat())
                    .setDuration(PAGE_ANIMATION_MS / 2)
                    .withEndAction {
                        if (oldPage.parent === pageHost) pageHost.removeView(oldPage)
                    }
                    .start()
            }
        } else {
            oldPages.forEach(pageHost::removeView)
        }
    }

    private fun buildHeader(target: Page): View {
        val header = LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            orientation = LinearLayout.HORIZONTAL
        }
        val brand = FrameLayout(this).apply {
            background = GlassSkin.surface(this@MainActivity, palette, 17)
            elevation = 5.dp.toFloat()
            contentDescription = getString(R.string.brand_mark_description)
        }
        brand.addView(
            GlassIconView(this, GlassIcon.BRAND, palette),
            FrameLayout.LayoutParams(26.dp, 26.dp, Gravity.CENTER),
        )
        header.addView(brand, LinearLayout.LayoutParams(50.dp, 50.dp))

        val titleBlock = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(14.dp, 0, 0, 0)
        }
        val title = when (target) {
            Page.HOME -> getString(R.string.app_name)
            Page.SETTINGS -> getString(R.string.settings_title)
            Page.LIBRARY -> getString(R.string.library_title)
            Page.GAMING_MONITOR -> getString(R.string.gaming_monitor_title)
            Page.GAMING_SETTINGS -> getString(R.string.gaming_settings_title)
            Page.WELCOME -> getString(R.string.welcome_title)
            Page.CREDITS -> getString(R.string.credits_title)
            Page.UPDATER -> getString(R.string.updater_title)
        }
        val subtitle = when (target) {
            Page.HOME -> getString(R.string.brand_subtitle)
            Page.SETTINGS -> getString(R.string.settings_subtitle)
            Page.LIBRARY -> getString(R.string.library_subtitle)
            Page.GAMING_MONITOR -> getString(R.string.gaming_monitor_subtitle)
            Page.GAMING_SETTINGS -> getString(R.string.gaming_settings_subtitle)
            Page.WELCOME -> getString(R.string.welcome_subtitle)
            Page.CREDITS -> getString(R.string.credits_subtitle)
            Page.UPDATER -> getString(R.string.updater_subtitle)
        }
        titleBlock.addView(label(title, 18f, palette.textPrimary, bold = true))
        titleBlock.addView(space(2))
        titleBlock.addView(label(subtitle, 12f, palette.textSecondary))
        header.addView(
            titleBlock,
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f),
        )

        val isHome = target == Page.HOME
        val backTarget = when (target) {
            Page.GAMING_SETTINGS -> Page.GAMING_MONITOR
            Page.CREDITS, Page.UPDATER -> Page.SETTINGS
            Page.WELCOME -> if (welcomeReturnsToSettings) Page.SETTINGS else Page.HOME
            Page.HOME -> Page.HOME
            else -> Page.HOME
        }
        val action = iconButton(
            icon = if (isHome) GlassIcon.SETTINGS else GlassIcon.BACK,
            description = getString(
                if (isHome) R.string.open_settings else R.string.back_to_previous,
            ),
        ) {
            showPage(if (isHome) Page.SETTINGS else backTarget, animate = true)
        }
        header.addView(action, LinearLayout.LayoutParams(48.dp, 48.dp))
        return header
    }

    private fun buildHome(parent: LinearLayout) {
        parent.addView(statusBadge())
        parent.addView(space(20))
        parent.addView(label(getString(R.string.home_headline), 28f, palette.textPrimary, bold = true))
        parent.addView(space(7))
        parent.addView(
            label(
                getString(R.string.home_description),
                15f,
                palette.textSecondary,
            ),
        )
        parent.addView(space(20))

        val hero = glassPanel(radius = 30, elevation = 10)
        val heroContent = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(20.dp, 22.dp, 20.dp, 22.dp)
        }
        heroContent.addView(
            label(getString(R.string.recording_control_label), 11f, palette.accent, bold = true)
                .apply { letterSpacing = 0.12f },
        )
        heroContent.addView(space(20))

        val recordButton = FrameLayout(this).apply {
            background = GlassSkin.surface(this@MainActivity, palette, 100, highlighted = true)
            elevation = 14.dp.toFloat()
            isClickable = true
            isFocusable = true
            contentDescription = getString(
                if (shouldStopCapture()) {
                    R.string.capture_action_stop
                } else {
                    R.string.capture_action_start
                },
            )
            isEnabled = captureSnapshot.state !in setOf(
                CaptureGateway.State.AWAITING_PERMISSION,
                CaptureGateway.State.AWAITING_OVERLAY,
                CaptureGateway.State.AWAITING_PROJECTION,
                CaptureGateway.State.STARTING,
                CaptureGateway.State.STOPPING,
            )
            alpha = if (isEnabled) 1f else 0.72f
            setOnClickListener { onRecordButtonPressed() }
        }
        val recordCore = FrameLayout(this).apply {
            background = GlassSkin.circle(palette)
        }
        recordCore.addView(
            GlassIconView(
                this,
                if (shouldStopCapture()) GlassIcon.STOP else GlassIcon.RECORD,
                palette,
            ),
            FrameLayout.LayoutParams(28.dp, 28.dp, Gravity.CENTER),
        )
        recordButton.addView(
            recordCore,
            FrameLayout.LayoutParams(68.dp, 68.dp, Gravity.CENTER),
        )
        addTouchFeedback(recordButton)
        heroContent.addView(recordButton, LinearLayout.LayoutParams(156.dp, 156.dp))
        heroContent.addView(space(16))
        heroContent.addView(
            label(captureActionLabel(), 18f, palette.textPrimary, bold = true),
        )
        heroContent.addView(space(6))
        heroContent.addView(
            label(
                captureDescription(),
                13f,
                palette.textSecondary,
                centered = true,
            ),
        )
        hero.addView(heroContent)
        parent.addView(hero, matchWidth())

        parent.addView(space(18))
        parent.addView(sectionKicker(getString(R.string.selected_capture_settings)))
        parent.addView(space(10))

        val telemetry = captureSnapshot.telemetry.takeIf {
            captureSnapshot.state == CaptureGateway.State.RECORDING ||
                captureSnapshot.state == CaptureGateway.State.PAUSED
        }
        val actualResolution = if (telemetry != null) {
            if (telemetry.width > 0 && telemetry.height > 0) {
                "${telemetry.width}×${telemetry.height}"
            } else {
                getString(R.string.capture_metric_unavailable)
            }
        } else {
            currentResolutionLabel()
        }
        val actualFps = if (telemetry != null) {
            if (telemetry.effectiveFps > 0) {
                "${telemetry.effectiveFps} FPS"
            } else {
                getString(R.string.capture_metric_unavailable)
            }
        } else {
            preferences.getString(KEY_FPS, DEFAULT_FPS).orEmpty()
        }
        val stats = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
        }
        stats.addView(
            metricPanel(
                GlassIcon.RESOLUTION,
                getString(R.string.resolution),
                actualResolution,
            ),
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginEnd = 6.dp
            },
        )
        stats.addView(
            metricPanel(
                GlassIcon.FPS,
                getString(R.string.frame_rate),
                actualFps,
            ),
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginStart = 6.dp
            }
        )
        parent.addView(stats)

        parent.addView(space(12))
        parent.addView(
            actionPanel(
                GlassIcon.LIBRARY,
                getString(R.string.library_action),
                getString(R.string.library_action_subtitle),
            ) {
                showPage(Page.LIBRARY, animate = true)
            },
            matchWidth(),
        )
        parent.addView(space(12))
        parent.addView(
            gamingModePanel(),
            matchWidth(),
        )
        parent.addView(space(16))
        parent.addView(
            label(
                getString(R.string.preview_disclaimer),
                12f,
                palette.textSecondary,
                centered = true,
            ),
        )
    }

    private fun buildSettings(parent: LinearLayout) {
        parent.addView(
            infoPanel(
                GlassIcon.SPARKLE,
                getString(R.string.settings_preview_title),
                getString(R.string.settings_preview_message),
            ),
            matchWidth(),
        )
        parent.addView(space(20))

        addSettingsGroup(
            parent,
            getString(R.string.capture_group),
            listOf(
                SettingRow(
                    GlassIcon.RESOLUTION,
                    getString(R.string.resolution),
                    getString(R.string.resolution_description),
                    KEY_RESOLUTION,
                    R.array.resolution_options,
                    DEFAULT_RESOLUTION,
                ),
                SettingRow(
                    GlassIcon.FPS,
                    getString(R.string.frame_rate),
                    getString(R.string.fps_description),
                    KEY_FPS,
                    R.array.fps_options,
                    DEFAULT_FPS,
                ),
                SettingRow(
                    GlassIcon.QUALITY,
                    getString(R.string.video_quality),
                    getString(R.string.quality_description),
                    KEY_QUALITY,
                    R.array.quality_options,
                    DEFAULT_QUALITY,
                ),
            ),
        )
        parent.addView(space(14))

        addSettingsGroup(
            parent,
            getString(R.string.audio_group),
            listOf(
                SettingRow(
                    GlassIcon.AUDIO,
                    getString(R.string.audio_source),
                    getString(R.string.audio_source_description),
                    KEY_AUDIO_SOURCE,
                    R.array.audio_source_options,
                    DEFAULT_AUDIO_SOURCE,
                ),
                SettingRow(
                    GlassIcon.AUDIO,
                    getString(R.string.audio_channels),
                    getString(R.string.audio_channels_description),
                    KEY_AUDIO_CHANNELS,
                    R.array.audio_channel_options,
                    DEFAULT_AUDIO_CHANNELS,
                ),
            ),
            addMicrophoneToggle = true,
        )
        parent.addView(space(14))

        addSettingsGroup(
            parent,
            getString(R.string.recording_group),
            listOf(
                SettingRow(
                    GlassIcon.RESOLUTION,
                    getString(R.string.capture_mode),
                    getString(R.string.capture_mode_description),
                    KEY_CAPTURE_MODE,
                    R.array.capture_mode_options,
                    DEFAULT_CAPTURE_MODE,
                ),
                SettingRow(
                    GlassIcon.FPS,
                    getString(R.string.duration),
                    getString(R.string.duration_description),
                    KEY_DURATION,
                    R.array.duration_options,
                    DEFAULT_DURATION,
                ),
                SettingRow(
                    GlassIcon.THEME,
                    getString(R.string.bubble_opacity),
                    getString(R.string.bubble_opacity_description),
                    KEY_BUBBLE_OPACITY,
                    R.array.bubble_opacity_options,
                    "70%",
                ),
            ),
            addSafetyToggles = true,
        )
        parent.addView(space(14))

        addSettingsGroup(
            parent,
            getString(R.string.appearance_group),
            listOf(
                SettingRow(
                    GlassIcon.THEME,
                    getString(R.string.theme),
                    getString(R.string.theme_description),
                    KEY_THEME,
                    R.array.theme_options,
                    THEME_SYSTEM,
                ),
                SettingRow(
                    GlassIcon.BRAND,
                    getString(R.string.language),
                    getString(R.string.language_description),
                    KEY_LANGUAGE,
                    0,
                    LANGUAGE_AUTO,
                ),
            ),
            addWatermarkToggle = true,
        )
        parent.addView(space(14))
        parent.addView(
            actionPanel(
                GlassIcon.SPARKLE,
                getString(R.string.welcome_revisit_title),
                getString(R.string.welcome_revisit_subtitle),
            ) {
                welcomeReturnsToSettings = true
                showPage(Page.WELCOME, animate = true)
            },
            matchWidth(),
        )
        parent.addView(space(10))
        parent.addView(
            actionPanel(
                GlassIcon.BRAND,
                getString(R.string.credits_title),
                getString(R.string.credits_subtitle),
            ) { showPage(Page.CREDITS, animate = true) },
            matchWidth(),
        )
        parent.addView(space(10))
        parent.addView(
            actionPanel(
                GlassIcon.SETTINGS,
                getString(R.string.updater_title),
                getString(R.string.updater_subtitle),
            ) { showPage(Page.UPDATER, animate = true) },
            matchWidth(),
        )
    }

    private fun addSettingsGroup(
        parent: LinearLayout,
        heading: String,
        rows: List<SettingRow>,
        addMicrophoneToggle: Boolean = false,
        addWatermarkToggle: Boolean = false,
        addSafetyToggles: Boolean = false,
    ) {
        val panel = glassPanel(radius = 24, elevation = 5)
        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(17.dp, 16.dp, 17.dp, 10.dp)
        }
        content.addView(sectionKicker(heading))
        content.addView(space(8))

        val trailingToggles = addMicrophoneToggle || addWatermarkToggle || addSafetyToggles
        rows.forEachIndexed { index, row ->
            content.addView(settingOption(row))
            if (index != rows.lastIndex || trailingToggles) {
                content.addView(divider())
            }
        }

        if (addSafetyToggles) {
            content.addView(
                toggleRow(
                    GlassIcon.SPARKLE,
                    getString(R.string.safety_alerts),
                    getString(R.string.safety_alerts_description),
                    KEY_SAFETY_ALERTS,
                    defaultValue = true,
                ),
            )
            content.addView(divider())
            content.addView(
                toggleRow(
                    GlassIcon.LIBRARY,
                    getString(R.string.stop_low_storage),
                    getString(R.string.stop_low_storage_description),
                    KEY_STOP_LOW_STORAGE,
                    defaultValue = false,
                ),
            )
        }

        if (addMicrophoneToggle) {
            content.addView(
                toggleRow(
                    GlassIcon.MICROPHONE,
                    getString(R.string.microphone),
                    getString(R.string.microphone_description),
                    KEY_MICROPHONE,
                    defaultValue = false,
                ),
            )
        }
        if (addWatermarkToggle) {
            content.addView(
                toggleRow(
                    GlassIcon.WATERMARK,
                    getString(R.string.watermark),
                    getString(R.string.watermark_description),
                    KEY_WATERMARK,
                    defaultValue = false,
                ),
            )
        }
        panel.addView(content)
        parent.addView(panel, matchWidth())
    }

    private fun settingOption(row: SettingRow): View {
        val storedValue = when (row.preferenceKey) {
            KEY_RESOLUTION -> currentResolutionLabel()
            KEY_AUDIO_CHANNELS -> currentAudioChannelsLabel()
            KEY_LANGUAGE -> currentLanguageLabel()
            KEY_AUDIO_SOURCE -> currentAudioSourceLabel()
            KEY_QUALITY -> currentQualityLabel()
            KEY_THEME -> currentThemeLabel()
            KEY_CAPTURE_MODE -> currentCaptureModeLabel()
            KEY_DURATION -> currentDurationLabel()
            KEY_BUBBLE_OPACITY -> currentBubbleOpacityLabel()
            else -> preferences.getString(row.preferenceKey, row.defaultValue).orEmpty()
        }
        val selected = storedValue
        val container = LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            orientation = LinearLayout.HORIZONTAL
            minimumHeight = 68.dp
            isClickable = true
            isFocusable = true
            contentDescription = getString(R.string.choose_value, row.title, selected)
            setOnClickListener { openSetting(row) }
        }
        val iconBox = iconBox(row.icon, 38)
        container.addView(iconBox, LinearLayout.LayoutParams(38.dp, 38.dp))

        val textBlock = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(12.dp, 10.dp, 8.dp, 10.dp)
        }
        textBlock.addView(label(row.title, 14f, palette.textPrimary, bold = true))
        textBlock.addView(space(3))
        textBlock.addView(label(row.description, 11f, palette.textSecondary))
        container.addView(
            textBlock,
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f),
        )
        container.addView(valueChip(selected))
        container.addView(
            label("›", 24f, palette.textSecondary).apply {
                gravity = Gravity.CENTER
                setPadding(8.dp, 0, 0, 0)
            },
        )
        addTouchFeedback(container)
        return container
    }

    private fun toggleRow(
        icon: GlassIcon,
        title: String,
        description: String,
        preferenceKey: String,
        defaultValue: Boolean,
    ): View {
        val row = LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            orientation = LinearLayout.HORIZONTAL
            minimumHeight = 68.dp
        }
        row.addView(iconBox(icon, 38), LinearLayout.LayoutParams(38.dp, 38.dp))
        val textBlock = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(12.dp, 10.dp, 8.dp, 10.dp)
        }
        textBlock.addView(label(title, 14f, palette.textPrimary, bold = true))
        textBlock.addView(space(3))
        textBlock.addView(label(description, 11f, palette.textSecondary))
        row.addView(
            textBlock,
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f),
        )

        val toggle = GlassToggleView(
            context = this,
            palette = palette,
            checked = preferences.getBoolean(preferenceKey, defaultValue),
            animationsEnabled = animationsAllowed(),
        ).apply {
            contentDescription = getString(R.string.toggle_setting, title)
            setOnCheckedChangeListener { checked ->
                preferences.edit().putBoolean(preferenceKey, checked).apply()
            }
        }
        row.addView(toggle, LinearLayout.LayoutParams(48.dp, 30.dp))
        return row
    }

    private fun buildLibrary(parent: LinearLayout) {
        parent.addView(
            label(
                getString(R.string.library_location),
                13f,
                palette.textSecondary,
            ),
            matchWidth(),
        )
        parent.addView(space(12))
        val refresh = actionPanel(
            GlassIcon.LIBRARY,
            getString(R.string.library_refresh),
            getString(R.string.library_refresh_subtitle),
        ) { refreshLibrary() }
        parent.addView(refresh, matchWidth())
        parent.addView(space(14))
        libraryContainer = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
        }
        parent.addView(libraryContainer, matchWidth())
        refreshLibrary()
    }

    private fun registerLibraryObserver() {
        if (libraryObserverRegistered) return
        contentResolver.registerContentObserver(
            MediaStore.Video.Media.EXTERNAL_CONTENT_URI,
            true,
            libraryObserver,
        )
        libraryObserverRegistered = true
    }

    private fun unregisterLibraryObserver() {
        if (!libraryObserverRegistered) return
        contentResolver.unregisterContentObserver(libraryObserver)
        libraryObserverRegistered = false
    }

    private fun refreshLibrary() {
        if (page != Page.LIBRARY) return
        val container = libraryContainer ?: return
        val generation = ++libraryLoadGeneration
        libraryLoading = true
        libraryError = null
        loadingThumbnailUris.clear()
        loadedThumbnailUris.clear()
        libraryCards.clear()
        libraryThumbnails.clear()
        renderLibrary()
        libraryExecutor.execute {
            val result = runCatching { RecordingLibrary.query(applicationContext) }
            mainHandler.post {
                if (generation != libraryLoadGeneration || page != Page.LIBRARY ||
                    isFinishing || isDestroyed
                ) {
                    return@post
                }
                libraryLoading = false
                result.onSuccess {
                    libraryVideos = it
                    libraryError = null
                }.onFailure { error ->
                    Log.e(TAG, "Could not query the recording library", error)
                    libraryVideos = emptyList()
                    libraryError = getString(R.string.library_unknown_error)
                }
                if (libraryContainer === container) {
                    renderLibrary()
                    pageHost.post {
                        if (!isFinishing && !isDestroyed) {
                            (pageHost.getChildAt(pageHost.childCount - 1) as? ScrollView)
                                ?.let(::loadVisibleThumbnails)
                        }
                    }
                }
            }
        }
    }

    private fun renderLibrary() {
        val container = libraryContainer ?: return
        container.removeAllViews()
        when {
            libraryLoading -> {
                container.addView(
                    infoPanel(
                        GlassIcon.LIBRARY,
                        getString(R.string.library_loading),
                        getString(R.string.library_loading_description),
                    ),
                    matchWidth(),
                )
            }
            libraryError != null -> {
                container.addView(
                    infoPanel(
                        GlassIcon.LIBRARY,
                        getString(R.string.library_load_error),
                        libraryError.orEmpty(),
                    ),
                    matchWidth(),
                )
            }
            libraryVideos.isEmpty() -> {
                container.addView(
                    infoPanel(
                        GlassIcon.LIBRARY,
                        getString(R.string.library_empty_title),
                        getString(R.string.library_empty_message),
                    ),
                    matchWidth(),
                )
            }
            else -> libraryVideos.forEach { video ->
                val card = recordingCard(video)
                libraryCards[video.uri] = card
                container.addView(card, matchWidth())
                container.addView(space(12))
            }
        }
    }

    private fun recordingCard(video: RecordingLibrary.Video): View {
        val panel = glassPanel(radius = 22, elevation = 5)
        val body = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(14.dp, 14.dp, 14.dp, 14.dp)
            isClickable = true
            isFocusable = true
            contentDescription = getString(R.string.library_play, video.name)
            setOnClickListener { playRecording(video) }
        }
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val thumbnail = ImageView(this).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
            background = GlassSkin.surface(this@MainActivity, palette, 14, highlighted = true)
            contentDescription = getString(R.string.library_thumbnail, video.name)
        }
        row.addView(thumbnail, LinearLayout.LayoutParams(112.dp, 78.dp))
        libraryThumbnails[video.uri] = thumbnail
        val details = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(12.dp, 0, 0, 0)
        }
        details.addView(
            label(video.name, 14f, palette.textPrimary, bold = true).apply {
                maxLines = 2
                ellipsize = android.text.TextUtils.TruncateAt.END
            },
        )
        details.addView(space(6))
        val dimensions = if (video.width > 0 && video.height > 0) {
            "${video.width}×${video.height}"
        } else {
            getString(R.string.capture_metric_unavailable)
        }
        details.addView(
            label(
                getString(
                    R.string.library_video_details,
                    formatDuration(video.durationMs),
                    dimensions,
                    formatRecordingDate(video.dateAddedSeconds),
                ),
                11f,
                palette.textSecondary,
            ),
        )
        row.addView(
            details,
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f),
        )
        body.addView(row)
        body.addView(space(12))
        val actions = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.END
        }
        actions.addView(smallAction(R.string.library_play_action) { playRecording(video) })
        actions.addView(spaceHorizontal(8))
        actions.addView(smallAction(R.string.library_share_action) { shareRecording(video) })
        actions.addView(spaceHorizontal(8))
        actions.addView(smallAction(R.string.library_delete_action) { confirmDelete(video) })
        body.addView(actions)
        panel.addView(body)
        return panel
    }

    private fun loadVisibleThumbnails(scrollView: ScrollView) {
        val container = libraryContainer ?: return
        val viewportTop = scrollView.scrollY - 240.dp
        val viewportBottom = scrollView.scrollY + scrollView.height + 240.dp
        val generation = libraryLoadGeneration
        libraryCards.forEach { (uri, card) ->
            val top = container.top + card.top
            val bottom = top + card.height
            val isVisible = bottom >= viewportTop && top <= viewportBottom
            val image = libraryThumbnails[uri] ?: return@forEach
            if (!isVisible) {
                if (loadedThumbnailUris.remove(uri)) image.setImageDrawable(null)
                return@forEach
            }
            if (uri in loadingThumbnailUris || uri in loadedThumbnailUris) return@forEach
            loadingThumbnailUris.add(uri)
            libraryExecutor.execute {
                val bitmap = runCatching {
                    RecordingLibrary.thumbnail(applicationContext, uri)
                }.getOrNull()
                mainHandler.post {
                    if (generation != libraryLoadGeneration || isFinishing || isDestroyed) {
                        bitmap?.recycle()
                        return@post
                    }
                    loadingThumbnailUris.remove(uri)
                    val currentScroll = pageHost.getChildAt(pageHost.childCount - 1) as? ScrollView
                    val currentCard = libraryCards[uri]
                    val stillVisible = currentScroll != null && currentCard != null &&
                        container.top + currentCard.top + currentCard.height >=
                        currentScroll.scrollY - 240.dp &&
                        container.top + currentCard.top <=
                        currentScroll.scrollY + currentScroll.height + 240.dp
                    if (libraryThumbnails[uri] === image &&
                        image.isAttachedToWindow &&
                        page == Page.LIBRARY &&
                        stillVisible
                    ) {
                        if (bitmap != null) image.setImageBitmap(bitmap)
                        loadedThumbnailUris.add(uri)
                    } else {
                        bitmap?.recycle()
                    }
                }
            }
        }
    }

    private fun smallAction(titleRes: Int, action: () -> Unit): TextView =
        label(getString(titleRes), 12f, palette.accent, bold = true).apply {
            background = GlassSkin.clickableSurface(this@MainActivity, palette, 14)
            setPadding(12.dp, 10.dp, 12.dp, 10.dp)
            isClickable = true
            isFocusable = true
            setOnClickListener { action() }
        }

    private fun playRecording(video: RecordingLibrary.Video) {
        val intent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(video.uri, video.mimeType)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        try {
            startActivity(intent)
        } catch (_: ActivityNotFoundException) {
            Toast.makeText(this, R.string.library_no_player, Toast.LENGTH_LONG).show()
        } catch (exception: SecurityException) {
            showLibraryError(exception)
        }
    }

    private fun shareRecording(video: RecordingLibrary.Video) {
        val send = Intent(Intent.ACTION_SEND).apply {
            type = "video/mp4"
            putExtra(Intent.EXTRA_STREAM, video.uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        try {
            startActivity(Intent.createChooser(send, getString(R.string.library_share_title)))
        } catch (_: ActivityNotFoundException) {
            Toast.makeText(this, R.string.external_link_unavailable, Toast.LENGTH_LONG).show()
        }
    }

    private fun confirmDelete(video: RecordingLibrary.Video) {
        dialogBuilder()
            .setTitle(R.string.library_delete_title)
            .setMessage(getString(R.string.library_delete_message, video.name))
            .setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton(R.string.library_delete_action) { _, _ ->
                libraryExecutor.execute {
                    val result = runCatching { RecordingLibrary.delete(applicationContext, video) }
                    mainHandler.post {
                        if (isFinishing || isDestroyed) return@post
                        result.onSuccess { deleted ->
                            if (deleted) refreshLibrary()
                            else Toast.makeText(
                                this,
                                R.string.library_delete_failed,
                                Toast.LENGTH_LONG,
                            ).show()
                        }.onFailure(::showLibraryError)
                    }
                }
            }
            .show()
    }

    private fun showLibraryError(error: Throwable) {
        if (isFinishing || isDestroyed) return
        Log.e(TAG, "Recording library operation failed", error)
        dialogBuilder()
            .setTitle(R.string.library_operation_error)
            .setMessage(R.string.library_unknown_error)
            .setPositiveButton(android.R.string.ok, null)
            .show()
    }

    private fun formatDuration(durationMs: Long): String {
        val totalSeconds = durationMs / 1000L
        val hours = totalSeconds / 3600L
        val minutes = (totalSeconds % 3600L) / 60L
        val seconds = totalSeconds % 60L
        return if (hours > 0L) {
            String.format(Locale.getDefault(), "%d:%02d:%02d", hours, minutes, seconds)
        } else {
            String.format(Locale.getDefault(), "%d:%02d", minutes, seconds)
        }
    }

    private fun formatRecordingDate(seconds: Long): String =
        SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.getDefault()).format(Date(seconds * 1000L))

    private fun spaceHorizontal(width: Int): View =
        View(this).apply { layoutParams = LinearLayout.LayoutParams(width.dp, 1) }

    private fun buildWelcome(parent: LinearLayout) {
        parent.addView(
            infoPanel(
                GlassIcon.BRAND,
                getString(R.string.welcome_message_title),
                getString(R.string.welcome_message),
            ),
            matchWidth(),
        )
        parent.addView(space(14))
        listOf(
            R.string.welcome_recording to R.string.welcome_recording_text,
            R.string.welcome_video_settings to R.string.welcome_video_settings_text,
            R.string.welcome_audio to R.string.welcome_audio_text,
            R.string.welcome_projection to R.string.welcome_projection_text,
            R.string.welcome_optional_permissions to R.string.welcome_optional_permissions_text,
        ).forEach { message ->
            parent.addView(
                infoPanel(GlassIcon.SPARKLE, getString(message.first), getString(message.second)),
                matchWidth(),
            )
            parent.addView(space(10))
        }
        parent.addView(
            actionPanel(
                GlassIcon.RECORD,
                getString(R.string.welcome_continue),
                getString(R.string.welcome_continue_subtitle),
            ) {
                preferences.edit().putBoolean(KEY_WELCOME_COMPLETED, true).apply()
                if (welcomeReturnsToSettings) {
                    welcomeReturnsToSettings = false
                    showPage(Page.SETTINGS, animate = true)
                } else {
                    showPage(Page.HOME, animate = true)
                }
            },
            matchWidth(),
        )
    }

    private fun buildCredits(parent: LinearLayout) {
        parent.addView(
            brandInfoPanel(
                R.drawable.ic_credits_creator,
                getString(R.string.credits_creator_title),
                getString(R.string.credits_creator_name),
            ),
            matchWidth(),
        )
        parent.addView(space(10))
        parent.addView(
            brandInfoPanel(
                R.drawable.ic_credits_openai,
                getString(R.string.credits_ai_title),
                getString(R.string.credits_ai_name),
            ),
            matchWidth(),
        )
        parent.addView(space(10))
        parent.addView(
            brandInfoPanel(
                R.drawable.ic_credits_openclaude,
                getString(R.string.credits_technical_title),
                getString(R.string.credits_technical_name),
                tintWithPalette = false,
            ),
            matchWidth(),
        )
        parent.addView(space(18))
        parent.addView(brandLinkPanel(
            R.drawable.ic_credits_instagram,
            getString(R.string.credits_instagram),
            "keinerxzv_",
            "https://www.instagram.com/keinerxzv_/",
        ), matchWidth())
        parent.addView(space(10))
        parent.addView(brandLinkPanel(
            R.drawable.ic_credits_tiktok,
            getString(R.string.credits_tiktok),
            "@keinerxzv",
            "https://www.tiktok.com/@keinerxzv",
        ), matchWidth())
        parent.addView(space(10))
        parent.addView(disabledBrandPanel(
            R.drawable.ic_credits_github,
            getString(R.string.credits_github),
            getString(R.string.credits_github_unconfirmed),
        ), matchWidth())
    }

    /** Caja de vidrio con el icono real de una marca (vector coloreado o PNG con sus colores). */
    private fun brandIconBox(iconRes: Int, size: Int, tintWithPalette: Boolean = true): View {
        val box = FrameLayout(this).apply {
            background = GlassSkin.surface(this@MainActivity, palette, 13, highlighted = true)
        }
        val icon = ImageView(this).apply {
            setImageResource(iconRes)
            if (tintWithPalette) {
                setColorFilter(palette.textPrimary)
            }
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        val iconSize = (size * 0.62f).toInt().dp
        box.addView(icon, FrameLayout.LayoutParams(iconSize, iconSize, Gravity.CENTER))
        return box
    }

    private fun brandInfoPanel(
        iconRes: Int,
        title: String,
        message: String,
        tintWithPalette: Boolean = true,
    ): View {
        val panel = glassPanel(radius = 22, elevation = 5, highlighted = true)
        val row = LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            orientation = LinearLayout.HORIZONTAL
            setPadding(16.dp, 15.dp, 16.dp, 15.dp)
        }
        row.addView(
            brandIconBox(iconRes, 38, tintWithPalette),
            LinearLayout.LayoutParams(38.dp, 38.dp),
        )
        val text = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(12.dp, 0, 0, 0)
        }
        text.addView(label(title, 14f, palette.textPrimary, bold = true))
        text.addView(space(4))
        text.addView(label(message, 12f, palette.textSecondary))
        row.addView(text, LinearLayout.LayoutParams(0, -2, 1f))
        panel.addView(row)
        return panel
    }

    private fun brandLinkPanel(
        iconRes: Int,
        title: String,
        handle: String,
        url: String,
    ): View {
        val panel = LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            orientation = LinearLayout.HORIZONTAL
            background = GlassSkin.clickableSurface(this@MainActivity, palette, 22)
            elevation = 5.dp.toFloat()
            isClickable = true
            isFocusable = true
            setPadding(15.dp, 14.dp, 15.dp, 14.dp)
            setOnClickListener {
                try {
                    startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
                } catch (_: ActivityNotFoundException) {
                    Toast.makeText(this@MainActivity, R.string.external_link_unavailable, Toast.LENGTH_LONG).show()
                }
            }
        }
        panel.addView(brandIconBox(iconRes, 42), LinearLayout.LayoutParams(42.dp, 42.dp))
        val textBlock = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(13.dp, 0, 8.dp, 0)
        }
        textBlock.addView(label(title, 15f, palette.textPrimary, bold = true))
        textBlock.addView(space(4))
        textBlock.addView(label(handle, 12f, palette.textSecondary))
        panel.addView(textBlock, LinearLayout.LayoutParams(0, -2, 1f))
        panel.addView(label("›", 25f, palette.accent))
        addTouchFeedback(panel)
        return panel
    }

    /** Botón de GitHub: visible con su icono, pero deshabilitado mientras el usuario lo decida. */
    private fun disabledBrandPanel(iconRes: Int, title: String, subtitle: String): View {
        val panel = LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            orientation = LinearLayout.HORIZONTAL
            background = GlassSkin.surface(this@MainActivity, palette, 22)
            elevation = 5.dp.toFloat()
            alpha = 0.6f
            setPadding(15.dp, 14.dp, 15.dp, 14.dp)
        }
        panel.addView(brandIconBox(iconRes, 42), LinearLayout.LayoutParams(42.dp, 42.dp))
        val textBlock = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(13.dp, 0, 8.dp, 0)
        }
        textBlock.addView(label(title, 15f, palette.textPrimary, bold = true))
        textBlock.addView(space(4))
        textBlock.addView(label(subtitle, 12f, palette.textSecondary))
        panel.addView(textBlock, LinearLayout.LayoutParams(0, -2, 1f))
        return panel
    }

    private fun buildUpdater(parent: LinearLayout) {
        val packageInfo = packageManager.getPackageInfo(packageName, 0)
        val currentVersion = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            "${packageInfo.versionName} (${packageInfo.longVersionCode})"
        } else {
            @Suppress("DEPRECATION")
            "${packageInfo.versionName} (${packageInfo.versionCode})"
        }
        parent.addView(
            infoPanel(
                GlassIcon.SETTINGS,
                getString(R.string.updater_status_disabled),
                getString(R.string.updater_disabled_reason),
            ),
            matchWidth(),
        )
        parent.addView(space(14))
        parent.addView(
            infoPanel(
                GlassIcon.FPS,
                getString(R.string.updater_installed_version),
                currentVersion,
            ),
            matchWidth(),
        )
        parent.addView(space(10))
        parent.addView(
            infoPanel(
                GlassIcon.FPS,
                getString(R.string.updater_available_version),
                getString(R.string.capture_metric_unavailable),
            ),
            matchWidth(),
        )
        parent.addView(space(10))
        parent.addView(
            infoPanel(
                GlassIcon.LIBRARY,
                getString(R.string.updater_release_notes),
                getString(R.string.updater_release_notes_unavailable),
            ),
            matchWidth(),
        )
        parent.addView(space(14))
        parent.addView(
            infoPanel(
                GlassIcon.SPARKLE,
                getString(R.string.updater_requirements_title),
                getString(R.string.updater_requirements),
            ),
            matchWidth(),
        )
    }

    private fun languageChoices(): List<String> = listOf(
        getString(R.string.language_auto),
        getString(R.string.language_es),
        getString(R.string.language_en),
        getString(R.string.language_zh),
        getString(R.string.language_hi),
        getString(R.string.language_ar),
    )

    private fun currentLanguageLabel(): String {
        val selected = RecordingPreferences.load(this).language
        return when (selected) {
            AppLanguageOption.AUTO -> getString(R.string.language_auto)
            AppLanguageOption.SPANISH -> getString(R.string.language_es)
            AppLanguageOption.ENGLISH -> getString(R.string.language_en)
            AppLanguageOption.CHINESE -> getString(R.string.language_zh)
            AppLanguageOption.HINDI -> getString(R.string.language_hi)
            AppLanguageOption.ARABIC -> getString(R.string.language_ar)
        }
    }

    private fun languageKeyForLabel(label: String): String? = when (label) {
        getString(R.string.language_auto) -> AppLanguageOption.AUTO.key
        getString(R.string.language_es) -> AppLanguageOption.SPANISH.key
        getString(R.string.language_en) -> AppLanguageOption.ENGLISH.key
        getString(R.string.language_zh) -> AppLanguageOption.CHINESE.key
        getString(R.string.language_hi) -> AppLanguageOption.HINDI.key
        getString(R.string.language_ar) -> AppLanguageOption.ARABIC.key
        else -> null
    }

    private fun currentThemeLabel(): String {
        val resource = when (currentThemeKey()) {
            THEME_CLEAR -> R.string.theme_clear_option
            THEME_SHADOW -> R.string.theme_shadow_option
            else -> R.string.theme_system_option
        }
        return getString(resource)
    }

    private fun currentThemeKey(): String {
        val stored = preferences.getString(KEY_THEME, THEME_SYSTEM)
        return when (stored) {
            THEME_CLEAR, THEME_LIGHT -> THEME_CLEAR
            THEME_SHADOW, THEME_DARK -> THEME_SHADOW
            else -> THEME_SYSTEM
        }
    }

    private fun themeKeyForLabel(label: String): String? = when (label) {
        getString(R.string.theme_system_option) -> THEME_SYSTEM
        getString(R.string.theme_clear_option) -> THEME_CLEAR
        getString(R.string.theme_shadow_option) -> THEME_SHADOW
        else -> null
    }

    private fun currentAudioSourceLabel(): String {
        val stored = preferences.getString(KEY_AUDIO_SOURCE, DEFAULT_AUDIO_SOURCE)
        val resource = when (stored) {
            "Device audio", "internal" -> R.string.audio_source_internal_option
            "Device audio + microphone", "mixed" -> R.string.audio_source_mixed_option
            else -> R.string.audio_source_microphone_option
        }
        return getString(resource)
    }

    private fun audioSourceKeyForLabel(label: String): String? = when (label) {
        getString(R.string.audio_source_microphone_option) -> "Microphone"
        getString(R.string.audio_source_internal_option) -> "Device audio"
        getString(R.string.audio_source_mixed_option) -> "Device audio + microphone"
        else -> null
    }

    private fun currentQualityLabel(): String {
        val resource = when (preferences.getString(KEY_QUALITY, DEFAULT_QUALITY)) {
            "Economy", "low" -> R.string.quality_economy_option
            "High", "high" -> R.string.quality_high_option
            "Maximum", "max" -> R.string.quality_maximum_option
            else -> R.string.quality_balanced_option
        }
        return getString(resource)
    }

    private fun qualityKeyForLabel(label: String): String? = when (label) {
        getString(R.string.quality_economy_option) -> "Economy"
        getString(R.string.quality_balanced_option) -> "Balanced"
        getString(R.string.quality_high_option) -> "High"
        getString(R.string.quality_maximum_option) -> "Maximum"
        else -> null
    }

    private fun statusBadge(): View {
        val badge = LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            orientation = LinearLayout.HORIZONTAL
            background = GlassSkin.surface(this@MainActivity, palette, 30)
            setPadding(13.dp, 9.dp, 15.dp, 9.dp)
            elevation = 3.dp.toFloat()
        }
        val dot = View(this).apply {
            background = android.graphics.drawable.GradientDrawable().apply {
                shape = android.graphics.drawable.GradientDrawable.OVAL
                setColor(
                    when (captureSnapshot.state) {
                        CaptureGateway.State.RECORDING -> palette.accent
                        CaptureGateway.State.PAUSED,
                        CaptureGateway.State.AWAITING_OVERLAY,
                        CaptureGateway.State.STARTING,
                        CaptureGateway.State.STOPPING,
                        -> palette.warning
                        else -> palette.accentSecondary
                    },
                )
            }
        }
        badge.addView(dot, LinearLayout.LayoutParams(8.dp, 8.dp))
        badge.addView(
            label(captureStateLabel(), 12f, palette.textSecondary, bold = true)
                .apply { setPadding(9.dp, 0, 0, 0) },
        )
        return badge
    }

    private fun captureStateLabel(): String = when (captureSnapshot.state) {
        CaptureGateway.State.IDLE -> getString(R.string.capture_state_ready)
        CaptureGateway.State.AWAITING_PERMISSION -> getString(R.string.capture_state_permission)
        CaptureGateway.State.AWAITING_OVERLAY -> getString(R.string.capture_state_overlay)
        CaptureGateway.State.AWAITING_PROJECTION -> getString(R.string.capture_state_projection)
        CaptureGateway.State.STARTING -> getString(R.string.capture_state_starting)
        CaptureGateway.State.READY -> getString(R.string.capture_state_session_ready)
        CaptureGateway.State.RECORDING -> getString(R.string.capture_state_recording)
        CaptureGateway.State.PAUSED -> getString(R.string.capture_state_paused)
        CaptureGateway.State.STOPPED -> getString(R.string.capture_state_stopped)
        CaptureGateway.State.STOPPING -> getString(R.string.capture_state_stopping)
        CaptureGateway.State.ERROR -> captureSnapshot.message
            ?: getString(R.string.capture_state_error)
    }

    private fun captureActionLabel(): String = when (captureSnapshot.state) {
        CaptureGateway.State.RECORDING,
        CaptureGateway.State.PAUSED,
        -> getString(R.string.capture_action_stop)
        CaptureGateway.State.AWAITING_PERMISSION,
        CaptureGateway.State.AWAITING_OVERLAY,
        CaptureGateway.State.AWAITING_PROJECTION,
        CaptureGateway.State.STARTING,
        CaptureGateway.State.STOPPING,
        -> getString(R.string.capture_action_wait)
        CaptureGateway.State.STOPPED -> getString(R.string.capture_action_start)
        CaptureGateway.State.ERROR -> if (captureSnapshot.sessionActive) {
            getString(R.string.capture_action_stop)
        } else {
            getString(R.string.capture_action_start)
        }
        else -> getString(R.string.capture_action_start)
    }

    private fun shouldStopCapture(): Boolean =
        captureSnapshot.state == CaptureGateway.State.RECORDING ||
            captureSnapshot.state == CaptureGateway.State.PAUSED ||
            (captureSnapshot.state == CaptureGateway.State.ERROR && captureSnapshot.sessionActive)

    private fun captureDescription(): String {
        val telemetry = captureSnapshot.telemetry
        val message = captureSnapshot.message
        if (captureSnapshot.state == CaptureGateway.State.ERROR && !message.isNullOrBlank()) {
            return message
        }
        if (telemetry != null &&
            (captureSnapshot.state == CaptureGateway.State.RECORDING ||
                captureSnapshot.state == CaptureGateway.State.PAUSED) &&
            telemetry.width > 0 &&
            telemetry.height > 0
        ) {
            return getString(
                R.string.capture_actual_summary,
                telemetry.width,
                telemetry.height,
                if (telemetry.effectiveFps > 0) {
                    telemetry.effectiveFps.toString()
                } else {
                    getString(R.string.capture_metric_unavailable)
                },
                telemetry.configuredFps,
            )
        }
        return getString(R.string.capture_status_description)
    }

    private fun metricPanel(icon: GlassIcon, title: String, value: String): View {
        val panel = glassPanel(radius = 20, elevation = 4)
        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(14.dp, 14.dp, 14.dp, 14.dp)
        }
        content.addView(iconBox(icon, 34), LinearLayout.LayoutParams(34.dp, 34.dp))
        content.addView(space(12))
        content.addView(label(title.uppercase(), 10f, palette.textSecondary, bold = true))
        content.addView(space(3))
        content.addView(label(value, 20f, palette.textPrimary, bold = true))
        panel.addView(content)
        return panel
    }

    private fun gamingModePanel(): View {
        val enabled = isGamingModeEnabled()
        return actionPanel(
            GlassIcon.GAMING,
            getString(R.string.gaming_monitor_title),
            getString(
                if (enabled) R.string.gaming_mode_active else R.string.gaming_mode_inactive,
            ),
        ) {
            showPage(Page.GAMING_MONITOR, animate = true)
        }
    }

    private fun buildGamingMonitor(parent: LinearLayout) {
        systemThermalStatus = readSystemThermalStatus()
        parent.addView(
            infoPanel(
                GlassIcon.GAMING,
                getString(R.string.gaming_monitor_title),
                getString(R.string.gaming_monitor_description),
            ),
            matchWidth(),
        )
        parent.addView(space(20))
        parent.addView(sectionKicker(getString(R.string.gaming_performance_section)))
        parent.addView(space(10))

        addGamingMetricRow(
            parent,
            GamingMetric.CAPTURE_FPS,
            getString(R.string.gaming_capture_fps),
            GlassIcon.FPS,
            GamingMetric.ENCODER_FPS,
            getString(R.string.gaming_encoder_fps),
            GlassIcon.RECORD,
        )
        parent.addView(space(10))
        addGamingMetricRow(
            parent,
            GamingMetric.PROCESS_CPU,
            getString(R.string.gaming_process_cpu),
            GlassIcon.QUALITY,
            GamingMetric.PROCESS_RAM,
            getString(R.string.gaming_process_ram),
            GlassIcon.LIBRARY,
        )
        parent.addView(space(10))
        addGamingMetricRow(
            parent,
            GamingMetric.DEVICE_TEMPERATURE,
            getString(R.string.gaming_device_temperature),
            GlassIcon.SPARKLE,
            GamingMetric.THERMAL_STATUS,
            getString(R.string.gaming_thermal_status),
            GlassIcon.GAMING,
        )
        parent.addView(space(10))
        addGamingMetricRow(
            parent,
            GamingMetric.DROPPED_FRAMES,
            getString(R.string.gaming_dropped_frames),
            GlassIcon.FPS,
            GamingMetric.RECORDING_STATUS,
            getString(R.string.gaming_recording_status),
            GlassIcon.RECORD,
        )
        parent.addView(space(8))
        parent.addView(
            label(
                getString(R.string.gaming_temperature_note),
                11f,
                palette.textSecondary,
            ),
        )
        parent.addView(space(5))
        parent.addView(
            label(
                getString(R.string.gaming_capture_fps_note),
                11f,
                palette.textSecondary,
            ),
        )
        parent.addView(space(5))
        parent.addView(
            label(
                getString(R.string.gaming_frames_note),
                11f,
                palette.textSecondary,
            ),
        )
        parent.addView(space(20))
        parent.addView(gamingModeControl(), matchWidth())
        parent.addView(space(12))
        parent.addView(
            actionPanel(
                GlassIcon.SETTINGS,
                getString(R.string.gaming_configuration_action),
                getString(R.string.gaming_settings_subtitle),
            ) {
                showPage(Page.GAMING_SETTINGS, animate = true)
            },
            matchWidth(),
        )
        updateGamingMetrics(force = true)
        refreshGamingModeStatus()
    }

    private fun addGamingMetricRow(
        parent: LinearLayout,
        firstMetric: GamingMetric,
        firstTitle: String,
        firstIcon: GlassIcon,
        secondMetric: GamingMetric,
        secondTitle: String,
        secondIcon: GlassIcon,
    ) {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
        }
        row.addView(
            gamingMetricPanel(firstMetric, firstTitle, firstIcon),
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginEnd = 5.dp
            },
        )
        row.addView(
            gamingMetricPanel(secondMetric, secondTitle, secondIcon),
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginStart = 5.dp
            },
        )
        parent.addView(row, matchWidth())
    }

    private fun gamingMetricPanel(metric: GamingMetric, title: String, icon: GlassIcon): View {
        val panel = glassPanel(radius = 20, elevation = 4)
        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(13.dp, 13.dp, 13.dp, 13.dp)
        }
        content.addView(iconBox(icon, 32), LinearLayout.LayoutParams(32.dp, 32.dp))
        content.addView(space(10))
        content.addView(label(title.uppercase(), 9f, palette.textSecondary, bold = true))
        content.addView(space(4))
        val value = label(
            getString(R.string.capture_metric_unavailable),
            if (metric == GamingMetric.RECORDING_STATUS) 14f else 20f,
            palette.textPrimary,
            bold = true,
        ).apply {
            maxLines = 2
        }
        content.addView(value)
        panel.addView(content)
        gamingMetricValues[metric] = value
        return panel
    }

    private fun gamingModeControl(): View {
        val panel = glassPanel(radius = 22, elevation = 7, highlighted = true)
        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(16.dp, 16.dp, 16.dp, 15.dp)
        }
        val header = LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            orientation = LinearLayout.HORIZONTAL
        }
        header.addView(iconBox(GlassIcon.GAMING, 42), LinearLayout.LayoutParams(42.dp, 42.dp))
        val text = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(12.dp, 0, 8.dp, 0)
        }
        text.addView(
            label(getString(R.string.gaming_mode_title), 15f, palette.textPrimary, bold = true),
        )
        text.addView(space(4))
        text.addView(label(getString(R.string.gaming_mode_subtitle), 12f, palette.textSecondary))
        header.addView(text, LinearLayout.LayoutParams(0, -2, 1f))

        val enabled = isGamingModeEnabled()
        val toggle = GlassToggleView(this, palette, enabled, animationsAllowed()).apply {
            contentDescription = getString(
                R.string.toggle_setting,
                getString(R.string.gaming_mode_title),
            )
        }
        header.addView(toggle, LinearLayout.LayoutParams(48.dp, 30.dp))
        content.addView(header)
        content.addView(space(13))
        val status = label("", 12f, palette.textSecondary, bold = true)
        gamingModeStatusLabels.add(status)
        content.addView(status)
        content.addView(space(5))
        val effectiveState = label("", 12f, palette.textSecondary, bold = true)
        gamingEffectiveStateLabels.add(effectiveState)
        content.addView(effectiveState)
        content.addView(space(5))
        content.addView(
            label(getString(R.string.gaming_effective_note), 11f, palette.textSecondary),
        )
        content.addView(space(8))
        content.addView(label(getString(R.string.gaming_mode_scope), 11f, palette.textSecondary))
        panel.addView(content)

        toggle.setOnCheckedChangeListener { checked ->
            preferences.edit().putBoolean(KEY_GAMING_MODE, checked).apply()
            applyVisualEffects()
            refreshGamingModeStatus()
        }
        return panel
    }

    private fun buildGamingSettings(parent: LinearLayout) {
        parent.addView(
            infoPanel(
                GlassIcon.SETTINGS,
                getString(R.string.gaming_settings_title),
                getString(R.string.gaming_mode_scope),
            ),
            matchWidth(),
        )
        parent.addView(space(18))
        parent.addView(gamingModeControl(), matchWidth())
        parent.addView(space(20))
        parent.addView(sectionKicker(getString(R.string.gaming_effects_section)))
        parent.addView(space(10))
        addGamingEffectRow(parent, R.string.gaming_effects_animations)
        addGamingEffectRow(parent, R.string.gaming_effects_blur)
        addGamingEffectRow(parent, R.string.gaming_effects_reflections)
        addGamingEffectRow(parent, R.string.gaming_effects_updates)
        parent.addView(space(12))
        parent.addView(
            label(getString(R.string.gaming_mode_scope), 12f, palette.textSecondary),
        )
        refreshGamingModeStatus()
    }

    private fun addGamingEffectRow(parent: LinearLayout, titleRes: Int) {
        val row = LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            orientation = LinearLayout.HORIZONTAL
            background = GlassSkin.surface(this@MainActivity, palette, 16)
            setPadding(14.dp, 12.dp, 14.dp, 12.dp)
        }
        row.addView(
            label(getString(titleRes), 13f, palette.textPrimary),
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f),
        )
        val state = label("", 12f, palette.accentSecondary, bold = true)
        gamingEffectLabels.add(state)
        row.addView(state)
        parent.addView(row, matchWidth())
        parent.addView(space(7))
    }

    private fun updateGamingMetrics(force: Boolean = false) {
        if (page != Page.GAMING_MONITOR) return
        val now = SystemClock.elapsedRealtime()
        val minimumInterval = if (isGamingModeEnabled()) {
            GAMING_MODE_METRIC_REFRESH_MS
        } else {
            STANDARD_METRIC_REFRESH_MS
        }
        if (!force && now - lastGamingMetricsUpdateMs < minimumInterval) return
        lastGamingMetricsUpdateMs = now

        val unavailable = getString(R.string.capture_metric_unavailable)
        val telemetry = captureSnapshot.telemetry.takeIf {
            captureSnapshot.state == CaptureGateway.State.RECORDING ||
                captureSnapshot.state == CaptureGateway.State.PAUSED
        }
        val captureFps = telemetry?.captureFps?.takeIf { it > 0 }
        val encoderFps = telemetry?.effectiveFps?.takeIf { it > 0 }
        val cpu = telemetry?.processCpuPercentOneCore?.takeIf { it >= 0.0 }
        val ram = telemetry?.processPssKb?.takeIf { it >= 0L }
        val thermal = systemThermalStatus?.takeIf { it >= 0 }
            ?: telemetry?.thermalStatus?.takeIf { it >= 0 }
        val discardedFrames = telemetry?.takeIf {
            it.captureFps > 0 ||
                it.droppedFrames > 0L ||
                it.captureBacklogMax > 0 ||
                it.frameAgeMaxMs > 0
        }?.droppedFrames

        gamingMetricValues[GamingMetric.CAPTURE_FPS]?.text =
            captureFps?.let { getString(R.string.metric_fps_value, it) } ?: unavailable
        gamingMetricValues[GamingMetric.ENCODER_FPS]?.text =
            encoderFps?.let { getString(R.string.metric_fps_value, it) } ?: unavailable
        gamingMetricValues[GamingMetric.PROCESS_CPU]?.text =
            cpu?.let { String.format(Locale.getDefault(), "%.1f%%", it) } ?: unavailable
        gamingMetricValues[GamingMetric.PROCESS_RAM]?.text =
            ram?.let { String.format(Locale.getDefault(), "%.1f MB", it / 1024.0) } ?: unavailable
        gamingMetricValues[GamingMetric.DEVICE_TEMPERATURE]?.text = unavailable
        gamingMetricValues[GamingMetric.THERMAL_STATUS]?.text =
            thermal?.let(::thermalStatusLabel) ?: unavailable
        gamingMetricValues[GamingMetric.DROPPED_FRAMES]?.text =
            discardedFrames?.toString() ?: unavailable
        gamingMetricValues[GamingMetric.RECORDING_STATUS]?.text = captureStateLabel()
    }

    private fun thermalStatusLabel(status: Int): String {
        val labelRes = when (status) {
            0 -> R.string.gaming_thermal_normal
            1 -> R.string.gaming_thermal_light
            2 -> R.string.gaming_thermal_moderate
            3 -> R.string.gaming_thermal_severe
            4 -> R.string.gaming_thermal_critical
            5 -> R.string.gaming_thermal_shutdown
            6 -> R.string.gaming_thermal_emergency
            else -> return getString(R.string.capture_metric_unavailable)
        }
        return getString(labelRes)
    }

    private fun readSystemThermalStatus(): Int? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return null
        return getSystemService(PowerManager::class.java)?.currentThermalStatus
    }

    private fun startGamingMonitorRefresh() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q ||
            !activityStarted ||
            page != Page.GAMING_MONITOR
        ) {
            return
        }
        mainHandler.removeCallbacks(gamingMonitorRefresh)
        mainHandler.post(gamingMonitorRefresh)
    }

    private fun refreshGamingModeStatus() {
        if (!::preferences.isInitialized) return
        val enabled = isGamingModeEnabled()
        val modeState = getString(
            if (enabled) R.string.gaming_mode_active else R.string.gaming_mode_inactive,
        )
        gamingModeStatusLabels.forEach {
            it.text = modeState
            it.setTextColor(if (enabled) palette.accentSecondary else palette.textSecondary)
        }
        val effectsReduced = shouldReduceVisualEffects()
        val effectState = getString(
            if (effectsReduced) R.string.gaming_effects_reduced else R.string.gaming_effects_standard,
        )
        val effectiveState = getString(R.string.gaming_effective_state, effectState)
        gamingEffectiveStateLabels.forEach {
            it.text = effectiveState
            it.setTextColor(if (effectsReduced) palette.accentSecondary else palette.textSecondary)
        }
        gamingEffectLabels.forEach {
            it.text = effectState
            it.setTextColor(if (effectsReduced) palette.accentSecondary else palette.textSecondary)
        }
    }

    private fun currentResolutionKey(): String {
        val stored = preferences.getString(KEY_RESOLUTION, DEFAULT_RESOLUTION)
        val normalized = when {
            stored == "1080p" -> "1080p"
            stored == "720p" -> "720p"
            stored == RESOLUTION_SCREEN ||
                stored == "Screen" ||
                stored == "1440p" ||
                stored == "2160p" ||
                stored == "original" ||
                stored == getString(R.string.resolution_screen) -> RESOLUTION_SCREEN
            else -> DEFAULT_RESOLUTION
        }
        if (stored != normalized) {
            preferences.edit().putString(KEY_RESOLUTION, normalized).apply()
        }
        return normalized
    }

    private fun currentResolutionLabel(): String {
        val key = currentResolutionKey()
        return if (key == RESOLUTION_SCREEN) {
            getString(R.string.resolution_screen)
        } else {
            key
        }
    }

    private fun currentAudioChannelsKey(): String {
        val stored = preferences.getString(KEY_AUDIO_CHANNELS, DEFAULT_AUDIO_CHANNELS)
        val normalized = when (stored) {
            "mono", "Mono", getString(R.string.channel_mono) -> "mono"
            "stereo", "Stereo", getString(R.string.channel_stereo) -> "stereo"
            else -> DEFAULT_AUDIO_CHANNELS
        }
        if (stored != normalized) {
            preferences.edit().putString(KEY_AUDIO_CHANNELS, normalized).apply()
        }
        return normalized
    }

    private fun currentAudioChannelsLabel(): String =
        getString(
            if (currentAudioChannelsKey() == "mono") {
                R.string.channel_mono
            } else {
                R.string.channel_stereo
            },
        )

    /** Clave normalizada del modo de captura (single_app = preguntar cada vez). */
    private fun currentCaptureModeKey(): String {
        val stored = preferences.getString(KEY_CAPTURE_MODE, DEFAULT_CAPTURE_MODE)
        val normalized = when (stored) {
            CaptureModeOption.FULL_SCREEN.key, "Full screen" -> CaptureModeOption.FULL_SCREEN.key
            else -> CaptureModeOption.SINGLE_APP.key
        }
        if (stored != normalized) {
            preferences.edit().putString(KEY_CAPTURE_MODE, normalized).apply()
        }
        return normalized
    }

    private fun currentCaptureModeLabel(): String = getString(
        if (currentCaptureModeKey() == CaptureModeOption.FULL_SCREEN.key) {
            R.string.capture_mode_full_screen
        } else {
            R.string.capture_mode_single_app
        },
    )

    private fun captureModeKeyForLabel(label: String): String? = when (label) {
        getString(R.string.capture_mode_single_app) -> CaptureModeOption.SINGLE_APP.key
        getString(R.string.capture_mode_full_screen) -> CaptureModeOption.FULL_SCREEN.key
        else -> null
    }

    private fun currentDurationKey(): String {
        val stored = preferences.getString(KEY_DURATION, DEFAULT_DURATION)
        val normalized = when (stored) {
            "5m", "5 min" -> "5m"
            "15m", "15 min" -> "15m"
            "30m", "30 min" -> "30m"
            "60m", "60 min" -> "60m"
            else -> "unlimited"
        }
        if (stored != normalized) {
            preferences.edit().putString(KEY_DURATION, normalized).apply()
        }
        return normalized
    }

    private fun currentDurationLabel(): String = getString(
        when (currentDurationKey()) {
            "5m" -> R.string.duration_5m
            "15m" -> R.string.duration_15m
            "30m" -> R.string.duration_30m
            "60m" -> R.string.duration_60m
            else -> R.string.duration_unlimited
        },
    )

    private fun durationKeyForLabel(label: String): String? = when (label) {
        getString(R.string.duration_unlimited) -> "unlimited"
        getString(R.string.duration_5m) -> "5m"
        getString(R.string.duration_15m) -> "15m"
        getString(R.string.duration_30m) -> "30m"
        getString(R.string.duration_60m) -> "60m"
        else -> null
    }

    private fun currentBubbleOpacityLabel(): String {
        val stored = preferences.getInt(KEY_BUBBLE_OPACITY, DEFAULT_BUBBLE_OPACITY)
        val value = when {
            stored <= 40 -> 40
            stored >= 100 -> 100
            else -> 70
        }
        if (stored != value) {
            preferences.edit().putInt(KEY_BUBBLE_OPACITY, value).apply()
        }
        return "$value%"
    }

    private fun bubbleOpacityKeyForLabel(label: String): Int? = when (label) {
        "40%" -> 40
        "70%" -> 70
        "100%" -> 100
        else -> null
    }

    /** Solo se ofrecen los FPS que la pantalla y el codificador aceptan de verdad. */
    private fun fpsChoices(): List<String> =
        try {
            CaptureSizeResolver.supportedFpsOptions(this)
                .map { fps -> getString(R.string.fps_value, fps.value) }
        } catch (e: RuntimeException) {
            Log.w(TAG, "No se pudo consultar los FPS soportados", e)
            listOf(
                getString(R.string.fps_value, 30),
                getString(R.string.fps_value, 60),
            )
        }

    private fun fpsKeyForLabel(label: String): String? =
        Regex("^(\\d+) FPS$").find(label.trim())?.let { "${it.groupValues[1]} FPS" } ?: when (label) {
            "30 FPS", "60 FPS", "90 FPS", "120 FPS" -> label
            else -> null
        }

    private fun captureIsActive(): Boolean = captureSnapshot.state in setOf(
        CaptureGateway.State.STARTING,
        CaptureGateway.State.RECORDING,
        CaptureGateway.State.PAUSED,
        CaptureGateway.State.STOPPING,
    )

    private fun shouldReduceVisualEffects(): Boolean =
        isGamingModeEnabled() || captureIsActive()

    private fun applyVisualEffects() {
        if (::backdrop.isInitialized) {
            backdrop.setReducedEffects(shouldReduceVisualEffects())
        }
    }

    private fun animationsAllowed(): Boolean =
        !shouldReduceVisualEffects() &&
            (Build.VERSION.SDK_INT < Build.VERSION_CODES.O || ValueAnimator.areAnimatorsEnabled())

    private fun actionPanel(icon: GlassIcon, title: String, subtitle: String, action: () -> Unit): View {
        val panel = LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            orientation = LinearLayout.HORIZONTAL
            background = GlassSkin.clickableSurface(this@MainActivity, palette, 22)
            elevation = 5.dp.toFloat()
            isClickable = true
            isFocusable = true
            setPadding(15.dp, 14.dp, 15.dp, 14.dp)
            setOnClickListener { action() }
        }
        panel.addView(iconBox(icon, 42), LinearLayout.LayoutParams(42.dp, 42.dp))
        val textBlock = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(13.dp, 0, 8.dp, 0)
        }
        textBlock.addView(label(title, 15f, palette.textPrimary, bold = true))
        textBlock.addView(space(4))
        textBlock.addView(label(subtitle, 12f, palette.textSecondary))
        panel.addView(textBlock, LinearLayout.LayoutParams(0, -2, 1f))
        panel.addView(label("›", 25f, palette.accent))
        addTouchFeedback(panel)
        return panel
    }

    private fun infoPanel(icon: GlassIcon, title: String, message: String): View {
        val panel = glassPanel(radius = 22, elevation = 5, highlighted = true)
        val row = LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            orientation = LinearLayout.HORIZONTAL
            setPadding(16.dp, 15.dp, 16.dp, 15.dp)
        }
        row.addView(iconBox(icon, 38), LinearLayout.LayoutParams(38.dp, 38.dp))
        val text = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(12.dp, 0, 0, 0)
        }
        text.addView(label(title, 14f, palette.textPrimary, bold = true))
        text.addView(space(4))
        text.addView(label(message, 12f, palette.textSecondary))
        row.addView(text, LinearLayout.LayoutParams(0, -2, 1f))
        panel.addView(row)
        return panel
    }

    private fun showOptions(
        title: String,
        selected: String,
        choices: List<String>,
        onSelected: (String) -> Unit,
    ) {
        val dialog = Dialog(this)
        val panel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = GlassSkin.surface(this@MainActivity, palette, 28, highlighted = true)
            elevation = 16.dp.toFloat()
            setPadding(20.dp, 19.dp, 20.dp, 18.dp)
        }
        panel.addView(label(title, 19f, palette.textPrimary, bold = true))
        panel.addView(space(6))
        panel.addView(
            label(getString(R.string.select_one_option), 12f, palette.textSecondary),
        )
        panel.addView(space(15))

        choices.forEach { choice ->
            val option = TextView(this).apply {
                text = if (choice == selected) {
                    getString(R.string.selected_option, choice)
                } else {
                    choice
                }
                textSize = 14f
                setTextColor(if (choice == selected) palette.accent else palette.textPrimary)
                gravity = Gravity.CENTER_VERTICAL
                setPadding(15.dp, 13.dp, 15.dp, 13.dp)
                minHeight = 48.dp
                background = GlassSkin.clickableSurface(this@MainActivity, palette, 16)
                isClickable = true
                isFocusable = true
                contentDescription = if (choice == selected) {
                    getString(R.string.selected_option, choice)
                } else {
                    choice
                }
                setOnClickListener {
                    onSelected(choice)
                    dialog.dismiss()
                }
            }
            addTouchFeedback(option)
            panel.addView(option, matchWidth().apply { bottomMargin = 8.dp })
        }

        dialog.setContentView(panel)
        dialog.window?.let { window ->
            window.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            window.addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
            window.attributes = window.attributes.apply { dimAmount = 0.4f }
        }
        dialog.show()
        dialog.window?.setLayout(
            minOf(resources.displayMetrics.widthPixels - 40.dp, 440.dp),
            ViewGroup.LayoutParams.WRAP_CONTENT,
        )
        if (animationsAllowed()) {
            panel.alpha = 0f
            panel.translationY = 10.dp.toFloat()
            panel.animate()
                .alpha(1f)
                .translationY(0f)
                .setDuration(180)
                .setInterpolator(DecelerateInterpolator())
                .start()
        }
    }

    private fun iconButton(icon: GlassIcon, description: String, action: () -> Unit): View {
        val button = FrameLayout(this).apply {
            background = GlassSkin.clickableSurface(this@MainActivity, palette, 17)
            elevation = 4.dp.toFloat()
            isClickable = true
            isFocusable = true
            contentDescription = description
            setOnClickListener { action() }
        }
        button.addView(
            GlassIconView(this, icon, palette),
            FrameLayout.LayoutParams(22.dp, 22.dp, Gravity.CENTER),
        )
        addTouchFeedback(button)
        return button
    }

    private fun iconBox(icon: GlassIcon, size: Int): View {
        val box = FrameLayout(this).apply {
            background = GlassSkin.surface(this@MainActivity, palette, 13, highlighted = true)
        }
        val iconSize = (size * 0.5f).toInt().dp
        box.addView(
            GlassIconView(this, icon, palette),
            FrameLayout.LayoutParams(iconSize, iconSize, Gravity.CENTER),
        )
        return box
    }

    private fun valueChip(value: String): View =
        label(value, 11f, palette.accent, bold = true).apply {
            background = GlassSkin.surface(this@MainActivity, palette, 12, highlighted = true)
            setPadding(9.dp, 7.dp, 9.dp, 7.dp)
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
        }

    private fun sectionKicker(text: String): TextView =
        label(text.uppercase(), 11f, palette.accent, bold = true).apply {
            letterSpacing = 0.1f
        }

    private fun glassPanel(
        radius: Int,
        elevation: Int,
        highlighted: Boolean = false,
    ): FrameLayout =
        FrameLayout(this).apply {
            background = GlassSkin.surface(this@MainActivity, palette, radius, highlighted)
            val shadowElevation = if (palette.isDark) (elevation * 1.65f).toInt() else elevation
            this.elevation = shadowElevation.dp.toFloat()
            clipToOutline = true
        }

    private fun label(
        text: String,
        sizeSp: Float,
        color: Int,
        bold: Boolean = false,
        centered: Boolean = false,
    ): TextView =
        TextView(this).apply {
            this.text = text
            textSize = sizeSp
            setTextColor(color)
            if (bold) setTypeface(typeface, android.graphics.Typeface.BOLD)
            if (centered) gravity = Gravity.CENTER
            includeFontPadding = false
        }

    private fun divider(): View =
        View(this).apply {
            setBackgroundColor(palette.divider)
        }.also {
            it.layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                1.dp,
            ).apply {
                topMargin = 2.dp
                bottomMargin = 2.dp
                marginStart = 50.dp
            }
        }

    private fun space(height: Int): View =
        View(this).apply {
            layoutParams = LinearLayout.LayoutParams(1, height.dp)
        }

    private fun matchWidth(): LinearLayout.LayoutParams =
        LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT,
        )

    private fun addTouchFeedback(view: View) {
        view.setOnTouchListener { touched, event ->
            if (!animationsAllowed()) return@setOnTouchListener false
            when (event.actionMasked) {
                android.view.MotionEvent.ACTION_DOWN -> touched.animate()
                    .scaleX(0.975f)
                    .scaleY(0.975f)
                    .setDuration(90)
                    .start()
                android.view.MotionEvent.ACTION_UP,
                android.view.MotionEvent.ACTION_CANCEL,
                -> touched.animate()
                    .scaleX(1f)
                    .scaleY(1f)
                    .setDuration(150)
                    .setInterpolator(DecelerateInterpolator())
                    .start()
            }
            false
        }
    }

    private fun handleThemeSelection(value: String) {
        preferences.edit().putString(KEY_THEME, value).apply()
        applySystemBars()
        backdrop.updatePalette(palette)
        showPage(Page.SETTINGS, animate = true)
    }

    private fun openSetting(row: SettingRow) {
        val selected = when (row.preferenceKey) {
            KEY_RESOLUTION -> currentResolutionLabel()
            KEY_AUDIO_CHANNELS -> currentAudioChannelsLabel()
            KEY_LANGUAGE -> currentLanguageLabel()
            KEY_AUDIO_SOURCE -> currentAudioSourceLabel()
            KEY_QUALITY -> currentQualityLabel()
            KEY_THEME -> currentThemeLabel()
            KEY_CAPTURE_MODE -> currentCaptureModeLabel()
            KEY_DURATION -> currentDurationLabel()
            KEY_BUBBLE_OPACITY -> currentBubbleOpacityLabel()
            else -> preferences.getString(row.preferenceKey, row.defaultValue).orEmpty()
        }
        val choices = when (row.preferenceKey) {
            KEY_LANGUAGE -> languageChoices()
            KEY_FPS -> fpsChoices()
            else -> resources.getStringArray(row.optionsResource).toList()
        }
        showOptions(
            row.title,
            selected,
            choices,
        ) { choice ->
            if (row.preferenceKey == KEY_THEME) {
                val value = themeKeyForLabel(choice)
                if (value == null) {
                    Toast.makeText(this, R.string.capture_settings_invalid, Toast.LENGTH_SHORT).show()
                    return@showOptions
                }
                handleThemeSelection(value)
            } else if (row.preferenceKey == KEY_LANGUAGE) {
                val language = languageKeyForLabel(choice)
                if (language == null) {
                    Toast.makeText(
                        this,
                        R.string.capture_settings_invalid,
                        Toast.LENGTH_SHORT,
                    ).show()
                    return@showOptions
                }
                RecordingPreferences.save(
                    this,
                    RecordingPreferences.load(this).copy(
                        language = AppLanguageOption.fromKey(language),
                    ),
                )
                recreate()
            } else if (row.preferenceKey == KEY_FPS) {
                val fpsKey = fpsKeyForLabel(choice)
                if (fpsKey == null) {
                    Toast.makeText(this, R.string.capture_settings_invalid, Toast.LENGTH_SHORT).show()
                    return@showOptions
                }
                preferences.edit().putString(KEY_FPS, fpsKey).apply()
                showPage(Page.SETTINGS, animate = false)
            } else if (row.preferenceKey == KEY_CAPTURE_MODE) {
                val modeKey = captureModeKeyForLabel(choice)
                if (modeKey == null) {
                    Toast.makeText(this, R.string.capture_settings_invalid, Toast.LENGTH_SHORT).show()
                    return@showOptions
                }
                preferences.edit().putString(KEY_CAPTURE_MODE, modeKey).apply()
                showPage(Page.SETTINGS, animate = false)
            } else if (row.preferenceKey == KEY_DURATION) {
                val durationKey = durationKeyForLabel(choice)
                if (durationKey == null) {
                    Toast.makeText(this, R.string.capture_settings_invalid, Toast.LENGTH_SHORT).show()
                    return@showOptions
                }
                preferences.edit().putString(KEY_DURATION, durationKey).apply()
                showPage(Page.SETTINGS, animate = false)
            } else if (row.preferenceKey == KEY_BUBBLE_OPACITY) {
                val opacity = bubbleOpacityKeyForLabel(choice)
                if (opacity == null) {
                    Toast.makeText(this, R.string.capture_settings_invalid, Toast.LENGTH_SHORT).show()
                    return@showOptions
                }
                preferences.edit().putInt(KEY_BUBBLE_OPACITY, opacity).apply()
                showPage(Page.SETTINGS, animate = false)
            } else if (row.preferenceKey == KEY_AUDIO_SOURCE) {
                val value = audioSourceKeyForLabel(choice)
                if (value == null) {
                    Toast.makeText(this, R.string.capture_settings_invalid, Toast.LENGTH_SHORT).show()
                    return@showOptions
                }
                preferences.edit().putString(KEY_AUDIO_SOURCE, value).apply()
                showPage(Page.SETTINGS, animate = false)
            } else if (row.preferenceKey == KEY_QUALITY) {
                val value = qualityKeyForLabel(choice)
                if (value == null) {
                    Toast.makeText(this, R.string.capture_settings_invalid, Toast.LENGTH_SHORT).show()
                    return@showOptions
                }
                preferences.edit().putString(KEY_QUALITY, value).apply()
                showPage(Page.SETTINGS, animate = false)
            } else if (row.preferenceKey == KEY_RESOLUTION) {
                val resolutionKey = when {
                    choice == "1080p" -> "1080p"
                    choice == "720p" -> "720p"
                    choice == getString(R.string.resolution_screen) -> RESOLUTION_SCREEN
                    else -> {
                        Toast.makeText(
                            this,
                            R.string.capture_settings_invalid,
                            Toast.LENGTH_SHORT,
                        ).show()
                        return@showOptions
                    }
                }
                preferences.edit().putString(KEY_RESOLUTION, resolutionKey).apply()
                showPage(Page.SETTINGS, animate = false)
            } else if (row.preferenceKey == KEY_AUDIO_CHANNELS) {
                val channelsKey = when (choice) {
                    getString(R.string.channel_mono) -> "mono"
                    getString(R.string.channel_stereo) -> "stereo"
                    else -> {
                        Toast.makeText(
                            this,
                            R.string.capture_settings_invalid,
                            Toast.LENGTH_SHORT,
                        ).show()
                        return@showOptions
                    }
                }
                preferences.edit().putString(KEY_AUDIO_CHANNELS, channelsKey).apply()
                showPage(Page.SETTINGS, animate = false)
            } else {
                preferences.edit().putString(row.preferenceKey, choice).apply()
                showPage(Page.SETTINGS, animate = false)
            }
        }
    }

    private data class SettingRow(
        val icon: GlassIcon,
        val title: String,
        val description: String,
        val preferenceKey: String,
        val optionsResource: Int,
        val defaultValue: String,
    )

    private val Int.dp: Int
        get() = (this * resources.displayMetrics.density).toInt()

    companion object {
        private const val TAG = "SmoothRecMain"
        private const val PREFERENCES_NAME = "smoothrec_next_preferences"
        private const val STATE_PAGE = "current_page"
        private const val STATE_PENDING_OVERLAY_SETTINGS = "pending_overlay_settings"
        private const val STATE_PENDING_PERMISSION_RATIONALE = "pending_permission_rationale"
        private const val STATE_PENDING_PROJECTION_RATIONALE = "pending_projection_rationale"
        private const val STATE_PENDING_OVERLAY_RATIONALE = "pending_overlay_rationale"
        private const val STATE_WELCOME_RETURNS_TO_SETTINGS = "welcome_returns_to_settings"
        private const val PAGE_ANIMATION_MS = 220L
        private const val GAMING_MONITOR_REFRESH_MS = 5_000L
        private const val GAMING_MODE_METRIC_REFRESH_MS = 3_000L
        private const val STANDARD_METRIC_REFRESH_MS = 1_000L
        private const val REQUEST_CAPTURE_PERMISSIONS = 2401
        private const val REQUEST_SCREEN_CAPTURE = 2402

        private const val KEY_RESOLUTION = "resolution"
        private const val KEY_FPS = "fps"
        private const val KEY_QUALITY = "quality"
        private const val KEY_AUDIO_SOURCE = "audio_source"
        private const val KEY_AUDIO_CHANNELS = "audio_channels"
        private const val KEY_MICROPHONE = "microphone_enabled"
        private const val KEY_WATERMARK = "watermark_enabled"
        private const val KEY_LANGUAGE = "language"
        private const val KEY_WELCOME_COMPLETED = "welcome_completed"
        private const val KEY_THEME = "theme"
        private const val KEY_GAMING_MODE = "gaming_mode_enabled"
        private const val KEY_CAPTURE_PERMISSION_REQUESTED = "capture_permission_requested"
        private const val KEY_OVERLAY_PERMISSION_PROMPTED = "overlay_permission_prompted"
        private const val KEY_CAPTURE_MODE = "capture_mode"
        private const val KEY_DURATION = "duration_limit"
        private const val KEY_BUBBLE_OPACITY = "bubble_opacity"
        private const val KEY_SAFETY_ALERTS = "safety_alerts_enabled"
        private const val KEY_STOP_LOW_STORAGE = "stop_on_low_storage"

        private const val DEFAULT_RESOLUTION = "1080p"
        private const val RESOLUTION_SCREEN = "screen"
        private const val DEFAULT_FPS = "30 FPS"
        private const val DEFAULT_QUALITY = "Balanced"
        // Por defecto se graba el audio del dispositivo; el micrófono es opcional.
        private const val DEFAULT_AUDIO_SOURCE = "Device audio"
        private const val DEFAULT_AUDIO_CHANNELS = "stereo"
        private const val DEFAULT_CAPTURE_MODE = "single_app"
        private const val DEFAULT_DURATION = "unlimited"
        private const val DEFAULT_BUBBLE_OPACITY = 70
        private const val LANGUAGE_AUTO = "auto"

        private const val THEME_SYSTEM = "System"
        private const val THEME_LIGHT = "Light"
        private const val THEME_DARK = "Dark"
        private const val THEME_CLEAR = "Clear Glass"
        private const val THEME_SHADOW = "Shadow Glass"
    }
}
