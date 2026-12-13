package com.smoothrec.app.integration

import android.app.Activity
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Build
import com.smoothrec.app.R
import com.smoothrec.app.capture.CaptureNotification
import com.smoothrec.app.capture.RecordingTelemetry
import com.smoothrec.app.capture.ScreenCaptureService
import com.smoothrec.app.recording.RecordingPreferences
import com.smoothrec.app.recording.RecordingSettings
import com.smoothrec.app.ui.LocaleHelper
import java.util.UUID

internal object CaptureGateway {
    enum class State {
        IDLE,
        AWAITING_PERMISSION,
        AWAITING_OVERLAY,
        AWAITING_PROJECTION,
        STARTING,
        READY,
        RECORDING,
        PAUSED,
        STOPPED,
        STOPPING,
        ERROR,
    }

    data class Snapshot(
        val state: State = State.IDLE,
        val telemetry: RecordingTelemetry? = null,
        val message: String? = null,
        val sessionActive: Boolean = false,
    )

    private var applicationContext: Context? = null
    private var receiverRegistered = false
    private var nextObserverId = 0L
    private val observers = LinkedHashMap<Long, (Snapshot) -> Unit>()
    private var snapshot = Snapshot()

    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            when (intent.action) {
                RecordingTelemetry.ACTION_RECORDING_STATS -> {
                    val telemetry = RecordingTelemetry.fromIntent(intent)
                    val state = when {
                        telemetry.encoderState == RecordingTelemetry.STATE_ERROR -> State.ERROR
                        telemetry.paused ||
                            telemetry.encoderState == RecordingTelemetry.STATE_PAUSED -> State.PAUSED
                        telemetry.encoderState == RecordingTelemetry.STATE_RUNNING -> State.RECORDING
                        snapshot.state == State.STARTING -> State.STARTING
                        else -> State.READY
                    }
                    publish(
                        state = state,
                        telemetry = telemetry,
                        message = telemetry.lastError,
                        sessionActive = true,
                    )
                }

                CaptureNotification.ACTION_CAPTURE_STOPPED -> {
                    val sessionActive = intent.getBooleanExtra(
                        CaptureNotification.EXTRA_SESSION_ACTIVE,
                        false,
                    )
                    val failed = snapshot.state == State.ERROR
                    val recordingStopped = snapshot.state in setOf(
                        State.STOPPING,
                        State.RECORDING,
                        State.PAUSED,
                    )
                    publish(
                        state = when {
                            failed -> State.ERROR
                            sessionActive && recordingStopped -> State.STOPPED
                            sessionActive -> State.READY
                            else -> State.IDLE
                        },
                        telemetry = null,
                        sessionActive = sessionActive,
                    )
                }

                CaptureNotification.ACTION_CONFIG_APPLIED -> {
                    val message = intent.getStringExtra(CaptureNotification.EXTRA_CONFIG_MESSAGE)
                    val current = snapshot.state
                    val localizedContext = LocaleHelper.wrap(context)
                    val isStartFailure = message != null &&
                        (message.startsWith(
                            localizedContext.getString(R.string.recording_error, ""),
                        ) ||
                            message == localizedContext.getString(R.string.session_not_active))
                    publish(
                        state = if (current == State.STARTING && isStartFailure) {
                            State.ERROR
                        } else {
                            current
                        },
                        message = message,
                        sessionActive = if (
                            message == localizedContext.getString(R.string.session_not_active)
                        ) {
                            false
                        } else {
                            snapshot.sessionActive
                        },
                    )
                }
            }
        }
    }

    fun initialize(context: Context) {
        if (receiverRegistered) return
        val appContext = context.applicationContext
        val filter = IntentFilter().apply {
            addAction(RecordingTelemetry.ACTION_RECORDING_STATS)
            addAction(CaptureNotification.ACTION_CAPTURE_STOPPED)
            addAction(CaptureNotification.ACTION_CONFIG_APPLIED)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            appContext.registerReceiver(receiver, filter, Context.RECEIVER_NOT_EXPORTED)
        } else {
            @Suppress("DEPRECATION")
            appContext.registerReceiver(receiver, filter)
        }
        applicationContext = appContext
        receiverRegistered = true
    }

    fun observe(observer: (Snapshot) -> Unit): Long {
        val id = ++nextObserverId
        observers[id] = observer
        observer(snapshot)
        return id
    }

    fun removeObserver(id: Long) {
        observers.remove(id)
    }

    fun currentSnapshot(): Snapshot = snapshot

    fun updateUiState(state: State, message: String? = null) {
        publish(state = state, message = message)
    }

    fun startNewSession(
        activity: Activity,
        resultCode: Int,
        resultData: Intent,
        settings: RecordingSettings,
    ) {
        val context = applicationContext ?: activity.applicationContext
        RecordingPreferences.save(context, settings)
        val startIntent = Intent(context, ScreenCaptureService::class.java).apply {
            action = ScreenCaptureService.ACTION_START
            putExtra(ScreenCaptureService.EXTRA_RESULT_CODE, resultCode)
            putExtra(ScreenCaptureService.EXTRA_RESULT_DATA, resultData)
            putExtra(ScreenCaptureService.EXTRA_SESSION_ID, UUID.randomUUID().toString())
        }

        publish(state = State.STARTING, telemetry = null, message = null, sessionActive = false)
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(startIntent)
            } else {
                context.startService(startIntent)
            }
            context.startService(
                Intent(context, ScreenCaptureService::class.java)
                    .setAction(ScreenCaptureService.ACTION_START_RECORDING),
            )
        } catch (exception: IllegalStateException) {
            context.stopService(Intent(context, ScreenCaptureService::class.java))
            publish(
                state = State.ERROR,
                message = context.getString(
                    R.string.capture_start_failed,
                    exception.localizedMessage ?: exception.javaClass.simpleName,
                ),
            )
        } catch (exception: SecurityException) {
            context.stopService(Intent(context, ScreenCaptureService::class.java))
            publish(
                state = State.ERROR,
                message = context.getString(
                    R.string.capture_start_failed,
                    exception.localizedMessage ?: exception.javaClass.simpleName,
                ),
            )
        }
    }

    fun startRecording(context: Context) {
        sendAction(context, ScreenCaptureService.ACTION_START_RECORDING, State.STARTING)
    }

    fun stopRecording(context: Context) {
        sendAction(context, CaptureNotification.ACTION_STOP, State.STOPPING)
    }

    fun endSession(context: Context) {
        sendAction(context, CaptureNotification.ACTION_END_SESSION, State.STOPPING)
    }

    fun pauseRecording(context: Context) {
        sendAction(context, CaptureNotification.ACTION_PAUSE, snapshot.state)
    }

    fun resumeRecording(context: Context) {
        sendAction(context, CaptureNotification.ACTION_RESUME, snapshot.state)
    }

    private fun sendAction(context: Context, action: String, state: State) {
        val appContext = applicationContext ?: context.applicationContext
        try {
            appContext.startService(
                Intent(appContext, ScreenCaptureService::class.java).setAction(action),
            )
            publish(state = state, message = null)
        } catch (exception: IllegalStateException) {
            publish(
                state = State.ERROR,
                message = appContext.getString(
                    R.string.capture_start_failed,
                    exception.localizedMessage ?: exception.javaClass.simpleName,
                ),
            )
        } catch (exception: SecurityException) {
            publish(
                state = State.ERROR,
                message = appContext.getString(
                    R.string.capture_start_failed,
                    exception.localizedMessage ?: exception.javaClass.simpleName,
                ),
            )
        }
    }

    private fun publish(
        state: State = snapshot.state,
        telemetry: RecordingTelemetry? = snapshot.telemetry,
        message: String? = snapshot.message,
        sessionActive: Boolean = snapshot.sessionActive,
    ) {
        snapshot = Snapshot(state, telemetry, message, sessionActive)
        observers.values.toList().forEach { it(snapshot) }
    }
}
