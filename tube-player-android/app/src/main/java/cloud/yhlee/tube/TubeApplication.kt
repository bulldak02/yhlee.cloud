package cloud.yhlee.tube

import android.app.Application
import cloud.yhlee.tube.data.NewPipeDownloader
import cloud.yhlee.tube.data.SettingsStore
import cloud.yhlee.tube.data.SponsorBlockClient
import cloud.yhlee.tube.data.TubeDatabase
import cloud.yhlee.tube.data.YouTubeRepository
import cloud.yhlee.tube.player.PlaybackController
import org.schabi.newpipe.extractor.NewPipe
import org.schabi.newpipe.extractor.localization.ContentCountry
import org.schabi.newpipe.extractor.localization.Localization
import org.schabi.newpipe.extractor.services.youtube.dashmanifestcreators.YoutubeOtfDashManifestCreator
import org.schabi.newpipe.extractor.services.youtube.dashmanifestcreators.YoutubeProgressiveDashManifestCreator

class TubeApplication : Application() {

    lateinit var database: TubeDatabase
        private set

    lateinit var settingsStore: SettingsStore
        private set

    lateinit var repository: YouTubeRepository
        private set

    lateinit var sponsorBlockClient: SponsorBlockClient
        private set

    override fun onCreate() {
        super.onCreate()
        instance = this

        // Initialize NewPipeExtractor with Korean locale & content country
        NewPipe.init(
            NewPipeDownloader.getInstance(),
            Localization("ko", "KR"),
            ContentCountry("KR")
        )
        YoutubeProgressiveDashManifestCreator.getCache().setMaximumSize(200)
        YoutubeOtfDashManifestCreator.getCache().setMaximumSize(200)

        database = TubeDatabase(this)
        settingsStore = SettingsStore(this)
        repository = YouTubeRepository()
        sponsorBlockClient = SponsorBlockClient()

        PlaybackController.init(this)
    }

    companion object {
        lateinit var instance: TubeApplication
            private set
    }
}
