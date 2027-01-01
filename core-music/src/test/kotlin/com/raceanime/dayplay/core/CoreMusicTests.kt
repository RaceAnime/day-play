package com.raceanime.dayplay.core

import com.raceanime.dayplay.core.backup.BackupCodec
import com.raceanime.dayplay.core.backup.DayPlayBackup
import com.raceanime.dayplay.core.extras.LyricsAggregator
import com.raceanime.dayplay.core.extras.SpotifyMatcher
import com.raceanime.dayplay.core.model.FeedItem
import com.raceanime.dayplay.core.model.ItemKind
import com.raceanime.dayplay.core.model.Track
import com.raceanime.dayplay.core.repo.CompatibilityStatus
import com.raceanime.dayplay.core.repo.ExtensionFormat
import com.raceanime.dayplay.core.repo.RepoParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CoreMusicTests {

    @Test
    fun parseEchoStoreJsonAndArchAttestationFlag() {
        val echoJson = """
            {"name":"Sample Echo Store","extensions":[
              {"id":"demo","packageId":"com.demo","name":"Demo","version":"1.2.0","runtime":"wasm","downloadUrl":"https://example.com/demo.ewasm","permissions":{"http":["api.example.com"]}}
            ]}
        """.trimIndent()
        val echoRes = RepoParser.parse("in", "https://example.com/store.json", "r1", echoJson, 200, "application/json")
        assertEquals(1, echoRes.extensions.size)
        assertEquals(ExtensionFormat.EWASM, echoRes.extensions[0].format)
        assertEquals(CompatibilityStatus.COMPATIBLE, echoRes.extensions[0].compatibility)

        val archJson = """
            {"modules":[
              {"id":"att","name":"Attested","url":"https://example.com/att.arch","features":["appAttestation@1"]}
            ]}
        """.trimIndent()
        val archRes = RepoParser.parse("in", "https://example.com/index.json", "r2", archJson, 200, "application/json")
        assertEquals(1, archRes.extensions.size)
        assertEquals(ExtensionFormat.ARCH, archRes.extensions[0].format)
        assertEquals(CompatibilityStatus.UNSUPPORTED_ATTESTATION, archRes.extensions[0].compatibility)

        // Real echo_extensions.json array format: `url` is homepage, `updateUrl` is releases endpoint
        val echoIndex = """
            [
              {"id":"artistgrid","type":"music","name":"ArtistGrid","subtitle":"ArtistGrid Extension","iconUrl":"https://example.com/i.png","url":"https://artistgrid.cx","updateUrl":"https://api.github.com/repos/kadirmetin/echo-artistgrid-extension/releases/latest"},
              {"id":"discordrpc","type":"tracker","name":"Discord RPC","subtitle":"Rich Presence","url":"https://discord.com","updateUrl":"https://api.github.com/repos/brahmkshatriya/echo-discord/releases/latest"},
              {"id":"better_lyrics","type":"lyrics","name":"Better Lyrics","subtitle":"Synced lyrics","url":"https://github.com/saizenasato/echo-betterlyrics-extension","updateUrl":"https://api.github.com/repos/saizenasato/echo-betterlyrics-extension/releases/latest"}
            ]
        """.trimIndent()
        val idxRes = RepoParser.parse("in", "https://raw.githubusercontent.com/itsmechinmoy/echo-extensions/main/echo_extensions.json", "r3", echoIndex, 200, "text/plain")
        assertEquals(3, idxRes.extensions.size)
        assertEquals(ExtensionFormat.ECHO_INDEX, idxRes.extensions[0].format)
        assertEquals("https://api.github.com/repos/kadirmetin/echo-artistgrid-extension/releases/latest", idxRes.extensions[0].downloadUrl)
        assertEquals("https://artistgrid.cx", idxRes.extensions[0].homepageUrl)
        assertEquals(com.raceanime.dayplay.core.repo.ExtensionRole.MUSIC, idxRes.extensions[0].role)
        assertEquals(com.raceanime.dayplay.core.repo.ExtensionRole.TRACKER, idxRes.extensions[1].role)
        assertEquals(com.raceanime.dayplay.core.repo.ExtensionRole.LYRICS, idxRes.extensions[2].role)
        assertEquals("ArtistGrid Extension", idxRes.extensions[0].description)
        assertEquals("latest", idxRes.extensions[0].version)
    }

    @Test
    fun parseEnhancedWordSyncedLrc() {
        val raw = "[00:12.50]<00:12.50>Hello <00:13.00>world"
        val lines = LyricsAggregator.parseLrc(raw)
        assertEquals(1, lines.size)
        assertEquals(12500L, lines[0].startMs)
        assertEquals(2, lines[0].words.size)
        assertEquals("Hello world", lines[0].text)
    }

    @Test
    fun spotifyFuzzyMatcherPicksOriginalOverRemix() {
        val matcher = SpotifyMatcher()
        val target = SpotifyMatcher.ImportedTrack("Midnight City", "M83", 243_000L)
        val remix = FeedItem("1", "yt", ItemKind.TRACK, "Midnight City (Slowed Remix)", "M83", track = Track("1", "yt", "Midnight City (Slowed Remix)", "M83", durationMs = 290_000L))
        val orig = FeedItem("2", "yt", ItemKind.TRACK, "Midnight City", "M83", track = Track("2", "yt", "Midnight City", "M83", durationMs = 243_000L))
        assertEquals("2", matcher.pickBestMatch(target, listOf(remix, orig))?.id)
    }

    @Test
    fun backupZipRoundTrip() {
        val backup = DayPlayBackup(
            likedTracks = listOf(Track("t1", "local", "Song", "Artist", isLocal = true)),
            settings = mapOf("oled" to "true"),
        )
        val bytes = BackupCodec.encodeZip(backup)
        val decoded = BackupCodec.decode(bytes).getOrThrow()
        assertEquals(1, decoded.likedTracks.size)
        assertEquals("true", decoded.settings["oled"])
        assertTrue(decoded.schemaVersion == 1)
    }
}
