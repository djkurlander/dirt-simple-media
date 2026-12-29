package com.kurlander.dirtsimplemedia.policy

import android.app.Activity
import android.content.Context
import android.content.pm.ActivityInfo
import android.media.AudioManager
import com.kurlander.dirtsimplemedia.config.ConfigParseResult
import com.kurlander.dirtsimplemedia.config.FolderTileConfig
import com.kurlander.dirtsimplemedia.config.PortableConfig
import com.kurlander.dirtsimplemedia.config.PortableConfigCodec

/**
 * Caregiver-configurable device comfort preferences (orientation, max app volume cap,
 * resume timeout, picture caption display, and Basic-mode immersive bar hiding).
 */
class DeviceComfortPrefs(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    fun orientationPreference(): OrientationPreference {
        val raw = prefs.getString(KEY_ORIENTATION, OrientationPreference.AUTO.name)
        return OrientationPreference.entries.firstOrNull { it.name == raw } ?: OrientationPreference.AUTO
    }

    fun setOrientationPreference(pref: OrientationPreference) {
        prefs.edit().putString(KEY_ORIENTATION, pref.name).apply()
    }

    /** Percentage (10..100). 100 means no app-level cap. */
    fun maxVolumePercent(): Int = sanitizeVolumePercent(prefs.getInt(KEY_MAX_VOLUME_PCT, 100))

    fun setMaxVolumePercent(percent: Int) {
        prefs.edit().putInt(KEY_MAX_VOLUME_PCT, sanitizeVolumePercent(percent)).apply()
    }

    fun basicImmersiveEnabled(): Boolean = prefs.getBoolean(KEY_BASIC_IMMERSIVE, false)

    fun setBasicImmersiveEnabled(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_BASIC_IMMERSIVE, enabled).apply()
    }

    fun resumeTimeoutOption(): ResumeTimeoutOption {
        val raw = prefs.getString(KEY_RESUME_TIMEOUT, null)
        if (raw != null) {
            ResumeTimeoutOption.entries.firstOrNull { it.name == raw }?.let { return it }
        }
        // Migrate cleanly from legacy boolean resume_videos_enabled preference.
        return if (prefs.contains(KEY_RESUME_VIDEOS) && !prefs.getBoolean(KEY_RESUME_VIDEOS, true)) {
            ResumeTimeoutOption.OFF
        } else {
            ResumeTimeoutOption.DEFAULT
        }
    }

    fun setResumeTimeoutOption(option: ResumeTimeoutOption) {
        prefs.edit()
            .putString(KEY_RESUME_TIMEOUT, option.name)
            .putBoolean(KEY_RESUME_VIDEOS, option != ResumeTimeoutOption.OFF)
            .apply()
    }

    fun resumeVideosEnabled(): Boolean = resumeTimeoutOption() != ResumeTimeoutOption.OFF

    fun resumeMaxAgeMs(): Long = resumeTimeoutOption().maxAgeMs()

    fun setResumeVideosEnabled(enabled: Boolean) {
        setResumeTimeoutOption(if (enabled) ResumeTimeoutOption.DEFAULT else ResumeTimeoutOption.OFF)
    }

    fun pictureCaptionMode(): PictureCaptionMode {
        val raw = prefs.getString(KEY_PICTURE_CAPTION_MODE, PictureCaptionMode.DEFAULT.name)
        return PictureCaptionMode.entries.firstOrNull { it.name == raw } ?: PictureCaptionMode.DEFAULT
    }

    fun setPictureCaptionMode(mode: PictureCaptionMode) {
        prefs.edit().putString(KEY_PICTURE_CAPTION_MODE, mode.name).apply()
    }

    fun folderConfigs(): List<FolderTileConfig> {
        val raw = prefs.getString(KEY_FOLDERS_JSON, null) ?: return emptyList()
        val parsed = PortableConfigCodec.parse(raw)
        return (parsed as? ConfigParseResult.Valid)?.config?.folders ?: emptyList()
    }

    fun setFolderConfigs(folders: List<FolderTileConfig>) {
        if (folders.isEmpty()) {
            prefs.edit().remove(KEY_FOLDERS_JSON).apply()
        } else {
            prefs.edit().putString(KEY_FOLDERS_JSON, PortableConfigCodec.foldersToJson(folders)).apply()
        }
    }

    fun toPortableConfig(): PortableConfig {
        val resumeOpt = resumeTimeoutOption()
        val folders = folderConfigs()
        return PortableConfig(
            schemaVersion = PortableConfig.CURRENT_SCHEMA_VERSION,
            orientation = orientationPreference(),
            maxVolumePercent = maxVolumePercent(),
            basicImmersiveBars = basicImmersiveEnabled(),
            resumeVideos = resumeOpt != ResumeTimeoutOption.OFF,
            resumeTimeoutHours = resumeOpt.hours,
            pictureCaptionMode = pictureCaptionMode(),
            folders = folders,
            hasFoldersField = folders.isNotEmpty()
        )
    }

    fun applyPortableConfig(config: PortableConfig) {
        val resolvedResume = ResumeTimeoutOption.fromHours(config.resumeTimeoutHours)
            ?: if (config.resumeVideos) ResumeTimeoutOption.DEFAULT else ResumeTimeoutOption.OFF
        val editor = prefs.edit()
            .putString(KEY_ORIENTATION, config.orientation.name)
            .putInt(KEY_MAX_VOLUME_PCT, sanitizeVolumePercent(config.maxVolumePercent))
            .putBoolean(KEY_BASIC_IMMERSIVE, config.basicImmersiveBars)
            .putString(KEY_RESUME_TIMEOUT, resolvedResume.name)
            .putBoolean(KEY_RESUME_VIDEOS, resolvedResume != ResumeTimeoutOption.OFF)
            .putString(KEY_PICTURE_CAPTION_MODE, config.pictureCaptionMode.name)
        if (config.hasFoldersField) {
            if (config.folders.isEmpty()) {
                editor.remove(KEY_FOLDERS_JSON)
            } else {
                editor.putString(KEY_FOLDERS_JSON, PortableConfigCodec.foldersToJson(config.folders))
            }
        }
        editor.apply()
    }

    fun applyOrientation(activity: Activity) {
        val requested = when (orientationPreference()) {
            OrientationPreference.AUTO -> ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
            OrientationPreference.LANDSCAPE -> ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
            OrientationPreference.PORTRAIT -> ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT
        }
        if (activity.requestedOrientation != requested) {
            activity.requestedOrientation = requested
        }
    }

    /**
     * Clamps current media stream volume to the caregiver's configured maximum percentage if lower.
     * Note: Android does not provide a universal cross-app hard volume cap; this enforces an
     * app-local ceiling when starting/resuming playback while allowing caregiver adjustment.
     */
    fun clampMediaVolume(context: Context) {
        val capPct = maxVolumePercent()
        if (capPct >= 100) return
        val audio = context.getSystemService(AudioManager::class.java) ?: return
        val max = audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
        if (max <= 0) return
        val allowed = computeMaxStreamIndex(max, capPct)
        val current = audio.getStreamVolume(AudioManager.STREAM_MUSIC)
        if (current > allowed) {
            try {
                audio.setStreamVolume(AudioManager.STREAM_MUSIC, allowed, 0)
            } catch (_: SecurityException) {
                // Ignore if system Do-Not-Disturb policy blocks stream adjustment.
            }
        }
    }

    companion object {
        private const val PREFS_NAME = "device_comfort_prefs"
        private const val KEY_ORIENTATION = "orientation_pref"
        private const val KEY_MAX_VOLUME_PCT = "max_volume_percent"
        private const val KEY_BASIC_IMMERSIVE = "basic_immersive_enabled"
        private const val KEY_RESUME_VIDEOS = "resume_videos_enabled"
        private const val KEY_RESUME_TIMEOUT = "resume_timeout_option"
        private const val KEY_PICTURE_CAPTION_MODE = "picture_caption_mode"
        private const val KEY_FOLDERS_JSON = "folder_configs_json"

        fun sanitizeVolumePercent(raw: Int): Int = raw.coerceIn(10, 100)

        fun computeMaxStreamIndex(maxStreamVolume: Int, capPercent: Int): Int {
            if (maxStreamVolume <= 0) return 0
            val pct = sanitizeVolumePercent(capPercent)
            return ((maxStreamVolume * pct) / 100).coerceIn(1, maxStreamVolume)
        }
    }
}
