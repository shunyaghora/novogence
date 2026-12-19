package com.novogence.novobot.voice

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.Locale

/**
 * On-device Text-to-Speech manager with Markdown cleanup, chunked playback,
 * and completion callbacks for continuous Hands-Free Mode.
 */
class ReadAloudManager(private val appContext: Context) {
    private val mainHandler = Handler(Looper.getMainLooper())
    private var tts: TextToSpeech? = null
    private var ready = false
    private var pendingSpeak: Triple<String, Locale, (() -> Unit)?>? = null
    private var readingSeq = 0

    @Volatile
    private var lastChunkId: String? = null

    @Volatile
    private var onCompleteCallback: (() -> Unit)? = null

    private val _isSpeaking = MutableStateFlow(false)
    val isSpeaking: StateFlow<Boolean> = _isSpeaking.asStateFlow()

    @Synchronized
    fun speak(text: String, languageTag: String? = null, onComplete: (() -> Unit)? = null) {
        val cleaned = stripMarkdown(text)
        if (cleaned.isBlank()) {
            onComplete?.let { mainHandler.post(it) }
            return
        }
        val locale = languageTag?.let { Locale.forLanguageTag(it) } ?: Locale.getDefault()
        val engine = tts
        if (engine == null) {
            pendingSpeak = Triple(cleaned, locale, onComplete)
            tts = TextToSpeech(appContext) { status -> onInit(status) }
            return
        }
        if (!ready) {
            pendingSpeak = Triple(cleaned, locale, onComplete)
            return
        }
        enqueueSpeech(engine, cleaned, locale, onComplete)
    }

    @Synchronized
    fun stop() {
        pendingSpeak = null
        lastChunkId = null
        onCompleteCallback = null
        tts?.stop()
        _isSpeaking.value = false
    }

    @Synchronized
    fun shutdown() {
        stop()
        tts?.shutdown()
        tts = null
        ready = false
    }

    @Synchronized
    private fun onInit(status: Int) {
        val engine = tts ?: return
        if (status != TextToSpeech.SUCCESS) {
            engine.shutdown()
            tts = null
            val cb = pendingSpeak?.third
            pendingSpeak = null
            cb?.let { mainHandler.post(it) }
            return
        }
        ready = true
        engine.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(utteranceId: String?) {
                _isSpeaking.value = true
            }

            override fun onDone(utteranceId: String?) {
                if (utteranceId == lastChunkId) {
                    _isSpeaking.value = false
                    val cb = onCompleteCallback
                    onCompleteCallback = null
                    cb?.let { mainHandler.post(it) }
                }
            }

            @Deprecated("Deprecated in Java")
            override fun onError(utteranceId: String?) {
                if (utteranceId == lastChunkId) {
                    _isSpeaking.value = false
                    val cb = onCompleteCallback
                    onCompleteCallback = null
                    cb?.let { mainHandler.post(it) }
                }
            }

            override fun onStop(utteranceId: String?, interrupted: Boolean) {
                if (utteranceId == lastChunkId) {
                    _isSpeaking.value = false
                }
            }
        })
        pendingSpeak?.let { (text, locale, cb) ->
            pendingSpeak = null
            enqueueSpeech(engine, text, locale, cb)
        }
    }

    private fun enqueueSpeech(
        engine: TextToSpeech,
        text: String,
        locale: Locale,
        onComplete: (() -> Unit)?
    ) {
        if (engine.isLanguageAvailable(locale) >= TextToSpeech.LANG_AVAILABLE) {
            engine.language = locale
        }
        val maxLen = (TextToSpeech.getMaxSpeechInputLength() - 1).coerceAtLeast(1000)
        val chunks = text.chunked(maxLen)
        val seq = ++readingSeq
        lastChunkId = "novobot-tts-$seq-${chunks.lastIndex}"
        onCompleteCallback = onComplete
        _isSpeaking.value = true
        chunks.forEachIndexed { idx, part ->
            val mode = if (idx == 0) TextToSpeech.QUEUE_FLUSH else TextToSpeech.QUEUE_ADD
            engine.speak(part, mode, null, "novobot-tts-$seq-$idx")
        }
    }

    companion object {
        private val CODE_BLOCK_REGEX = Regex("""```[\s\S]*?```""")
        private val LINK_REGEX = Regex("""!?\[([^\]]*)]\((?:[^()]|\([^()]*\))*\)""")
        private val MARKDOWN_PREFIX_REGEX = Regex("""(?m)^\s{0,3}(#{1,6}\s+|>\s?|[-*+]\s+|\d+\.\s+)""")
        private val HTML_TAG_REGEX = Regex("""<[^>]+>""")
        private val WORD_SEPARATOR_SYMBOLS_REGEX = Regex("""[—–|/•·→←↑↓]""")
        // Keep letters, decimal digits, whitespace, and basic sentence punctuation used for pauses/contractions.
        // Strips emojis, pictographs, icons, dingbats, arrows, box-drawing chars, variation selectors,
        // zero-width joiners, and special symbols so TTS never reads them aloud.
        private val ALLOWED_SPEECH_CHAR_REGEX = Regex("""[^\p{L}\p{Nd}\s.,?!:;'\u2019-]""")
        private val SPACE_BEFORE_PUNCT_REGEX = Regex("""\s+([.,?!:;])""")
        private val REPEATED_PUNCT_REGEX = Regex("""([.,?!:;])\s*[.,?!:;]+""")
        private val MULTI_SPACE_REGEX = Regex("""[ \t]+""")
        private val MULTI_NEWLINE_REGEX = Regex("""\n{3,}""")

        fun stripMarkdown(markdown: String): String =
            markdown
                .replace(CODE_BLOCK_REGEX, " code block. ")
                .replace(LINK_REGEX, "$1")
                .replace(MARKDOWN_PREFIX_REGEX, "")
                .replace(HTML_TAG_REGEX, " ")
                .replace(WORD_SEPARATOR_SYMBOLS_REGEX, " ")
                .replace(ALLOWED_SPEECH_CHAR_REGEX, "")
                .replace(SPACE_BEFORE_PUNCT_REGEX, "$1")
                .replace(REPEATED_PUNCT_REGEX, "$1")
                .replace(MULTI_SPACE_REGEX, " ")
                .replace(MULTI_NEWLINE_REGEX, "\n\n")
                .lines()
                .joinToString("\n") { it.trim() }
                .trim()
    }
}
