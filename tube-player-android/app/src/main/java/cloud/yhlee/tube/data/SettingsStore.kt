package cloud.yhlee.tube.data

import android.content.Context
import cloud.yhlee.tube.model.AppSettings
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

class SettingsStore(context: Context) {

    private val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    private val _settings = MutableStateFlow(load())
    val settings: StateFlow<AppSettings> = _settings.asStateFlow()

    val current: AppSettings
        get() = _settings.value

    private fun load(): AppSettings = AppSettings(
        defaultMaxHeight = prefs.getInt(KEY_MAX_HEIGHT, 1080),
        defaultAudioOnly = prefs.getBoolean(KEY_AUDIO_ONLY, false),
        preferKoreanAudioDub = prefs.getBoolean(KEY_PREFER_KO_DUB, false),
        backgroundPlayback = prefs.getBoolean(KEY_BG_PLAY, true),
        autoPip = prefs.getBoolean(KEY_AUTO_PIP, true),
        autoPlayNext = prefs.getBoolean(KEY_AUTO_PLAY_NEXT, true),
        resumePlayback = prefs.getBoolean(KEY_RESUME_PLAY, true),
        sponsorBlockEnabled = prefs.getBoolean(KEY_SB_ENABLED, true),
        sbSkipSponsor = prefs.getBoolean(KEY_SB_SPONSOR, true),
        sbSkipSelfPromo = prefs.getBoolean(KEY_SB_SELFPROMO, true),
        sbSkipInteraction = prefs.getBoolean(KEY_SB_INTERACTION, true),
        sbSkipIntro = prefs.getBoolean(KEY_SB_INTRO, false),
        sbSkipOutro = prefs.getBoolean(KEY_SB_OUTRO, false),
        sbSkipPreview = prefs.getBoolean(KEY_SB_PREVIEW, false),
        sbSkipMusicOffTopic = prefs.getBoolean(KEY_SB_MUSIC_OFFTOPIC, true)
    )

    fun update(transform: (AppSettings) -> AppSettings) {
        val next = transform(_settings.value)
        _settings.value = next
        prefs.edit()
            .putInt(KEY_MAX_HEIGHT, next.defaultMaxHeight)
            .putBoolean(KEY_AUDIO_ONLY, next.defaultAudioOnly)
            .putBoolean(KEY_PREFER_KO_DUB, next.preferKoreanAudioDub)
            .putBoolean(KEY_BG_PLAY, next.backgroundPlayback)
            .putBoolean(KEY_AUTO_PIP, next.autoPip)
            .putBoolean(KEY_AUTO_PLAY_NEXT, next.autoPlayNext)
            .putBoolean(KEY_RESUME_PLAY, next.resumePlayback)
            .putBoolean(KEY_SB_ENABLED, next.sponsorBlockEnabled)
            .putBoolean(KEY_SB_SPONSOR, next.sbSkipSponsor)
            .putBoolean(KEY_SB_SELFPROMO, next.sbSkipSelfPromo)
            .putBoolean(KEY_SB_INTERACTION, next.sbSkipInteraction)
            .putBoolean(KEY_SB_INTRO, next.sbSkipIntro)
            .putBoolean(KEY_SB_OUTRO, next.sbSkipOutro)
            .putBoolean(KEY_SB_PREVIEW, next.sbSkipPreview)
            .putBoolean(KEY_SB_MUSIC_OFFTOPIC, next.sbSkipMusicOffTopic)
            .apply()
    }

    companion object {
        private const val PREFS_NAME = "yhtube_settings"
        private const val KEY_MAX_HEIGHT = "max_height"
        private const val KEY_AUDIO_ONLY = "default_audio_only"
        private const val KEY_PREFER_KO_DUB = "prefer_korean_audio_dub"
        private const val KEY_BG_PLAY = "background_playback"
        private const val KEY_AUTO_PIP = "auto_pip"
        private const val KEY_AUTO_PLAY_NEXT = "auto_play_next"
        private const val KEY_RESUME_PLAY = "resume_playback"
        private const val KEY_SB_ENABLED = "sb_enabled"
        private const val KEY_SB_SPONSOR = "sb_sponsor"
        private const val KEY_SB_SELFPROMO = "sb_selfpromo"
        private const val KEY_SB_INTERACTION = "sb_interaction"
        private const val KEY_SB_INTRO = "sb_intro"
        private const val KEY_SB_OUTRO = "sb_outro"
        private const val KEY_SB_PREVIEW = "sb_preview"
        private const val KEY_SB_MUSIC_OFFTOPIC = "sb_music_offtopic"
    }
}
