package com.example.model

import androidx.annotation.DrawableRes
import androidx.annotation.Keep
import androidx.compose.ui.graphics.Color
import com.example.R
import com.example.ui.theme.MoodFantasy
import com.example.ui.theme.MoodLively
import com.example.ui.theme.MoodLogical
import com.example.ui.theme.MoodMysterious
import com.example.ui.theme.MoodMythic
import com.example.ui.theme.MoodWarm
import com.google.firebase.Timestamp
import com.google.firebase.firestore.DocumentId
import com.google.firebase.firestore.IgnoreExtraProperties
import com.google.firebase.firestore.ServerTimestamp

const val MAX_SCRIPT_CHARS = 5000

enum class VoiceStyle(
    val displayName: String,
    val hindiLabel: String,
    val accentColor: Color,
    val defaultBgmId: String
) {
    FANTASY("Fantasy", "Kalpana Katha", MoodFantasy, "fantasy_realm"),
    MYSTERIOUS("Mysterious", "Rahasymayi", MoodMysterious, "mystery_shadow"),
    WARM("Warm", "Snehpurn", MoodWarm, "warm_hearth"),
    LOGICAL("Logical", "Tarkik", MoodLogical, "logical_focus"),
    MYTHIC("Mythic", "Mahagatha", MoodMythic, "royal_epic"),
    LIVELY("Lively", "Jeevant", MoodLively, "warm_hearth");

    companion object {
        fun fromRaw(raw: String?): VoiceStyle =
            entries.firstOrNull { it.name == raw } ?: FANTASY
    }
}

data class VoicePersona(
    val id: String,
    val name: String,
    val subtitle: String,
    val style: VoiceStyle,
    val geminiVoiceName: String,
    val toneDescription: String,
    val stylePrompt: String,
    val defaultBgmId: String,
    val defaultBgmVolume: Float,
    val sampleLine: String,
    @DrawableRes val artworkRes: Int? = null
)

data class BgmTrack(
    val id: String,
    val name: String,
    val moodTag: String,
    val description: String,
    val accentColor: Color
)

data class LanguageOption(
    val code: String,
    val label: String,
    val promptHint: String
)

data class StoryStarter(
    val id: String,
    val title: String,
    val voiceId: String,
    val bgmId: String,
    val text: String
)

object VoiceCatalog {
    val languages = listOf(
        LanguageOption("auto", "Auto", "Detect language naturally (Hindi, Hinglish, or English)."),
        LanguageOption("hi-IN", "Hindi / Hinglish", "Speak in warm, natural Indian Hindi or Hinglish accent with authentic pronunciation and natural pauses."),
        LanguageOption("en-IN", "English (India)", "Speak in natural, clear, expressive Indian English."),
        LanguageOption("en-US", "English (Global)", "Speak in crisp, expressive neutral international English.")
    )

    val bgmTracks = listOf(
        BgmTrack(
            id = "fantasy_realm",
            name = "Enchanted Harp",
            moodTag = "Fantasy",
            description = "Lush ambient strings, Celtic harp arpeggios, and soft moonlight chimes.",
            accentColor = MoodFantasy
        ),
        BgmTrack(
            id = "mystery_shadow",
            name = "Midnight Fog",
            moodTag = "Mysterious",
            description = "Deep brooding cello drone with sparse echoing harmonic minor bells.",
            accentColor = MoodMysterious
        ),
        BgmTrack(
            id = "warm_hearth",
            name = "Golden Hearth",
            moodTag = "Warm",
            description = "Soft Rhodes chords and gentle plucked kalimba warmth for intimate stories.",
            accentColor = MoodWarm
        ),
        BgmTrack(
            id = "logical_focus",
            name = "Lucid Pulse",
            moodTag = "Logical",
            description = "Minimal, serene crystalline pulse ideal for explainers and clarity.",
            accentColor = MoodLogical
        ),
        BgmTrack(
            id = "royal_epic",
            name = "Ancient Crown",
            moodTag = "Mythic",
            description = "Majestic swelling fifth harmonies and slow ceremonial heartbeat pulse.",
            accentColor = MoodMythic
        ),
        BgmTrack(
            id = "none",
            name = "Pure Voice",
            moodTag = "Dry",
            description = "No background music — studio-clean vocal narration only.",
            accentColor = Color(0xFF9AA0B4)
        )
    )

    val voices = listOf(
        VoicePersona(
            id = "fantasy_kathakar",
            name = "Aarav — Kathakar",
            subtitle = "Epic Fantasy Storyteller",
            style = VoiceStyle.FANTASY,
            geminiVoiceName = "Fenrir",
            toneDescription = "Rich, cinematic, wonder-filled cadence tailored for dragons, ancient realms, and magical worlds.",
            stylePrompt = "Narrate like an acclaimed cinematic fantasy audiobook storyteller. Use a rich, warm, evocative voice with natural dramatic pauses, gentle awe during magical descriptions, and compelling momentum.",
            defaultBgmId = "fantasy_realm",
            defaultBgmVolume = 0.30f,
            sampleLine = "Us purane jungle ke us paar, jahan chaandni neele phoolon par girti thi, ek aakhiri jaadui kahaani intezaar kar rahi thi...",
            artworkRes = R.drawable.img_mood_fantasy_1798822831554
        ),
        VoicePersona(
            id = "mysterious_rahasya",
            name = "Veer — Rahasya",
            subtitle = "Mysterious & Suspenseful",
            style = VoiceStyle.MYSTERIOUS,
            geminiVoiceName = "Charon",
            toneDescription = "Low, hushed, deliberate tension with haunting pauses — crafted for thrillers, ghosts, and secrets.",
            stylePrompt = "Speak in a low, mysterious, atmospheric whisper-rich storytelling voice. Keep the pace slow and deliberate with subtle suspenseful pauses between key phrases, like revealing a hidden secret in the dark.",
            defaultBgmId = "mystery_shadow",
            defaultBgmVolume = 0.32f,
            sampleLine = "Raat ke teen baje jab darwaza apne aap khula, kamre mein sirf ek purani laalten jal rahi thi... aur uske peeche ek saaya tha.",
            artworkRes = R.drawable.img_mood_mystery_1798822832713
        ),
        VoicePersona(
            id = "warm_meera",
            name = "Meera — Sneh",
            subtitle = "Warm & Heartfelt",
            style = VoiceStyle.WARM,
            geminiVoiceName = "Aoede",
            toneDescription = "Velvety, comforting, deeply human warmth — ideal for bedtime stories, memoirs, and heartfelt letters.",
            stylePrompt = "Read with a gentle, warm, smiling, deeply comforting voice. Sound natural, intimate, and empathetic, like sharing a cherished memory with a close friend beside a warm fire.",
            defaultBgmId = "warm_hearth",
            defaultBgmVolume = 0.24f,
            sampleLine = "Kabhi kabhi sabse badi taakat zor se bolne mein nahi, balki sukoon se sunne aur muskurane mein chhupi hoti hai.",
            artworkRes = null
        ),
        VoicePersona(
            id = "logical_ananya",
            name = "Kavya — Tark",
            subtitle = "Logical & Crystal Clear",
            style = VoiceStyle.LOGICAL,
            geminiVoiceName = "Kore",
            toneDescription = "Crisp, articulate, balanced authority — built for documentaries, science, facts, and tutorials.",
            stylePrompt = "Deliver in a clear, logical, composed, and articulate documentary narrator voice. Emphasize key concepts naturally with steady rhythm, confident precision, and zero melodrama.",
            defaultBgmId = "logical_focus",
            defaultBgmVolume = 0.18f,
            sampleLine = "Jab hum kisi problem ko teen chhote logical hisson mein baant dete hain, to sabse mushkil sawaal bhi aasaan lagne lagta hai.",
            artworkRes = null
        ),
        VoicePersona(
            id = "mythic_rishi",
            name = "Dev — Mahagatha",
            subtitle = "Deep Ancient Sage",
            style = VoiceStyle.MYTHIC,
            geminiVoiceName = "Orus",
            toneDescription = "Resonant, dignified, timeless gravitas suited for legends, prophecies, and epic chronicles.",
            stylePrompt = "Speak with deep, resonant, timeless authority like an ancient chronicler reciting a sacred legend. Let important words breathe with dignified weight and measured stillness.",
            defaultBgmId = "royal_epic",
            defaultBgmVolume = 0.28f,
            sampleLine = "Samay ki ret par hazaaron samrajya mit gaye, par jo satya ke marg par chala, uska naam aaj bhi ghoomta hai.",
            artworkRes = null
        ),
        VoicePersona(
            id = "lively_tara",
            name = "Tara — Jeevant",
            subtitle = "Expressive & Playful",
            style = VoiceStyle.LIVELY,
            geminiVoiceName = "Leda",
            toneDescription = "Bright, animated, cheerful charm — great for children's adventures, fables, and uplifting tales.",
            stylePrompt = "Narrate with bright, lively, natural enthusiasm and expressive warmth. Keep the energy sparkling and playful without sounding rushed or exaggerated.",
            defaultBgmId = "warm_hearth",
            defaultBgmVolume = 0.22f,
            sampleLine = "Chalo! Aaj hum us udte hue jahaaz par sawar honge jiska rasta sirf taaron ki chamak se khulta hai!",
            artworkRes = null
        )
    )

    val starters = listOf(
        StoryStarter(
            id = "starter_fantasy",
            title = "The Sunken Star Library",
            voiceId = "fantasy_kathakar",
            bgmId = "fantasy_realm",
            text = "Sadiyon se log kehte aaye hain ki Chandragiri ki gehri waadi mein ek aisa pustakalaya chhupa hai jiski chhat par aasmaan ke taare utar aate hain. Har Amavasya ki raat, jab hawa devdar ke pedon se guzarti hai, to uske darwaze ke patthar dheere se khul jaate hain. Aarav ne apna purana kaansye ka deepak uthaya aur pehli seedhi par kadam rakha. Usse bilkul andaza nahi tha ki wahan likhi hui ek adhoori kitaab uski zindagi ki saari disha badal degi."
        ),
        StoryStarter(
            id = "starter_mystery",
            title = "Footsteps at 3 AM",
            voiceId = "mysterious_rahasya",
            bgmId = "mystery_shadow",
            text = "Us haveli mein koi barah saalon se nahi rehta tha. Phir bhi, har mangalwar ko raat theek teen baje, teesri manzil ki khidki par ek peeli roshni jalti thi. Maine apna camera uthaya aur bheege hue aangan se andar kadam rakha. Hawa bilkul tham chuki thi... par upar seedhiyon par kisi ke dheere-dheere chalne ki aawaz saaf sunayi de rahi thi."
        ),
        StoryStarter(
            id = "starter_warm",
            title = "Chai & Old Letters",
            voiceId = "warm_meera",
            bgmId = "warm_hearth",
            text = "Baarish ki boondein khidki ke kaanch par halke-halke dastak de rahi thi. Daadi ne adrak wali chai ka cup mere haath mein rakha aur muskura kar boli: beta, zindagi ki daud mein thoda ruk jaana bhi zaroori hota hai. Un palon ko yaad karo jo bina kisi shor ke dil ko sukoon de jaate hain."
        ),
        StoryStarter(
            id = "starter_logical",
            title = "Why We Remember Stories",
            voiceId = "logical_ananya",
            bgmId = "logical_focus",
            text = "Kya aapne kabhi socha hai ki humein data ya formulas se zyada kahaaniyan kyun yaad rehti hain? Neuroscience ke hisaab se, jab hum sirf facts sunte hain to dimaag ke keval bhasha se jude hisse active hote hain. Lekin ek acchi kahaani sunte waqt hamari kalpana, emotions aur memory centers ek saath kaam karte hain."
        )
    )

    fun voiceById(id: String): VoicePersona =
        voices.firstOrNull { it.id == id } ?: voices.first()

    fun bgmById(id: String): BgmTrack =
        bgmTracks.firstOrNull { it.id == id } ?: bgmTracks.first()
}

@Keep
@IgnoreExtraProperties
data class VoiceGeneration(
    @DocumentId val id: String = "",
    val userId: String = "",
    val title: String = "",
    val scriptText: String = "",
    val voiceId: String = "",
    val voiceName: String = "",
    val voiceStyle: String = VoiceStyle.FANTASY.name,
    val languageCode: String = "auto",
    val bgmTrackId: String = "fantasy_realm",
    val bgmVolume: Double = 0.28,
    val durationMs: Long = 0L,
    val charCount: Int = 0,
    val mixedFileName: String = "",
    val voiceFileName: String = "",
    val favorite: Boolean = false,
    @ServerTimestamp val createdAt: Timestamp? = null,
    @ServerTimestamp val updatedAt: Timestamp? = null
) {
    val parsedStyle: VoiceStyle
        get() = VoiceStyle.fromRaw(voiceStyle)
}

sealed interface UiState<out T> {
    data object Loading : UiState<Nothing>
    data class Success<T>(val data: T) : UiState<T>
    data class Error(val message: String) : UiState<Nothing>
}

sealed interface GenerationStatus {
    data object Idle : GenerationStatus
    data class Working(
        val phaseLabel: String,
        val currentChunk: Int = 0,
        val totalChunks: Int = 0,
        val fraction: Float = 0f
    ) : GenerationStatus
    data class Success(val generation: VoiceGeneration) : GenerationStatus
    data class Error(val message: String) : GenerationStatus
}

data class PlaybackState(
    val activeGenerationId: String? = null,
    val title: String = "",
    val subtitle: String = "",
    val filePath: String = "",
    val isPlaying: Boolean = false,
    val positionMs: Long = 0L,
    val durationMs: Long = 0L,
    val speed: Float = 1.0f,
    val style: VoiceStyle = VoiceStyle.FANTASY,
    val waveform: List<Float> = emptyList(),
    val errorMessage: String? = null
)
