package com.elderradio.app.player

import android.content.Context
import android.speech.tts.TextToSpeech
import java.util.Locale

/**
 * 语音播报台名助手：
 * 老人点击电台时清晰朗读“正在播放，XX广播”，对视力较弱的老人非常友好。
 */
class TtsAnnouncer(context: Context) {

    private var tts: TextToSpeech? = null
    private var ready = false

    init {
        runCatching {
            tts = TextToSpeech(context.applicationContext) { status ->
                runCatching {
                    if (status == TextToSpeech.SUCCESS) {
                        val res = tts?.setLanguage(Locale.CHINA)
                        ready = res != TextToSpeech.LANG_MISSING_DATA && res != TextToSpeech.LANG_NOT_SUPPORTED
                        tts?.setSpeechRate(0.92f)
                    }
                }
            }
        }
    }

    fun speak(text: String) {
        if (!ready) return
        runCatching {
            tts?.speak(text, TextToSpeech.QUEUE_FLUSH, null, "elder_radio_tts")
        }
    }

    fun shutdown() {
        runCatching {
            tts?.stop()
            tts?.shutdown()
        }
        tts = null
        ready = false
    }
}
