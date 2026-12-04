package com.theatresync.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CastIntroTest {
    @Test fun loadRequestIsValidJsonForTheMediaReceiver() {
        val r = CastIntro.loadRequest("http://192.168.1.82:40000/intro")
        val json = kotlinx.serialization.json.Json.parseToJsonElement(r).toString()
        assertTrue(json.contains("\"type\":\"LOAD\""))
        assertTrue(json.contains("\"contentId\":\"http://192.168.1.82:40000/intro\""))
        assertTrue(json.contains("\"autoplay\":true"))
    }

    @Test fun introAsAPictureHasNoPlayerBarOrTitle() {
        val r = CastIntro.loadRequest("http://192.168.1.82:40000/intro", image = true)
        val json = kotlinx.serialization.json.Json.parseToJsonElement(r).toString()
        assertTrue(json.contains("\"contentType\":\"image/webp\""))
        assertTrue(json.contains("\"streamType\":\"NONE\""))
        assertTrue(json.contains("\"metadataType\":4"))
        assertTrue(!json.contains("title"))
    }

    @Test fun dashCastMessageOpensThePageByItself() {
        val json = kotlinx.serialization.json.Json.parseToJsonElement(CastIntro.dashCastLoad("http://192.168.1.82:40000/live/intro.html?mode=intro")).toString()
        assertTrue(json.contains("\"url\":\"http://192.168.1.82:40000/live/intro.html?mode=intro\""))
        assertTrue(json.contains("\"force\":true"))
        assertTrue(json.contains("\"reload\":false"))
    }

    /** A pretend Chromecast: answers LAUNCH with DashCast running, and records what it was asked to show. */
    @Test fun showPageLaunchesDashCastAndSendsThePage() {
        val server = java.net.ServerSocket(0)
        val got = java.util.concurrent.LinkedBlockingQueue<String>()
        Thread {
            server.accept().use { c ->
                val inp = c.getInputStream(); val out = c.getOutputStream()
                c.soTimeout = 3_000
                runCatching {
                    while (true) {
                        val m = CastMessage.read(inp)
                        if (m.payloadUtf8.contains("\"LAUNCH\"")) CastMessage.write(out, CastMessage("receiver-0", m.sourceId, CastMessage.NS_RECEIVER,
                            """{"type":"RECEIVER_STATUS","requestId":1,"status":{"applications":[{"appId":"${CastIntro.APP_DASHCAST}","displayName":"DashCast","transportId":"web-7","sessionId":"s1","namespaces":[{"name":"${CastIntro.NS_DASHCAST}"}]}]}}"""))
                        if (m.namespace == CastIntro.NS_DASHCAST) got.put(m.destinationId + " " + m.payloadUtf8)
                    }
                }
            }
        }.apply { isDaemon = true }.start()
        val ok = CastIntro { java.net.Socket("127.0.0.1", server.localPort) }.showPage("http://10.0.0.2:5000/live/intro.html", showMs = 300)
        assertTrue(ok)
        val sent = got.poll(2, java.util.concurrent.TimeUnit.SECONDS) ?: ""
        assertTrue(sent, sent.startsWith("web-7 "))
        assertTrue(sent, sent.contains("http://10.0.0.2:5000/live/intro.html"))
        server.close()
    }

    @Test(expected = java.io.IOException::class) fun showPageGivesUpWhenTheTvNeverOpensIt() {
        val server = java.net.ServerSocket(0)
        Thread { runCatching { server.accept().use { c -> c.soTimeout = 3_000; runCatching { while (true) CastMessage.read(c.getInputStream()) } } } }.apply { isDaemon = true }.start()
        try { CastIntro { java.net.Socket("127.0.0.1", server.localPort) }.showPage("http://x/", showMs = 100, launchTimeoutMs = 600) } finally { server.close() }
    }

    @Test fun findsTheRunningDashCastSessionToStopIt() {
        val st = """{"type":"RECEIVER_STATUS","status":{"applications":[{"appId":"${CastIntro.APP_DASHCAST}","sessionId":"abc-1","transportId":"web-3"}]}}"""
        assertEquals("abc-1", CastIntro.runningSessionOf(st, CastIntro.APP_DASHCAST))
        assertNull(CastIntro.runningSessionOf(st, "CC1AD845"))
        assertNull(CastIntro.runningSessionOf("""{"type":"RECEIVER_STATUS","status":{"volume":{"level":1}}}""", CastIntro.APP_DASHCAST))
    }

    @Test fun readsPlayerState() {
        assertEquals("PLAYING", CastIntro.playerState("""{"type":"MEDIA_STATUS","status":[{"playerState":"PLAYING","currentTime":1.2}]}"""))
        assertEquals("IDLE", CastIntro.playerState("""{"type":"MEDIA_STATUS","status":[{"playerState":"IDLE","idleReason":"FINISHED"}]}"""))
        assertNull(CastIntro.playerState("""{"type":"MEDIA_STATUS","status":[]}"""))
    }
}

class UpNextTest {
    private val events = """
        [[3,["nowPlaying",{"videoId":"aaaaaaaaaaa","listId":"RDaaaaaaaaaaa","currentIndex":"1","currentTime":"12.1"}]]
        ,[4,["playlistModified",{"videoIds":"zzzzzzzzzzz,aaaaaaaaaaa,bbbbbbbbbbb,ccccccccccc","currentIndex":"1","listId":"RDaaaaaaaaaaa"}]]
        ,[5,["autoplayUpNext",{"videoId":"ddddddddddd"}]]]
    """
    @org.junit.Test fun upNextAfterTheCurrentVideoThenAutoplay() {
        org.junit.Assert.assertEquals(listOf("bbbbbbbbbbb", "ccccccccccc", "ddddddddddd"), UpNext.parse(events))
        org.junit.Assert.assertEquals("RDaaaaaaaaaaa", UpNext.listId(events))
    }
    @org.junit.Test fun singleVideoHasOnlyAutoplay() {
        org.junit.Assert.assertEquals(listOf("ddddddddddd"), UpNext.parse("""[[5,["autoplayUpNext",{"videoId":"ddddddddddd"}]]]"""))
        org.junit.Assert.assertEquals(emptyList<String>(), UpNext.parse("""[[1,["noop"]]]"""))
    }
}

class AdSkipperParsingTest {
    @org.junit.Test fun parsesLoungeEvents() {
        val text = """152
[[40,["onAdStateChange",{"adState":"1","currentTime":"3","isSkipEnabled":"false"}]]
,[41,["onAdStateChange",{"adState":"1","currentTime":"6","isSkipEnabled":"true"}]]
,[42,["onStateChange",{"currentTime":"12.5","state":"1","duration":"300"}]]
,[43,["noop"]]]"""
        val e = LoungeEvents.parse(text)
        org.junit.Assert.assertEquals(listOf(40L, 41L, 42L, 43L), e.map { it.id })
        org.junit.Assert.assertEquals("true", e[1].fields["isSkipEnabled"])
        org.junit.Assert.assertEquals("12.5", e[2].fields["currentTime"])
        org.junit.Assert.assertEquals("noop", e[3].name)
    }

    @org.junit.Test fun sponsorBlockPicksOurVideoAndSkipsInsideSegments() {
        val json = """[{"videoID":"other123456","segments":[{"segment":[1,50],"category":"sponsor"}]},
            {"videoID":"dQw4w9WgXcQ","segments":[{"segment":[30.5,61.2],"category":"sponsor","UUID":"x"},{"segment":[200,200.4],"category":"selfpromo"}]}]"""
        val segs = SponsorBlock.parse(json, "dQw4w9WgXcQ")
        org.junit.Assert.assertEquals(1, segs.size) // the 0.4 s one is ignored
        org.junit.Assert.assertEquals(30.5, segs[0].startSec, 0.001)
        org.junit.Assert.assertNotNull(SponsorBlock.current(segs, 31.0))
        org.junit.Assert.assertNull(SponsorBlock.current(segs, 61.0)) // already at the end
        org.junit.Assert.assertNull(SponsorBlock.current(segs, 10.0))
        org.junit.Assert.assertEquals(4, SponsorBlock.hashPrefix("dQw4w9WgXcQ").length)
        org.junit.Assert.assertTrue(SponsorBlock.url("dQw4w9WgXcQ").contains("category=sponsor"))
    }
}
