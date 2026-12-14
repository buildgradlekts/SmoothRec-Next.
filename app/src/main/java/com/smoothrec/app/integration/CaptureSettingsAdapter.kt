package com.smoothrec.app.integration

import android.content.Context
import com.smoothrec.app.R
import com.smoothrec.app.recording.AudioSourceOption
import com.smoothrec.app.recording.CaptureModeOption
import com.smoothrec.app.recording.ChannelOption
import com.smoothrec.app.recording.DurationLimitOption
import com.smoothrec.app.recording.FpsOption
import com.smoothrec.app.recording.RecordingSettings
import com.smoothrec.app.recording.ResolutionOption
import com.smoothrec.app.recording.ThemeModeOption
import com.smoothrec.app.recording.VideoQualityOption

internal data class CaptureSettingsSelection(
    val resolution: String,
    val fps: String,
    val quality: String,
    val audioSource: String,
    val channels: String,
    val microphoneEnabled: Boolean,
    val watermarkEnabled: Boolean,
    val theme: String,
    val captureMode: String = CaptureModeOption.SINGLE_APP.key,
    val duration: String = DurationLimitOption.UNLIMITED.key,
    val bubbleOpacity: Int = 70,
    val safetyAlertsEnabled: Boolean = true,
    val stopOnLowStorage: Boolean = false,
)

internal sealed interface CaptureSettingsAdaptation {
    data class Supported(
        val settings: RecordingSettings,
        val warning: String? = null,
    ) : CaptureSettingsAdaptation

    data class Unsupported(val reason: String) : CaptureSettingsAdaptation
}

internal object CaptureSettingsAdapter {
    fun adapt(context: Context, selection: CaptureSettingsSelection): CaptureSettingsAdaptation {
        val resolution = when {
            selection.resolution == "720p" -> ResolutionOption.P720
            selection.resolution == "1080p" -> ResolutionOption.P1080
            selection.resolution == "screen" ||
                selection.resolution == "Screen" ||
                selection.resolution == context.getString(R.string.resolution_screen) -> {
                ResolutionOption.SCREEN
            }
            else -> return CaptureSettingsAdaptation.Unsupported(
                context.getString(R.string.capture_settings_invalid),
            )
        }
        val fps = when (selection.fps) {
            "30 FPS" -> FpsOption.FPS_30
            "60 FPS" -> FpsOption.FPS_60
            "90 FPS" -> FpsOption.FPS_90
            "120 FPS" -> FpsOption.FPS_120
            else -> return CaptureSettingsAdaptation.Unsupported(
                context.getString(R.string.capture_settings_invalid),
            )
        }
        val quality = when (selection.quality) {
            "Economy" -> VideoQualityOption.LOW
            "Balanced" -> VideoQualityOption.MEDIUM
            "High" -> VideoQualityOption.HIGH
            "Maximum" -> VideoQualityOption.MAX
            else -> return CaptureSettingsAdaptation.Unsupported(
                context.getString(R.string.capture_settings_invalid),
            )
        }
        val audioSource = when (selection.audioSource) {
            // El micrófono es opcional: con el interruptor apagado la grabación
            // usa audio del dispositivo en lugar de bloquear el inicio.
            "Microphone" -> if (selection.microphoneEnabled) {
                AudioSourceOption.MIC
            } else {
                AudioSourceOption.INTERNAL
            }
            // "Device audio" + interruptor de micrófono activo = combinación
            // de ambas fuentes, igual que "Device audio + microphone".
            "Device audio" -> if (selection.microphoneEnabled) {
                AudioSourceOption.MIXED
            } else {
                AudioSourceOption.INTERNAL
            }
            "Device audio + microphone" -> if (selection.microphoneEnabled) {
                AudioSourceOption.MIXED
            } else {
                AudioSourceOption.INTERNAL
            }
            else -> return CaptureSettingsAdaptation.Unsupported(
                context.getString(R.string.capture_settings_invalid),
            )
        }
        val channels = when (selection.channels) {
            "mono" -> ChannelOption.MONO
            "stereo" -> ChannelOption.STEREO
            else -> return CaptureSettingsAdaptation.Unsupported(
                context.getString(R.string.capture_settings_invalid),
            )
        }
        val theme = when (selection.theme) {
            "Clear Glass" -> ThemeModeOption.LIGHT
            "Shadow Glass" -> ThemeModeOption.DARK
            "System" -> ThemeModeOption.AUTO
            else -> return CaptureSettingsAdaptation.Unsupported(
                context.getString(R.string.capture_settings_invalid),
            )
        }
        val settings = RecordingSettings(
            videoQuality = quality,
            resolution = resolution,
            fps = fps,
            audioSource = audioSource,
            channels = channels,
            watermarkEnabled = selection.watermarkEnabled,
            captureMode = CaptureModeOption.fromKey(selection.captureMode),
            themeMode = theme,
            durationLimit = DurationLimitOption.fromKey(selection.duration),
            bubbleOpacityPercent = selection.bubbleOpacity.coerceIn(25, 100),
            safetyAlertsEnabled = selection.safetyAlertsEnabled,
            stopOnLowStorage = selection.stopOnLowStorage,
        )
        return CaptureSettingsAdaptation.Supported(settings)
    }
}
