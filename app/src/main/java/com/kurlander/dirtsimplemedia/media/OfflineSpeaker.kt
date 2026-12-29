package com.kurlander.dirtsimplemedia.media

import android.content.Context
import android.media.AudioAttributes
import android.os.Bundle
import android.speech.tts.TextToSpeech
import java.util.Locale

/**
 * Lightweight, strictly offline wrapper around Android's built-in [TextToSpeech] engine.
 * Queues a pending phrase if called before the engine finishes initializing, flushes prior
 * utterances on rapid taps, forces offline synthesis only, and degrades silently if no
 * system TTS voice is installed on a budget tablet.
 */
class OfflineSpeaker(context: Context) {
    private val appContext = context.applicationContext
    private val lock = Any()
    private var tts: TextToSpeech? = null
    private var ready: Boolean = false
    private var released: Boolean = false
    private var pendingText: String? = null
    private var utteranceCounter: Int = 0

    init {
        try {
            tts = TextToSpeech(appContext) { status ->
                val toSpeak: String?
                synchronized(lock) {
                    if (released) {
                        try {
                            tts?.shutdown()
                        } catch (_: Exception) {
                        }
                        tts = null
                        return@TextToSpeech
                    }
                    if (status == TextToSpeech.SUCCESS) {
                        configureEngine(tts)
                        ready = true
                        toSpeak = pendingText
                        pendingText = null
                    } else {
                        ready = false
                        toSpeak = null
                        pendingText = null
                    }
                }
                if (!toSpeak.isNullOrBlank()) {
                    speakNow(toSpeak)
                }
            }
        } catch (_: Exception) {
            tts = null
            ready = false
        }
    }

    fun speak(text: String) {
        val cleaned = text.trim()
        if (cleaned.isEmpty()) return
        val shouldSpeakNow: Boolean
        synchronized(lock) {
            if (released) return
            if (ready) {
                shouldSpeakNow = true
            } else {
                pendingText = cleaned
                shouldSpeakNow = false
            }
        }
        if (shouldSpeakNow) {
            speakNow(cleaned)
        }
    }

    fun stop() {
        synchronized(lock) {
            pendingText = null
            try {
                tts?.stop()
            } catch (_: Exception) {
            }
        }
    }

    fun shutdown() {
        synchronized(lock) {
            released = true
            ready = false
            pendingText = null
            try {
                tts?.stop()
                tts?.shutdown()
            } catch (_: Exception) {
            }
            tts = null
        }
    }

    private fun configureEngine(engine: TextToSpeech?) {
        if (engine == null) return
        try {
            val attrs = AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_MEDIA)
                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                .build()
            engine.setAudioAttributes(attrs)
            engine.setSpeechRate(0.94f)
            val langRes = engine.setLanguage(Locale.getDefault())
            if (langRes == TextToSpeech.LANG_MISSING_DATA || langRes == TextToSpeech.LANG_NOT_SUPPORTED) {
                engine.setLanguage(Locale.US)
            }
        } catch (_: Exception) {
        }
    }

    private fun speakNow(text: String) {
        val engine: TextToSpeech
        val id: String
        synchronized(lock) {
            if (released || !ready) return
            engine = tts ?: return
            id = "dsm_tts_${++utteranceCounter}"
        }
        try {
            val params = Bundle().apply {
                putString(TextToSpeech.Engine.KEY_FEATURE_NETWORK_SYNTHESIS, "false")
            }
            engine.speak(text, TextToSpeech.QUEUE_FLUSH, params, id)
        } catch (_: Exception) {
        }
    }
}
