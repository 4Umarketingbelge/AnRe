package app.anre.tts

import android.speech.tts.TextToSpeech
import android.speech.tts.Voice
import app.anre.core.Chapter
import app.anre.core.Cleaner
import app.anre.core.Narration
import app.anre.core.Phrase
import app.anre.core.ReplaceRule
import app.anre.core.Replacer
import app.anre.core.Role
import app.anre.core.VoiceInfo
import app.anre.data.AppSettings
import app.anre.data.Book
import app.anre.data.BookPrefs
import app.anre.data.Rule
import app.anre.data.RuleKind
import app.anre.reader.appliesTo
import java.util.Locale

/** Что и каким голосом произносить. Общий для чтения вслух и для записи в файл, поэтому звучат они одинаково. */
class Narrator(val book: Book, val settings: AppSettings, rules: List<Rule>) {
    private val prefs = BookPrefs.decode(book.prefs)
    private val replacer = Replacer(
        rules.filter { it.enabled && it.appliesTo(book) && (it.kind == RuleKind.SPEECH || prefs.replacements) }
            .map { ReplaceRule(it.from, it.to, it.caseSensitive, it.inflect) },
    )

    fun script(c: Chapter): List<List<Phrase>> = Narration.script(c.blocks, Cleaner.hidden(c, prefs.clean).keys, settings.ttsRoles)

    fun text(c: Chapter, block: Int, p: Phrase): String = replacer.apply(c.blocks[block].text.substring(p.start, p.end)).text

    fun role(p: Phrase, voices: List<VoiceInfo>): Role =
        if (!settings.ttsRoles) Role(settings.ttsVoice, 1f)
        else Narration.role(p, settings.ttsVoice, settings.ttsMale, settings.ttsFemale, voices, language.language)

    val language: Locale = book.language.ifEmpty { null }?.let(Locale::forLanguageTag) ?: Locale.getDefault()

    /** Настраивает движок на фразу. [voices] — голоса этого движка: спрашивать их у системы на каждой фразе долго. */
    fun tune(engine: TextToSpeech, voices: List<Voice>, p: Phrase) {
        val role = role(p, voices.map(::info))
        engine.language = language
        voices.firstOrNull { it.name == role.voice }?.let { engine.voice = it }
        engine.setSpeechRate(settings.ttsRate)
        engine.setPitch((settings.ttsPitch * role.pitch).coerceIn(0.3f, 3f))
    }

    companion object {
        fun voices(engine: TextToSpeech): List<Voice> = runCatching { engine.voices?.filter { TextToSpeech.Engine.KEY_FEATURE_NOT_INSTALLED !in it.features.orEmpty() } }.getOrNull().orEmpty()
        private fun info(v: Voice) = VoiceInfo(v.name, v.locale.language, v.isNetworkConnectionRequired)
    }
}
