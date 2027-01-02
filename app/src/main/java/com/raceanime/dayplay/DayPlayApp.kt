package com.raceanime.dayplay

import android.app.Application
import com.raceanime.dayplay.auth.GoogleAuthManager
import com.raceanime.dayplay.core.extras.CanvasClient
import com.raceanime.dayplay.core.extras.LastFmClient
import com.raceanime.dayplay.core.extras.LyricsAggregator
import com.raceanime.dayplay.core.extras.SponsorBlockClient
import com.raceanime.dayplay.core.extras.SpotifyMatcher
import com.raceanime.dayplay.core.extras.UnconfiguredSongRecognizer
import com.raceanime.dayplay.data.BackupManager
import com.raceanime.dayplay.data.DayPlayStore
import com.raceanime.dayplay.data.DownloadManager
import com.raceanime.dayplay.extensions.ArchiveTuneArchLoader
import com.raceanime.dayplay.extensions.EchoEapkLoader
import com.raceanime.dayplay.extensions.EchoWasmHost
import com.raceanime.dayplay.extensions.ExtensionRegistry
import com.raceanime.dayplay.player.AudioFxEngine
import com.raceanime.dayplay.player.DayPlayDataSourceFactory
import com.raceanime.dayplay.player.PlayerController
import com.raceanime.dayplay.player.VideoPlayerController
import com.raceanime.dayplay.providers.video.NewPipeBridge
import com.raceanime.dayplay.providers.video.YouTubeVideoProvider
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient
import java.util.concurrent.TimeUnit

class DayPlayApp : Application() {
    private val appScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    lateinit var httpClient: OkHttpClient
        private set
    lateinit var store: DayPlayStore
        private set
    lateinit var googleAuth: GoogleAuthManager
        private set
    lateinit var newPipeBridge: NewPipeBridge
        private set
    lateinit var backupManager: BackupManager
        private set
    lateinit var audioFxEngine: AudioFxEngine
        private set
    lateinit var dataSourceFactory: DayPlayDataSourceFactory
        private set
    lateinit var lyricsAggregator: LyricsAggregator
        private set
    lateinit var lyricsTranslator: com.raceanime.dayplay.core.extras.LyricsTranslator
        private set
    lateinit var spotifyMatcher: SpotifyMatcher
        private set
    lateinit var sponsorBlockClient: SponsorBlockClient
        private set
    lateinit var lastFmClient: LastFmClient
        private set
    lateinit var canvasClient: CanvasClient
        private set
    val songRecognizer = UnconfiguredSongRecognizer()
    lateinit var echoWasmHost: EchoWasmHost
        private set
    lateinit var registry: ExtensionRegistry
        private set
    lateinit var downloadManager: DownloadManager
        private set
    lateinit var playerController: PlayerController
        private set
    lateinit var playbackCoordinator: com.raceanime.dayplay.player.PlaybackCoordinator
        private set
    lateinit var feedCache: com.raceanime.dayplay.data.FeedCache
        private set
    lateinit var videoProvider: YouTubeVideoProvider
        private set
    lateinit var videoPlayerController: VideoPlayerController
        private set

    override fun onCreate() {
        super.onCreate()
        httpClient = OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(25, TimeUnit.SECONDS)
            .followRedirects(true)
            .followSslRedirects(true)
            .addInterceptor { chain ->
                val req = chain.request()
                val b = req.newBuilder()
                if (req.header("User-Agent") == null) {
                    b.header("User-Agent", "DayPlay/${BuildConfig.VERSION_NAME} (Android)")
                }
                if (req.header("Accept") == null) {
                    b.header("Accept", "*/*")
                }
                chain.proceed(b.build())
            }
            .build()

        store = DayPlayStore(this)
        feedCache = com.raceanime.dayplay.data.FeedCache()
        playbackCoordinator = com.raceanime.dayplay.player.PlaybackCoordinator()
        googleAuth = GoogleAuthManager(store, httpClient).also { it.restoreSession() }
        newPipeBridge = NewPipeBridge(httpClient, googleAuth)
        backupManager = BackupManager(this, store)
        audioFxEngine = AudioFxEngine(store)
        dataSourceFactory = DayPlayDataSourceFactory(this, httpClient)
        lyricsAggregator = LyricsAggregator(httpClient)
        lyricsTranslator = com.raceanime.dayplay.core.extras.LyricsTranslator(httpClient)
        spotifyMatcher = SpotifyMatcher(httpClient)
        sponsorBlockClient = SponsorBlockClient(httpClient)
        lastFmClient = LastFmClient(httpClient)
        canvasClient = CanvasClient(httpClient)
        echoWasmHost = EchoWasmHost(this, store)
        registry = ExtensionRegistry(
            context = this,
            store = store,
            httpClient = httpClient,
            echoWasmHost = echoWasmHost,
            echoEapkLoader = EchoEapkLoader(this, store),
            archLoader = ArchiveTuneArchLoader(httpClient),
            lyricsAggregator = lyricsAggregator,
            googleAuth = googleAuth,
            newPipeBridge = newPipeBridge,
        )
        downloadManager = DownloadManager(
            context = this,
            store = store,
            httpClient = httpClient,
            resolveStream = { registry.resolveStream(it) },
            fetchLyrics = { registry.fetchLyrics(it) },
        )
        playerController = PlayerController(
            context = this,
            store = store,
            dataSourceFactory = dataSourceFactory,
            audioFxEngine = audioFxEngine,
            resolveStream = { registry.resolveStream(it) },
            fetchLyrics = { registry.fetchLyrics(it) },
            resolveCanvas = { track ->
                registry.resolveCanvas(track)
                    ?: canvasClient.resolve(track, store.getSetting(DayPlayStore.KEY_CANVAS_ENDPOINT))
            },
            notifyTrackerStart = { registry.notifyTrackerStart(it) },
            notifyTrackerProgress = { t, p, d, playing -> registry.notifyTrackerProgress(t, p, d, playing) },
            notifyTrackerDone = { registry.notifyTrackerDone(it) },
            downloadManagerProvider = { downloadManager },
            sponsorBlockClient = sponsorBlockClient,
            lastFmClient = lastFmClient,
            fetchRadioTracks = { seed -> registry.getRadioTracks(seed) },
            coordinator = playbackCoordinator,
        )
        videoProvider = YouTubeVideoProvider(httpClient, googleAuth, newPipeBridge)
        videoPlayerController = VideoPlayerController(
            context = this,
            store = store,
            dataSourceFactory = dataSourceFactory,
            videoProvider = videoProvider,
            sponsorBlockClient = sponsorBlockClient,
            musicPlayer = playerController,
            coordinator = playbackCoordinator,
        )
        playbackCoordinator.pauseMusic = { playerController.pause() }
        playbackCoordinator.pauseVideo = { videoPlayerController.pauseOnly() }

        appScope.launch {
            registry.initialize()
            googleAuth.refreshProfileIfSignedIn()
        }
    }
}
