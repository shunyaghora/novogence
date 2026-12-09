package com.novogence.novotunes

import com.novogence.novotunes.data.models.AppConfig
import com.novogence.novotunes.data.models.MusicSource
import com.novogence.novotunes.data.models.RepeatMode
import com.novogence.novotunes.data.models.SourceType
import com.novogence.novotunes.data.storage.ConfigStore
import com.novogence.novotunes.data.storage.RemoteCacheManager
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ConfigAndCacheTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun configStoreRoundTripsJson() {
        val file = tempFolder.newFile("config.json")
        file.delete()

        val store = ConfigStore(file)
        assertEquals(AppConfig(), store.load())

        val sample = AppConfig(
            sources = listOf(
                MusicSource(
                    id = "11111111-1111-1111-1111-111111111111",
                    name = "NAS",
                    type = SourceType.SMB,
                    location = "smb://nas.local/Music",
                    recursive = true,
                    username = "media"
                )
            ),
            includeSubfoldersByDefault = false,
            autoTrackAdvance = false,
            shuffleEnabled = true,
            repeatMode = RepeatMode.ALL,
            volume = 0.75,
            remoteCacheMaxMB = 1024
        )
        store.save(sample)
        assertEquals(sample, store.load())

        // Backward compatibility: older config.json without autoTrackAdvance defaults to true
        file.writeText("""{"includeSubfoldersByDefault":true,"shuffleEnabled":false}""", Charsets.UTF_8)
        assertEquals(true, store.load().autoTrackAdvance)
    }

    @Test
    fun remoteCacheManagerTracksAndClearsFiles() = runBlocking {
        val dir = tempFolder.newFolder("cache")
        val manager = RemoteCacheManager(dir, maxMB = 64)

        val file = manager.cachedFile("src-1", "/music/song.mp3", "mp3")
        file.writeBytes(ByteArray(1024) { 1 })

        val found = manager.existingCachedFile("src-1", "/music/song.mp3", "mp3")
        assertNotNull(found)
        assertEquals(1024L, manager.currentCacheSizeBytes())

        manager.clearAll()
        assertNull(manager.existingCachedFile("src-1", "/music/song.mp3", "mp3"))
        assertEquals(0L, manager.currentCacheSizeBytes())
    }
}
