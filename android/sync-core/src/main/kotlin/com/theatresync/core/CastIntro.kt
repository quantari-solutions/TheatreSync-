package com.theatresync.core

import java.io.IOException
import java.net.Socket
import java.net.SocketTimeoutException

/**
 * Plays a short clip (the Signature Intro) on a Chromecast through Google's Default Media
 * Receiver and returns when it has finished, so YouTube or screen mirroring can start right
 * after it. Uses the raw Cast v2 connection, like [YouTubeScreenFinder].
 */
class CastIntro(private val connect: () -> Socket) {
    /**
     * @param url where the TV fetches the clip (the phone's own little server)
     * @param maxMs give up waiting after this long (the clip is ~4 s)
     * @return true if the TV played it to the end (or at least started it before [maxMs])
     */
    fun play(url: String, maxMs: Long = 15_000, imageMs: Long? = null): Boolean {
        connect().use { s ->
            s.soTimeout = 500
            val out = s.getOutputStream()
            val input = s.getInputStream()
            fun send(dest: String, ns: String, payload: String) = CastMessage.write(out, CastMessage(SENDER, dest, ns, payload))
            send("receiver-0", CastMessage.NS_CONNECTION, """{"type":"CONNECT"}""")
            send("receiver-0", CastMessage.NS_RECEIVER, """{"type":"LAUNCH","appId":"${CastStatus.APP_DEFAULT_MEDIA_RECEIVER}","requestId":1}""")
            val deadline = System.currentTimeMillis() + maxMs
            var transport: String? = null
            var loaded = false
            var started = false
            val heard = ArrayList<String>() // what the TV said, for the problem report if it never plays
            var loadedAt = 0L
            while (System.currentTimeMillis() < deadline) {
                // A picture never "finishes": keep it up for its time from the load, then hand over.
                if (imageMs != null && loaded && System.currentTimeMillis() - loadedAt >= imageMs) return true
                val m = try { CastMessage.read(input) } catch (_: SocketTimeoutException) { continue }
                val payload = m.payloadUtf8
                when {
                    m.namespace == CastMessage.NS_HEARTBEAT && CastStatus.type(payload) == "PING" ->
                        send(m.sourceId, CastMessage.NS_HEARTBEAT, """{"type":"PONG"}""")
                    m.namespace == CastMessage.NS_RECEIVER && transport == null -> {
                        val app = CastStatus.parseReceiver(payload)
                        if (app?.appId == CastStatus.APP_DEFAULT_MEDIA_RECEIVER && app.transportId != null) {
                            transport = app.transportId
                            send(app.transportId, CastMessage.NS_CONNECTION, """{"type":"CONNECT"}""")
                            send(app.transportId, CastMessage.NS_MEDIA, loadRequest(url, image = imageMs != null))
                            loaded = true; loadedAt = System.currentTimeMillis()
                        }
                    }
                    m.namespace == CastMessage.NS_MEDIA && loaded -> when (playerState(payload).also { st -> if (heard.size < 12) heard += (st ?: CastStatus.type(payload) ?: "?") + idleReason(payload) }) {
                        "PLAYING", "BUFFERING" -> started = true
                        "IDLE" -> if (imageMs == null && (started || payload.contains("\"FINISHED\""))) return true
                        "ERROR" -> throw IOException("TV couldn't play the intro")
                    }
                    m.namespace == CastMessage.NS_MEDIA && payload.contains("LOAD_FAILED") ->
                        throw IOException("TV couldn't load the intro")
                }
            }
            if (!started) throw IOException("TV never started the intro (transport=${transport != null}, heard: ${heard.joinToString().ifBlank { "nothing" }})")
            return true
        }
    }

    /**
     * The Signature card as a live web page on the TV, drawn by the Chromecast's own graphics chip (smooth 60 fps,
     * full glow, no player bar). Opened through DashCast, a free public Chromecast app for showing web pages
     * (app 84912283, the one pychromecast and catt use), so no Cast developer registration is needed. "force"
     * makes DashCast open the page itself rather than in a frame, so an http page from the phone loads.
     * Keeps it up for [showMs] after handing over the page, then returns. Throws if the TV can't open DashCast
     * within [launchTimeoutMs] (the caller then shows the picture instead).
     */
    fun showPage(url: String, showMs: Long, launchTimeoutMs: Long = 8_000): Boolean {
        connect().use { s ->
            s.soTimeout = 500
            val out = s.getOutputStream()
            val input = s.getInputStream()
            fun send(dest: String, ns: String, payload: String) = CastMessage.write(out, CastMessage(SENDER, dest, ns, payload))
            send("receiver-0", CastMessage.NS_CONNECTION, """{"type":"CONNECT"}""")
            send("receiver-0", CastMessage.NS_RECEIVER, """{"type":"LAUNCH","appId":"$APP_DASHCAST","requestId":1}""")
            val launchDeadline = System.currentTimeMillis() + launchTimeoutMs
            var shownAt = 0L
            while (true) {
                val now = System.currentTimeMillis()
                if (shownAt > 0 && now - shownAt >= showMs) return true
                if (shownAt == 0L && now > launchDeadline) throw IOException("TV didn't open the web-page app (DashCast)")
                val m = try { CastMessage.read(input) } catch (_: SocketTimeoutException) { continue }
                val payload = m.payloadUtf8
                when {
                    m.namespace == CastMessage.NS_HEARTBEAT && CastStatus.type(payload) == "PING" ->
                        send(m.sourceId, CastMessage.NS_HEARTBEAT, """{"type":"PONG"}""")
                    m.namespace == CastMessage.NS_RECEIVER && CastStatus.type(payload) == "LAUNCH_ERROR" ->
                        throw IOException("TV refused the web-page app (DashCast): $payload")
                    m.namespace == CastMessage.NS_RECEIVER && shownAt == 0L -> {
                        val app = CastStatus.parseReceiver(payload)
                        if (app?.appId == APP_DASHCAST && app.transportId != null) {
                            send(app.transportId, CastMessage.NS_CONNECTION, """{"type":"CONNECT"}""")
                            send(app.transportId, NS_DASHCAST, dashCastLoad(url))
                            shownAt = System.currentTimeMillis()
                        }
                    }
                }
            }
        }
    }

    /**
     * Closes [appId] on the TV if it's the app running there (e.g. our live screensaver in DashCast), so the TV goes
     * back to its own screen. Returns true if it was running and was asked to stop.
     */
    fun stopApp(appId: String = APP_DASHCAST, timeoutMs: Long = 4_000): Boolean {
        connect().use { s ->
            s.soTimeout = 500
            val out = s.getOutputStream()
            val input = s.getInputStream()
            fun send(dest: String, ns: String, payload: String) = CastMessage.write(out, CastMessage(SENDER, dest, ns, payload))
            send("receiver-0", CastMessage.NS_CONNECTION, """{"type":"CONNECT"}""")
            send("receiver-0", CastMessage.NS_RECEIVER, """{"type":"GET_STATUS","requestId":3}""")
            val deadline = System.currentTimeMillis() + timeoutMs
            while (System.currentTimeMillis() < deadline) {
                val m = try { CastMessage.read(input) } catch (_: SocketTimeoutException) { continue }
                if (m.namespace != CastMessage.NS_RECEIVER) continue
                val session = runningSessionOf(m.payloadUtf8, appId) ?: return false
                send("receiver-0", CastMessage.NS_RECEIVER, """{"type":"STOP","sessionId":"$session","requestId":4}""")
                return true
            }
            return false
        }
    }

    companion object {
        private const val SENDER = "sender-ts-intro"

        /** The session id of [appId] in a RECEIVER_STATUS, if that app is running. */
        fun runningSessionOf(payload: String, appId: String): String? {
            val root = runCatching { kotlinx.serialization.json.Json.parseToJsonElement(payload) as kotlinx.serialization.json.JsonObject }.getOrNull() ?: return null
            val apps = ((root["status"] as? kotlinx.serialization.json.JsonObject)?.get("applications") as? kotlinx.serialization.json.JsonArray) ?: return null
            return apps.mapNotNull { it as? kotlinx.serialization.json.JsonObject }
                .firstOrNull { (it["appId"] as? kotlinx.serialization.json.JsonPrimitive)?.content == appId }
                ?.let { (it["sessionId"] as? kotlinx.serialization.json.JsonPrimitive)?.content }
        }
        /** DashCast: a free, public Chromecast app that shows a web page (pychromecast's APP_DASHCAST). */
        const val APP_DASHCAST = "84912283"
        const val NS_DASHCAST = "urn:x-cast:com.madmod.dashcast"

        /** DashCast's "show this page" message: opened by itself ("force"), no reloading. */
        fun dashCastLoad(url: String): String =
            """{"url":${kotlinx.serialization.json.JsonPrimitive(url)},"force":true,"reload":false,"reload_time":0}"""

        /**
         * [image]: the Signature title card as an animated picture (WebP, endless loop). The TV shows pictures full-screen with no
         * player bar, "LIVE" label or time; the video and live-stream versions got those (0.5.8–0.6.5).
         */
        fun loadRequest(url: String, image: Boolean = false): String =
            if (image) """{"type":"LOAD","requestId":2,"autoplay":true,""" +
                """"media":{"contentId":"$url","contentType":"image/webp","streamType":"NONE","metadata":{"metadataType":4}}}"""
            else """{"type":"LOAD","requestId":2,"autoplay":true,"currentTime":0,""" +
                """"media":{"contentId":"$url","contentType":"video/mp4","streamType":"BUFFERED",""" +
                """"metadata":{"metadataType":0,"title":"TheatreSync"}}}"""

        private fun idleReason(payload: String): String =
            Regex(""""idleReason"\s*:\s*"([A-Z]+)"""").find(payload)?.groupValues?.get(1)?.let { "($it)" } ?: ""

        fun playerState(payload: String): String? =
            Regex(""""playerState"\s*:\s*"([A-Z]+)"""").find(payload)?.groupValues?.get(1)
    }
}
