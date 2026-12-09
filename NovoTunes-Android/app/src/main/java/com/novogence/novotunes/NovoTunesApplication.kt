package com.novogence.novotunes

import android.app.Application
import com.novogence.novotunes.data.models.AppConfig
import com.novogence.novotunes.data.models.MusicSource
import com.novogence.novotunes.data.storage.ConfigStore
import com.novogence.novotunes.data.storage.PlaybackStateStore
import com.novogence.novotunes.data.storage.RemoteCacheManager
import com.novogence.novotunes.data.storage.SecretStore
import com.novogence.novotunes.playback.AudioPlayerEngine
import com.novogence.novotunes.services.LocalFolderScanner
import com.novogence.novotunes.services.MetadataExtractor
import com.novogence.novotunes.services.SftpService
import com.novogence.novotunes.services.SmbService
import com.novogence.novotunes.services.WebDAVService
import okhttp3.OkHttpClient
import java.util.concurrent.TimeUnit

class NovoTunesApplication : Application() {
    lateinit var httpClient: OkHttpClient
        private set
    lateinit var configStore: ConfigStore
        private set
    lateinit var playbackStateStore: PlaybackStateStore
        private set
    lateinit var secretStore: SecretStore
        private set
    lateinit var cacheManager: RemoteCacheManager
        private set
    lateinit var localFolderScanner: LocalFolderScanner
        private set
    lateinit var smbService: SmbService
        private set
    lateinit var sftpService: SftpService
        private set
    lateinit var webDAVService: WebDAVService
        private set
    lateinit var metadataExtractor: MetadataExtractor
        private set
    lateinit var audioEngine: AudioPlayerEngine
        private set

    @Volatile
    var currentConfig: AppConfig = AppConfig()

    override fun onCreate() {
        super.onCreate()

        httpClient = OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(60, TimeUnit.SECONDS)
            .followRedirects(true)
            .build()

        configStore = ConfigStore(this)
        playbackStateStore = PlaybackStateStore(this)
        secretStore = SecretStore(this)

        val loaded = configStore.load()
        currentConfig = loaded

        cacheManager = RemoteCacheManager(this, maxMB = loaded.remoteCacheMaxMB)
        localFolderScanner = LocalFolderScanner(this)
        smbService = SmbService(cacheManager)
        sftpService = SftpService(cacheManager)
        webDAVService = WebDAVService(httpClient, cacheManager)
        metadataExtractor = MetadataExtractor(this)

        audioEngine = AudioPlayerEngine(
            context = this,
            httpClient = httpClient,
            secretStore = secretStore,
            smbService = smbService,
            sftpService = sftpService,
            webDAVService = webDAVService,
            metadataExtractor = metadataExtractor,
            playbackStateStore = playbackStateStore,
            initialShuffle = loaded.shuffleEnabled,
            initialRepeat = loaded.repeatMode,
            initialVolume = loaded.volume,
            initialAutoTrackAdvance = loaded.autoTrackAdvance,
            sourceLookup = { id: String ->
                currentConfig.sources.firstOrNull { it.id == id }
            }
        )
    }
}
