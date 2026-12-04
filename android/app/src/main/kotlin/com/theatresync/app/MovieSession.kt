package com.theatresync.app

import androidx.core.net.toUri
import android.app.Application
import android.content.Context
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.net.Uri
import android.net.wifi.WifiManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import androidx.core.content.edit
import androidx.mediarouter.media.MediaRouteSelector
import androidx.mediarouter.media.MediaRouter
import com.google.android.gms.cast.CastDevice
import com.google.android.gms.cast.CastMediaControlIntent
import com.google.android.gms.cast.MediaInfo
import com.google.android.gms.cast.MediaLoadRequestData
import com.google.android.gms.cast.MediaMetadata
import com.google.android.gms.cast.MediaSeekOptions
import com.google.android.gms.cast.MediaStatus
import com.google.android.gms.cast.framework.CastContext
import com.google.android.gms.cast.framework.CastSession
import com.google.android.gms.cast.framework.SessionManagerListener
import com.theatresync.core.CastActivity
import com.theatresync.core.CastIntro
import com.theatresync.core.CastStatus
import com.theatresync.core.Dial
import com.theatresync.core.MediaServer
import com.theatresync.core.MediaSource
import com.theatresync.core.Mp4AudioOnly
import com.theatresync.core.Mp4VideoOnly
import com.theatresync.core.YouTubeLounge
import com.theatresync.core.UpNext
import com.theatresync.core.Subtitles
import com.theatresync.core.YouTubeScreenFinder
import com.theatresync.core.Payload
import com.theatresync.core.Platform
import com.theatresync.core.Role
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import java.util.UUID

/**
 * Everything that happens during a movie night, on the host phone:
 *  - finds the Chromecast and sends it the movie (picture) from this phone,
 *  - plays the movie's sound in this phone's headphones, kept in step with the TV,
 *  - mutes the TV/receiver speakers,
 *  - lets friends' iPhones/iPads join over Wi-Fi.
 * All methods must be called on the main thread.
 */
/** Ids of TVs reached over the internet (YouTube), e.g. "dial:away:Media Room TV"; "dial:" so the smart-TV paths apply. */
private const val AWAY = "dial:away:"

class MovieSession(private val app: Application) {

    enum class Phase { SETUP, STARTING, PLAYING, PAUSED, ENDED }

    enum class YouTubeState { IDLE, STARTING, PLAYING, FAILED }

    data class NewDevice(val id: Int, val name: String)

    data class UpNextVideo(val videoId: String, val title: String?, val channel: String?) {
        val thumbnail: String get() = "https://i.ytimg.com/vi/$videoId/mqdefault.jpg"
    }

    /** @param youTubeOnly a smart TV found via DIAL (e.g. Samsung The Frame): YouTube only, no movies. */
    data class Tv(val id: String, val name: String, val isSpeaker: Boolean = false, val youTubeOnly: Boolean = false, val away: Boolean = false, val kind: com.theatresync.core.CastModel.Kind? = null, val samsung: Boolean = false)

    data class Ui(
        val castAvailable: Boolean = true,
        val movieTitle: String? = null,
        val tvs: List<Tv> = emptyList(),
        val connectedTv: String? = null,
        val phase: Phase = Phase.SETUP,
        val positionMs: Long = 0,
        val durationMs: Long = 0,
        val soundDelayMs: Int = 0,
        val headphonesHere: Boolean = true,
        val muteTv: Boolean = true,
        /** The TV only got the picture (surround sound fixed instantly): the room speakers are silent. */
        val tvSoundless: Boolean = false,
        val headphoneName: String? = null,
        val friends: Int = 0,
        val joinAddress: String? = null,
        /** The movie's sound is Dolby/DTS: TapIn guests' browsers can't play it. */
        val guestSoundUnsupported: Boolean = false,
        /** TapIn guests listening in a browser right now, with their sync and the host's controls. */
        val guests: List<com.theatresync.core.Guests.Guest> = emptyList(),
        val driftMs: Long? = null,
        val message: String? = null,
        /** What each Chromecast is showing right now (YouTube, a mirrored tab, …), from any device. */
        val nowCasting: List<TvWatchers.NowCasting> = emptyList(),
        /** YouTube casting started from TheatreSync. */
        val youTube: YouTubeState = YouTubeState.IDLE,
        val youTubeVideoId: String? = null,
        /** The TV the YouTube video was sent to (so the app can open its player at once). */
        val youTubeTvId: String? = null,
        /** Output the owner picked for TheatreSync's sound (AudioDeviceInfo id), or null. */
        val preferredOutputId: Int? = null,
        /** The Chromecast is loading (buffering) the movie right now. */
        val tvBuffering: Boolean = false,
        /** e.g. "4K · H.265 · 30 fps · 48 Mbit/s" for the chosen movie. */
        val movieInfo: String? = null,
        val movieVerdict: CastCompat.Verdict? = null,
        val quality: Quality = Quality.ORIGINAL,
        /** 0–100 while converting the movie for the TV; null when not converting. */
        val prepareProgress: Int? = null,
        /** Estimated seconds left while preparing, once it can be estimated. */
        val prepareEtaSec: Long? = null,
        /** True when only the sound is converted (the picture is copied as it is). */
        val prepareSoundOnly: Boolean = false,
        /** What Start will do with the chosen movie at the chosen quality on the connected TV. */
        val moviePlan: CastCompat.Plan? = null,
        /** Headphone equalizer / bass boost. */
        val fx: HeadphoneFx.Settings = HeadphoneFx.Settings(),
        /** Surround-sound movies: also give the TV (room speakers) sound, which needs a slower conversion. */
        val roomSoundToo: Boolean = false,
        /** Experimental: Quantari + TheatreSync titles on the TV before each movie. */
        val signatureIntro: Boolean = false,
        /** Experimental: YouTube to remembered TVs over the internet when you're away from home. */
        val remoteCast: Boolean = true,
        /** The last Samsung TV search, in plain words (Settings → Samsung TV), for when The Frame isn't listed. */
        val samsungSearch: String? = null,
        /** Linking a smart TV's YouTube by its code. */
        val tvCodeStatus: TvCodeStatus? = null,
        /** Play along (Netflix / Prime Video): which TV it follows, and how it's going. */
        val playAlongTv: String? = null,
        val playAlong: PlayAlong.Status = PlayAlong.Status(),
        /** Quantari screensaver on the TV while connected with nothing playing (Settings → Experimental). */
        val screensaver: Boolean = true,
        /** Projectors / receivers found on the Wi-Fi that can be switched on and off (labels). */
        val powerDevices: List<String> = emptyList(),
        val powerSearching: Boolean = false,
        /** TV whose YouTube sound plays in the headphones (phone player in step with it), or null. */
        val youTubeHeadphonesTv: String? = null,
        /** While a YouTube cast starts: which step it's on (shown instead of a plain spinner). */
        val youTubeStep: Int? = null,
        val youTubeHeadphonesDriftMs: Long? = null,
        val youTubeHeadphonesProblem: String? = null,
        /** The video the headphones player follows: kept while it's on, so a status without the video never tears it down. */
        val youTubeHeadphonesVideo: String? = null,
        /** Is the sound really reaching the headphones? Null when TheatreSync isn't meant to be playing sound. */
        val soundCheck: SoundCheck.Verdict? = null,
        /** Experimental: known headphones connecting move what's playing into them by themselves. */
        val autoDivert: Boolean = false,
        /** Samsung TVs (ids) that answered TheatreSync's remote just now: only these show a remote. */
        val samsungReachable: Set<String> = emptySet(),
        /** Experimental: "Share audio" page (several headphones) shown in the menu. */
        val multiAudio: Boolean = false,
        /** YouTube: what's coming up on each TV (tvId → videos). */
        val upNext: Map<String, List<UpNextVideo>> = emptyMap(),
        /** Subtitles for the chosen movie (file name or "Generated · English"), and whether they show. */
        val subtitleName: String? = null,
        val subtitlesOn: Boolean = true,
        /** Generating subtitles: percent done and seconds left (null when not running). */
        val subtitleProgress: Int? = null,
        /** Smart start: how ready the TV is to play without stalling (null when not waiting). */
        val tvReadyPercent: Int? = null,
        val tvReadyEtaSec: Long? = null,
        /** True while the language's speech pack is downloading (first time only). */
        val subtitleDownloading: Boolean = false,
        val subtitleEtaSec: Long? = null,
        /** YouTube ad skipper + SponsorBlock (on by default). */
        val adSkipper: Boolean = true,
        /** The signature intro is on the TV right now. */
        val introPlaying: Boolean = false,
        /** Headphones that just connected (asks "use them?" while a movie plays). */
        val newDevice: NewDevice? = null,
        /** Bumped whenever outputs appear/disappear, so lists refresh at once. */
        val audioDevicesVersion: Int = 0,
        /** Switch to newly connected headphones without asking. */
        val autoSwitch: Boolean = false,
        /** true = TV confirmed muted, false = TV ignored the mute, null = unknown / not muting. */
        val tvMuteConfirmed: Boolean? = null,
    ) {
        val canStart: Boolean get() = movieTitle != null && connectedTv != null
    }

    private val prefs = app.getSharedPreferences("theatresync", Context.MODE_PRIVATE)
    private val deviceId: String = prefs.getString("deviceId", null) ?: ("android-" + UUID.randomUUID().toString().take(12))
        .also { prefs.edit { putString("deviceId", it) } }

    private val _ui = MutableStateFlow(Ui(fx = HeadphoneFx.load(app))).also { prefs.edit { remove("soundDelayMs") } }
    val ui: StateFlow<Ui> = _ui

    private val main = Handler(Looper.getMainLooper())
    private val castContext: CastContext? = try {
        @Suppress("DEPRECATION")
        CastContext.getSharedInstance(app)
    } catch (_: Exception) {
        null
    }

    private val router = MediaRouter.getInstance(app)
    private val selector = MediaRouteSelector.Builder()
        .addControlCategory(CastMediaControlIntent.categoryForCast(CastMediaControlIntent.DEFAULT_MEDIA_RECEIVER_APPLICATION_ID))
        .build()

    private var movie: ContentUriSource? = null
    private var castSession: CastSession? = null
    private var player: HeadphonePlayer? = null
    private var server: MediaServer? = null
    private val announcer = HostAnnouncer(app)
    private val tvWatchers = TvWatchers { list -> publishNowCasting(list) }
    private var rawNowCasting: List<TvWatchers.NowCasting> = emptyList()
    private var knownTvs: List<TvWatchers.Tv> = emptyList()
    /** Cast sessions the user just stopped: hidden at once, before the TV confirms. */
    private val stoppedSessions = mutableSetOf<String>()

    /** Shown at once after a YouTube cast succeeds, until the TV's own status arrives. */
    private var optimistic: TvWatchers.NowCasting? = null
    private var optimisticUntilMs = 0L

    /** What we told the TV, for the ⓘ technical details if the picture never appears. */
    data class Diagnostics(val movieUrl: String, val phoneIp: String, val tvIp: String?)

    @Volatile var lastDiagnostics: Diagnostics? = null
        private set

    /** Why the last YouTube cast failed, for the ⓘ technical details. */
    @Volatile var lastYouTubeError: String? = null
        private set
    private var startedAtMs = 0L
    private var playingSinceMs = 0L
    // Streaming speed check
    private var lastBytes = 0L
    private var lastBytesAtMs = 0L
    private val speedSamples = ArrayDeque<Double>()
    private val bufferingStarts = ArrayDeque<Long>()
    private var wasBuffering = false
    private var speedWarned = false

    /** Average speed the movie reached the TV recently (Mbit/s), and what the video needs. */
    @Volatile var streamMbps: Double? = null
        private set
    @Volatile var videoMbps: Double? = null
        private set
    private var headphoneWarned = false

    /** Result of the last headphone sound test, for the ⓘ technical details. */
    @Volatile var lastSoundTest: String? = null
        private set

    fun recordSoundTest(summary: String) { lastSoundTest = summary }

    @Volatile var lastSpeedProblem: String? = null
        private set

    /** Why headphone sound didn't start, for the ⓘ technical details. */
    @Volatile var lastHeadphoneProblem: String? = null
        private set
    private var tvEverPlayed = false

    /** Number of times the TV fetched the movie in this session (0 = it never reached the phone). */
    val tvMovieRequests: Int get() = server?.mediaRequests ?: 0
    private var wifiLock: WifiManager.WifiLock? = null
    private var interrupted = false
    private var tickCount = 0

    @Volatile private var snapshot: Payload.PlaybackState? = null

    // ---------------------------------------------------------------- setup

    private fun chooseMovieUnsafe(uri: Uri) {
        // Some file providers throw (permission revoked, cloud file offline): never crash for that.
        val source = try { ContentUriSource.from(app, uri) } catch (_: Exception) { null }
        if (source == null) {
            say(R.string.msg_bad_file)
            return
        }
        movie = source
        movieMedia = null
        qualityChosenByUser = false
        subtitleCues = null
        _ui.update { it.copy(subtitleName = null) }
        prefs.edit { putString(KEY_MOVIE_URI, uri.toString()) }
        _ui.update { it.copy(movieTitle = source.title, message = null, movieInfo = null, movieVerdict = null, prepareProgress = null) }
        inspectMovie(source)
    }

    private val routerCallback = object : MediaRouter.Callback() {
        override fun onRouteAdded(router: MediaRouter, route: MediaRouter.RouteInfo) = guard("routes") { refreshTvs() }
        override fun onRouteRemoved(router: MediaRouter, route: MediaRouter.RouteInfo) = guard("routes") { refreshTvs() }
        override fun onRouteChanged(router: MediaRouter, route: MediaRouter.RouteInfo) = guard("routes") { refreshTvs() }
    }

    /** Call while the setup screen is visible. */
    private fun startTvSearchUnsafe() {
        main.removeCallbacks(stopWatchers)
        samsungFinder.start()
        main.removeCallbacks(dialRepeat)
        main.postDelayed(dialRepeat, 60_000)
        main.removeCallbacks(soundCheckTick)
        main.postDelayed(soundCheckTick, 2_000)
        main.removeCallbacks(samsungReachTick)
        main.post(samsungReachTick)
        // Back in the app: ask every TV for its status now (the card appears with no wait).
        tvWatchers.pollAll()
        scanDial()
        if (castContext == null) return
        applyScanMode()
        refreshTvs()
    }

    // ------------------------------------------------------------- smart TVs via DIAL (YouTube only)

    private var castTvs: List<Tv> = emptyList()
    private data class SeenTv(val tv: Tv, val known: TvWatchers.Tv?, val seenAtMs: Long)
    private val seenTvs = LinkedHashMap<String, SeenTv>()
    private val dialTvs = java.util.concurrent.ConcurrentHashMap<String, Dial.Device>()
    /** When each smart TV last answered: one missed search doesn't drop it (kept 3 minutes). */
    private val dialSeen = java.util.concurrent.ConcurrentHashMap<String, Long>()
    private val samsungFinder by lazy {
        SamsungTvFinder(app) { d -> samsungAnnounced += d.name; main.post { addSmartTv(d) } }
    }
    /** While the app is open: look for smart TVs again every minute. */
    /** Every 2 s: is the sound really playing, and in the headphones? (see [SoundCheck]) */
    private val soundCheckTick = object : Runnable {
        override fun run() { guard("sound check") { runSoundCheck() }; main.postDelayed(this, 2_000) }
    }
    private var soundSinceMs = 0L

    private fun runSoundCheck() {
        val ui = _ui.value
        val ytTv = ui.youTubeHeadphonesTv
        val movie = server != null && ui.headphonesHere && ui.phase in setOf(Phase.PLAYING, Phase.PAUSED)
        if (ytTv == null && !movie) { soundSinceMs = 0L; if (ui.soundCheck != null) _ui.update { it.copy(soundCheck = null) }; return }
        val tvPlaying = if (ytTv != null) youTubeTarget(ytTv)?.playing == true else ui.phase == Phase.PLAYING
        val now = SystemClock.elapsedRealtime()
        if (!tvPlaying) soundSinceMs = 0L else if (soundSinceMs == 0L) soundSinceMs = now
        val am = app.getSystemService(AudioManager::class.java) ?: return
        val outputs = am.getDevices(AudioManager.GET_DEVICES_OUTPUTS)
        val isHeadphones = { type: Int -> AudioOutputs.isHeadphones(type) }
        // Where this app's own sound is going (Android 13+ says, per player); unknown on older phones.
        val toHeadphones: Boolean? = if (Build.VERSION.SDK_INT >= 33) runCatching {
            am.activePlaybackConfigurations.mapNotNull { it.audioDeviceInfo }.takeIf { it.isNotEmpty() }?.any { isHeadphones(it.type) }
        }.getOrNull() else null
        val max = am.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1)
        val verdict = SoundCheck.verdict(
            SoundCheck.Inputs(
                tvPlaying = tvPlaying,
                soundPlaying = am.isMusicActive,
                headphonesConnected = outputs.any { isHeadphones(it.type) },
                toHeadphones = toHeadphones,
                volumePercent = am.getStreamVolume(AudioManager.STREAM_MUSIC) * 100 / max,
                playerRefused = ytTv != null && ui.youTubeHeadphonesProblem != null,
                playingForMs = if (soundSinceMs == 0L) 0L else now - soundSinceMs,
            ),
        )
        if (verdict != ui.soundCheck) _ui.update { it.copy(soundCheck = verdict) }
    }

    /**
     * Every 15 s while the app is open: which Samsung TVs answer on their remote port right now. A remote is only
     * shown for a TV it can really reach (owner, 2026-11-29: "if it can't connect to the TV then the remote should
     * not be shown").
     */
    private val samsungReachTick = object : Runnable {
        override fun run() { checkSamsungReach(); main.postDelayed(this, 15_000) }
    }
    @Volatile private var samsungChecking = false

    private fun checkSamsungReach() {
        if (samsungChecking) return
        val tvs = dialTvs.entries.filter { it.value.manufacturer?.contains("Samsung", true) == true }.map { it.key to hostOf(it.value) }
        if (tvs.isEmpty()) { if (_ui.value.samsungReachable.isNotEmpty()) _ui.update { it.copy(samsungReachable = emptySet()) }; return }
        samsungChecking = true
        Thread({
            try {
                val ok = tvs.filter { (_, ip) -> samsungAnswers(ip) }.map { it.first }.toSet()
                main.post { if (ok != _ui.value.samsungReachable) _ui.update { it.copy(samsungReachable = ok) } }
            } finally { samsungChecking = false }
        }, "samsung-reach").apply { isDaemon = true }.start()
    }

    /** The TV's remote port answers (8001, or 8002 on newer firmware). */
    private fun samsungAnswers(ip: String) =
        com.theatresync.core.NetworkPower.portOpen(ip, com.theatresync.core.SamsungTv.INFO_PORT, 1_200) ||
            com.theatresync.core.NetworkPower.portOpen(ip, 8002, 1_200)

    private fun setSamsungReachable(tvId: String, ok: Boolean) {
        val now = _ui.value.samsungReachable
        val next = if (ok) now + tvId else now - tvId
        if (next != now) _ui.update { it.copy(samsungReachable = next) }
    }

    private val dialRepeat = object : Runnable {
        override fun run() { guard("dial repeat") { lastDialScanMs = 0L; scanDial() }; main.postDelayed(this, 60_000) }
    }

    private fun addSmartTv(d: Dial.Device) {
        // The same TV found several ways (DIAL search, Samsung announcement, address scan, typed address): keep one,
        // matched by its address, not the exact link (owner, 2026-11-29: "I've got 2 of them on the app now").
        // Keep the entry with the TV's real name rather than "Samsung TV (192.168.…)".
        val host = hostOf(d)
        dialTvs.entries.firstOrNull { hostOf(it.value) == host && it.key != "dial:${d.id}" }?.let { (key, old) ->
            dialSeen[key] = SystemClock.elapsedRealtime()
            if (!isPlaceholderName(old.name) || isPlaceholderName(d.name)) return
            dialTvs.remove(key); dialSeen.remove(key)
        }
        dialTvs["dial:${d.id}"] = d
        dialSeen["dial:${d.id}"] = SystemClock.elapsedRealtime()
        publishTvs()
    }
    private fun hostOf(d: Dial.Device) = d.appsUrl.substringAfter("//").substringBefore('/').substringBefore(':')
    private fun isPlaceholderName(name: String) = name.startsWith("Samsung TV (")
    @Volatile private var dialScanning = false
    private var lastDialScanMs = 0L

    private fun publishTvs() {
        val castNames = castTvs.map { it.name.lowercase() }.toSet()
        val smart = dialTvs.entries.sortedBy { isPlaceholderName(it.value.name) }.distinctBy { hostOf(it.value) }
            .map { (id, d) -> Tv(id, d.name.removePrefix("[TV] ").trim(), youTubeOnly = true, samsung = d.manufacturer?.contains("Samsung", true) == true) }
            .filter { it.name.lowercase() !in castNames }.distinctBy { it.name.lowercase() }
            .sortedBy { it.name }
        // TVs YouTube was cast to before, not on this Wi-Fi now (e.g. you're at work): YouTube over the internet.
        val here = (castTvs + smart).map { it.name.lowercase() }.toSet()
        val away = (if (_ui.value.remoteCast) awayTvs().keys else emptySet()).filter { it.lowercase() !in here }.sorted().map { Tv(AWAY + it, it, youTubeOnly = true, away = true) }
        _ui.update { it.copy(tvs = castTvs + smart + away) }
    }

    /**
     * Remote casting from anywhere (YouTube): YouTube's "link with TV" service works over the internet, so
     * each TV's YouTube ID is remembered after a cast at home and reused when you're away.
     */
    private fun awayTvs(): Map<String, String> {
        val saved = prefs.getStringSet("ytAway", emptySet()).orEmpty()
            .mapNotNull { e -> e.split('\t').takeIf { it.size == 2 }?.let { it[0] to it[1] } }.toMap()
        // Older versions kept each Chromecast's YouTube ID by its id ("ytScreen_<id>") and its name in
        // "tvAddr_<id>": use those too, so TVs cast to before this feature appear right away.
        val legacy = prefs.all.keys.filter { it.startsWith("ytScreen_") }.mapNotNull { k ->
            val id = k.removePrefix("ytScreen_")
            val screen = prefs.getString(k, null) ?: return@mapNotNull null
            val name = prefs.getString("tvAddr_$id", null)?.substringBefore('|')?.takeIf { it.isNotBlank() }
                ?: knownTvs.firstOrNull { it.id == id }?.name ?: return@mapNotNull null
            name to screen
        }.toMap()
        return legacy + saved
    }

    private fun rememberAway(name: String, screenId: String) {
        val m = awayTvs().toMutableMap().apply { put(name, screenId) }
        prefs.edit { putStringSet("ytAway", m.map { (k, v) -> "$k\t$v" }.toSet()) }
    }

    /** The kind of each remembered TV (Google TV can be the home hub), by name. */
    fun rememberedKind(name: String): com.theatresync.core.CastModel.Kind? =
        prefs.getString("castKind_$name", null)?.let { runCatching { com.theatresync.core.CastModel.Kind.valueOf(it) }.getOrNull() }

    fun forgetAwayTv(name: String) = guard("forgetAwayTv") {
        prefs.edit { putStringSet("ytAway", (awayTvs() - name).map { (k, v) -> "$k\t$v" }.toSet()) }
        publishTvs()
    }

    /** Looks for Samsung/LG/Sony… TVs on the Wi-Fi (at most once every 30 s). */
    private fun scanDial() {
        val now = SystemClock.elapsedRealtime()
        if (dialScanning || now - lastDialScanMs < 30_000) return
        dialScanning = true
        lastDialScanMs = now
        Thread({
            val wifi = app.applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager
            val lock = runCatching { wifi.createMulticastLock("theatresync-dial").apply { setReferenceCounted(false); acquire() } }.getOrNull()
            try {
                val found = runCatching { Dial.discover(socketFactory = ::wifiSocket) }.getOrDefault(emptyList()) + scanSamsung()
                main.post {
                    found.forEach { addSmartTv(it) }
                    val now2 = SystemClock.elapsedRealtime()
                    dialTvs.keys.filter { now2 - (dialSeen[it] ?: 0L) > 180_000 }.forEach { dialTvs.remove(it); dialSeen.remove(it) }
                    publishTvs()
                }
            } catch (e: Exception) {
                lastYouTubeError = "TV search (DIAL) failed: ${e.javaClass.simpleName}: ${e.message}"
            } finally {
                runCatching { lock?.release() }
                dialScanning = false
            }
        }, "dial-scan").apply { isDaemon = true }.start()
    }

    /**
     * The Frame's own remote, from TheatreSync (home Wi-Fi). "YOUTUBE" opens YouTube on it (DIAL). Power on
     * from standby uses Wake-on-LAN with the TV's address learned while it was on.
     */
    fun samsungKey(tvName: String, key: String) = guard("samsungKey") {
        val entry = dialTvs.entries.firstOrNull { it.value.name.removePrefix("[TV] ").trim() == tvName } ?: return@guard say(R.string.yt_no_tv)
        val d = entry.value
        val ip = d.appsUrl.substringAfter("//").substringBefore(':')
        Thread({
            val result = when (key) {
                "YOUTUBE" -> com.theatresync.core.SamsungRemote.send(ip, "APP:" + com.theatresync.core.SamsungRemote.YOUTUBE_APP)
                "NETFLIX" -> com.theatresync.core.SamsungRemote.send(ip, *com.theatresync.core.SamsungRemote.NETFLIX_APPS.map { "APP:$it" }.toTypedArray())
                "PRIME" -> com.theatresync.core.SamsungRemote.send(ip, *com.theatresync.core.SamsungRemote.PRIME_APPS.map { "APP:$it" }.toTypedArray())
                else -> com.theatresync.core.SamsungRemote.send(ip, key)
            }
            if (key == com.theatresync.core.SamsungRemote.Keys.POWER && result == com.theatresync.core.SamsungRemote.Result.FAILED) {
                prefs.getString("samsungMac_$ip", null)?.let { com.theatresync.core.SamsungRemote.wake(it) }
            }
            main.post {
                // The TV stopped answering (turned off, left the Wi-Fi): its remote goes away until it's back.
                // Power is the exception: the TV may be off on purpose, and Wake-on-LAN was just sent.
                if (result == com.theatresync.core.SamsungRemote.Result.OK) setSamsungReachable(entry.key, true)
                else if (result == com.theatresync.core.SamsungRemote.Result.FAILED && key != com.theatresync.core.SamsungRemote.Keys.POWER) setSamsungReachable(entry.key, false)
                when (result) {
                    com.theatresync.core.SamsungRemote.Result.ALLOW_ON_TV -> say(R.string.samsung_allow)
                    com.theatresync.core.SamsungRemote.Result.FAILED -> if (key != com.theatresync.core.SamsungRemote.Keys.POWER) say(R.string.samsung_no_answer)
                    else -> Unit
                }
            }
        }, "samsung-key").apply { isDaemon = true }.start()
    }

    /** The Samsung TV address typed in Settings (when The Frame isn't found by itself). */
    fun samsungIp(): String = prefs.getString("samsungIp", "").orEmpty()

    fun setSamsungIp(ip: String) = guard("setSamsungIp") {
        prefs.edit().putString("samsungIp", ip.trim()).apply()
        lastDialScanMs = 0L
        scanDial()
    }

    /**
     * Samsung TVs by asking each address on the Wi-Fi (port 8001, "who are you"): finds The Frame even
     * when its Wi-Fi announcement and the DIAL search don't arrive (Art mode, mesh Wi-Fi, router settings).
     */
    private fun scanSamsung(): List<Dial.Device> {
        val found = java.util.concurrent.ConcurrentLinkedQueue<Dial.Device>()
        val port8001 = java.util.concurrent.ConcurrentLinkedQueue<String>()
        val port8080 = java.util.concurrent.ConcurrentLinkedQueue<String>()
        try { return scanSamsungInto(found, port8001, port8080) } finally {
            val t = java.text.DateFormat.getTimeInstance(java.text.DateFormat.SHORT).format(java.util.Date())
            val names = found.joinToString(", ") { "${it.name} (${it.appsUrl.substringAfter("//").substringBefore(':')})" }
            val note = "Last search $t on ${NetworkInfo.localIpv4(app) ?: "no Wi-Fi"}: " +
                (if (found.isEmpty()) "no Samsung TV found." else "found $names.") +
                " Samsung TV answers: ${port8001.joinToString().ifEmpty { "none" }}. YouTube launchers: ${port8080.joinToString().ifEmpty { "none" }}." +
                " Wi-Fi announcements: ${samsungAnnounced.joinToString().ifEmpty { "none" }}."
            _ui.update { it.copy(samsungSearch = note) }
        }
    }

    /** Samsung TVs heard through their Wi-Fi announcement (mDNS), for the search note. */
    val samsungAnnounced: MutableSet<String> = java.util.concurrent.ConcurrentHashMap.newKeySet()

    private fun scanSamsungInto(
        found: java.util.concurrent.ConcurrentLinkedQueue<Dial.Device>,
        port8001: java.util.concurrent.ConcurrentLinkedQueue<String>,
        port8080: java.util.concurrent.ConcurrentLinkedQueue<String>,
    ): List<Dial.Device> {
        samsungIp().takeIf { it.isNotBlank() }?.let { ip ->
            found.add(com.theatresync.core.SamsungTv.device(ip, com.theatresync.core.SamsungTv.query(ip)?.name ?: "Samsung TV ($ip)"))
        }
        val me = NetworkInfo.localIpv4(app) ?: return found.toList()
        val prefix = me.substringBeforeLast('.')
        val pool = java.util.concurrent.Executors.newFixedThreadPool(48)
        try {
            (1..254).map { "$prefix.$it" }.filter { it != me && it != samsungIp() }.map { host ->
                pool.submit {
                    if (com.theatresync.core.NetworkPower.portOpen(host, com.theatresync.core.SamsungTv.INFO_PORT)) {
                        port8001 += host
                        com.theatresync.core.SamsungTv.query(host)?.let { info ->
                            info.mac?.let { prefs.edit { putString("samsungMac_$host", it) } }
                            found.add(com.theatresync.core.SamsungTv.device(host, info.name))
                        }
                    } else if (com.theatresync.core.NetworkPower.portOpen(host, 8080)) {
                        port8080 += host
                        // Some Samsung firmware closes port 8001: its YouTube launcher (DIAL, port 8080) still answers.
                        val d = com.theatresync.core.SamsungTv.device(host, "Samsung TV ($host)")
                        if (runCatching { Dial.youTubeState(d) }.isSuccess) found.add(d)
                    }
                }
            }.forEach { runCatching { it.get(5, java.util.concurrent.TimeUnit.SECONDS) } }
        } finally { pool.shutdownNow() }
        return found.toList()
    }

    /** A UDP socket on the Wi-Fi network (not mobile data), for the smart-TV search. */
    @Suppress("DEPRECATION")
    private fun wifiSocket(): java.net.DatagramSocket {
        val socket = java.net.DatagramSocket()
        runCatching {
            val cm = app.getSystemService(android.net.ConnectivityManager::class.java)
            cm.allNetworks.firstOrNull { cm.getNetworkCapabilities(it)?.hasTransport(android.net.NetworkCapabilities.TRANSPORT_WIFI) == true }
                ?.bindSocket(socket)
        }
        return socket
    }

    private fun isDial(tvId: String) = tvId.startsWith("dial:")

    private fun tvName(tvId: String): String? =
        tvId.removePrefix(AWAY).takeIf { tvId.startsWith(AWAY) } ?: dialTvs[tvId]?.name?.removePrefix("[TV] ")?.trim() ?: knownTvs.firstOrNull { it.id == tvId }?.name

    /** The YouTube "screen ID" of a Chromecast (Cast connection) or a smart TV (DIAL). Blocking. */
    private fun youTubeScreenId(tvId: String): String {
        if (tvId.startsWith(AWAY)) return awayTvs()[tvId.removePrefix(AWAY)] ?: throw java.io.IOException("TV not remembered")
        dialTvs[tvId]?.let { d ->
            val ip = d.appsUrl.substringAfter("//").substringBefore(':')
            val samsung = d.manufacturer?.contains("Samsung", true) == true
            // Linked with the TV's code (YouTube → Settings → Link with TV code): open YouTube on it (best
            // effort) and use that link; the TV's own DIAL screen ID isn't needed.
            prefs.getString("ytPaired_" + d.name.removePrefix("[TV] ").trim(), null)?.let { paired ->
                runCatching { Dial.youTubeScreenId(d, timeoutMs = 4_000, fallbackLaunch = if (samsung) { { com.theatresync.core.SamsungRemote.send(ip, "APP:" + com.theatresync.core.SamsungRemote.YOUTUBE_APP) == com.theatresync.core.SamsungRemote.Result.OK } } else null) }
                return paired
            }
            return Dial.youTubeScreenId(d, fallbackLaunch = if (!samsung) null else {
                { com.theatresync.core.SamsungRemote.send(ip, "APP:" + com.theatresync.core.SamsungRemote.YOUTUBE_APP) == com.theatresync.core.SamsungRemote.Result.OK }
            })
        }
        val tv = knownTvs.firstOrNull { it.id == tvId } ?: throw java.io.IOException("TV not found")
        return YouTubeScreenFinder({ TvWatchers.openTls(tv.address, tv.port) }).screenId()
    }

    /**
     * Battery: an active network scan only while the user still has to pick a TV.
     * Once connected (or a movie is playing) passive discovery is enough.
     */
    private fun applyScanMode() {
        val active = _ui.value.connectedTv == null && _ui.value.phase == Phase.SETUP
        router.addCallback(
            selector, routerCallback,
            if (active) MediaRouter.CALLBACK_FLAG_PERFORM_ACTIVE_SCAN else MediaRouter.CALLBACK_FLAG_REQUEST_DISCOVERY,
        )
    }

    /**
     * Leaving the app: stop the Wi-Fi scan at once (battery), but keep watching the TVs (for as long as
     * TheatreSync runs), so coming back shows what's playing straight away and the notification works.
     */
    private fun stopTvSearchUnsafe() {
        router.removeCallback(routerCallback)
        samsungFinder.stop()
        main.removeCallbacks(dialRepeat)
        main.removeCallbacks(soundCheckTick)
        main.removeCallbacks(samsungReachTick)
        main.removeCallbacks(stopWatchers)
        // TVs keep being watched in the background for as long as TheatreSync runs (owner: run in the
        // background however long needed), so the TV card, Stop and ad muting always work.
    }

    private val stopWatchers = Runnable { guard("stop watchers") { tvWatchers.stopAll() } }

    private val castKinds = java.util.concurrent.ConcurrentHashMap<String, com.theatresync.core.CastModel.Kind>()
    private val probingKinds = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()

    private fun refreshTvs() {
        val routes = router.routes.filter { !it.isDefault && it.isEnabled && it.matchesSelector(selector) }
        val now = SystemClock.elapsedRealtime()
        routes.forEach { r ->
            val device = CastDevice.getFromBundle(r.extras)
            // Speakers (e.g. Nest Audio) can't show video: use a speaker icon for them.
            val speaker = device != null && !device.hasCapability(CastDevice.CAPABILITY_VIDEO_OUT)
            val ip = device?.inetAddress?.hostAddress
            // Which kind of Chromecast (Google TV can host TheatreSync; classic ones can't): checked once per address.
            val kind = ip?.let { castKinds[it] } ?: run {
                if (ip != null && probingKinds.add(ip)) Thread({
                    val k = com.theatresync.core.CastModel.classify(device?.modelName, speaker, com.theatresync.core.CastModel.hasRemoteService(ip))
                    castKinds[ip] = k
                    prefs.edit { putString("castKind_${r.name}", k.name) }
                    main.post { guard("cast kind") { refreshTvs() } }
                }, "cast-kind").apply { isDaemon = true }.start()
                null
            }
            val tv = Tv(r.id, r.name, isSpeaker = speaker, kind = kind)
            val known = device?.inetAddress?.let { TvWatchers.Tv(r.id, r.name, it, device.servicePort.takeIf { p -> p > 0 } ?: 8009) }
            // Same TV under a new id (Android re-created its entry): forget the old one.
            seenTvs.entries.removeAll { (id, e) -> id != r.id && e.tv.name == r.name }
            seenTvs[r.id] = SeenTv(tv, known ?: seenTvs[r.id]?.known, now)
        }
        // A TV that vanishes for a moment (e.g. while it opens YouTube, or right after coming back to the app)
        // stays listed for 45 s, so choices on screen aren't lost and casts in progress can still reach it.
        seenTvs.entries.removeAll { now - it.value.seenAtMs > 45_000 }
        castTvs = seenTvs.values.map { it.tv }.sortedBy { it.name.lowercase() }
        publishTvs()
        knownTvs = seenTvs.values.mapNotNull { it.known }
        prefs.edit { knownTvs.forEach { t -> putString("tvAddr_${t.id}", "${t.name}|${t.address.hostAddress}|${t.port}") } }
        // Watch every TV seen in the last 45 s, so a brief gap in discovery doesn't drop its card.
        tvWatchers.update(knownTvs)
    }

    private fun publishNowCasting(list: List<TvWatchers.NowCasting>) {
        rawNowCasting = list
        // Something else took over the TV showing our live screensaver (YouTube, another phone…): it's no longer ours.
        liveSaver?.let { s ->
            val here = list.firstOrNull { it.tvName == s.tvName }
            if (here != null && here.activity.appId != CastIntro.APP_DASHCAST) {
                endLiveSaver(stopOnTv = false)
                if (castSession == null) { _ui.update { it.copy(connectedTv = null) }; CastIndicator.hide(app) }
            }
        }
        // Our own movie is shown on the playing screen, not as "now casting".
        // Also hide Google's media player left open with nothing loaded after a movie ends.
        val withOptimistic = optimistic?.let { o ->
            val real = list.any { it.tvId == o.tvId && it.activity.appId == o.activity.appId }
            if (real || SystemClock.elapsedRealtime() > optimisticUntilMs) { optimistic = null; list } else list.filterNot { it.tvId == o.tvId } + o
        } ?: list
        // Including YouTube cast to a smart TV (The Frame): it reports its position through YouTube, not Cast. Without
        // this, the headphones player had nothing to follow and "YouTube closed" switched it off at once (owner,
        // 2026-11-29: "I was able to play on YouTube… but I can't hear anything in my earphones").
        noteYouTubePositions(withOptimistic)
        val now = SystemClock.elapsedRealtime()
        val visible = withOptimistic.filterNot {
            val a = it.activity
            val isOptimistic = it === optimistic
            (a.appId == CastStatus.APP_DEFAULT_MEDIA_RECEIVER && (server != null || screensaverServer != null)) ||
                a.appId == CastIntro.APP_DASHCAST || // our live screensaver / intro
                // Any phone's TheatreSync screensaver isn't "something playing".
                (a.contentId?.endsWith("/live.m3u8") == true || a.contentId?.endsWith("/intro?screensaver") == true) ||
                (a.sessionId != null && a.sessionId in stoppedSessions) ||
                // Connected but nothing playing (e.g. Google's player opened just by connecting,
                // or YouTube left open on another TV): the TV row says "Connected" instead.
                (!isOptimistic && a.kind != CastActivity.Kind.MIRRORING && !a.hasMedia) ||
                (!isOptimistic && a.kind != CastActivity.Kind.MIRRORING && a.playerState in setOf(null, "IDLE")) ||
                isStale(it, now)
        }
        _ui.update { it.copy(nowCasting = visible) }
        // Ad skipper runs for every TV showing YouTube (when switched on).
        adSkipper.sync(if (_ui.value.adSkipper) visible.filter { it.activity.kind == CastActivity.Kind.YOUTUBE }.map { it.tvId }.toSet() else emptySet())
    }

    /** Last position seen per TV, to spot TVs that claim "playing" but haven't moved for a while. */
    private val lastMove = HashMap<String, Pair<Double, Long>>()

    private fun isStale(item: TvWatchers.NowCasting, now: Long): Boolean {
        val a = item.activity
        val t = a.currentTimeSec ?: return false
        val key = "${item.tvId}|${a.title}"
        val prev = lastMove[key]
        if (prev == null || prev.first != t || a.playerState != "PLAYING") {
            lastMove[key] = t to now
            return false
        }
        return now - prev.second > 45_000 // "playing" with the clock stuck for 45 s: a stale report
    }

    /** What a TV is doing: its real status, or (smart TVs, which report nothing) our own record. */
    private fun activityFor(tvId: String): CastActivity? =
        rawNowCasting.firstOrNull { it.tvId == tvId }?.activity ?: optimistic?.takeIf { it.tvId == tvId }?.activity

    /** YouTube on any TV is controlled through YouTube's own remote link (the TV's media channel ignores us). */
    private fun usesYouTubeRemote(tvId: String) = isDial(tvId) || activityFor(tvId)?.kind == CastActivity.Kind.YOUTUBE

    /**
     * Smart TVs and remote casts (over the internet) send no Cast status, so YouTube's own remote-control
     * events are read every few seconds: the TV reports playing / paused and its position. That confirms
     * the video really is playing at home, and keeps the card's time and play/pause right.
     */
    @Volatile private var remoteWatchTv: String? = null

    private fun startRemoteWatch(tvId: String) {
        remoteWatchTv = tvId
        Thread({
            var silent = 0
            while (remoteWatchTv == tvId) {
                val link = synchronized(youTubeRemotes) { youTubeRemotes[tvId] }
                val state = link?.let { (l, s) -> runCatching { com.theatresync.core.LoungeState.parse(l.events(s, 5_000)) }.getOrNull() }
                if (state != null) silent = 0 else silent++
                main.post { guard("remote status") { applyRemoteState(tvId, state, silent) } }
                if (link == null || state == null) Thread.sleep(3_000)
            }
        }, "remote-watch").apply { isDaemon = true }.start()
    }

    private fun applyRemoteState(tvId: String, s: com.theatresync.core.LoungeState.State?, silent: Int) {
        val o = optimistic?.takeIf { it.tvId == tvId } ?: return
        val away = tvId.startsWith(AWAY)
        val note = when {
            s == null && silent >= 3 -> app.getString(if (away) R.string.remote_unconfirmed_away else R.string.remote_unconfirmed)
            s == null -> o.activity.subtitle
            s.play == com.theatresync.core.LoungeState.Play.PLAYING -> app.getString(if (away) R.string.remote_playing_away else R.string.remote_playing)
            s.play == com.theatresync.core.LoungeState.Play.PAUSED -> app.getString(R.string.remote_paused)
            s.play == com.theatresync.core.LoungeState.Play.BUFFERING -> app.getString(R.string.remote_buffering)
            s.play == com.theatresync.core.LoungeState.Play.STOPPED -> app.getString(R.string.remote_stopped)
            else -> o.activity.subtitle
        }
        var a = o.activity.copy(subtitle = note)
        if (s != null) {
            s.positionSec?.let { dialPosSec = it; dialPosAtMs = SystemClock.elapsedRealtime() }
            a = a.copy(
                currentTimeSec = s.positionSec ?: a.currentTimeSec,
                durationSec = s.durationSec ?: a.durationSec,
                playerState = when (s.play) {
                    com.theatresync.core.LoungeState.Play.PLAYING -> "PLAYING"
                    com.theatresync.core.LoungeState.Play.PAUSED -> "PAUSED"
                    com.theatresync.core.LoungeState.Play.BUFFERING -> "BUFFERING"
                    else -> a.playerState
                },
                contentId = s.videoId ?: a.contentId,
                imageUrl = s.videoId?.let { "https://i.ytimg.com/vi/$it/hqdefault.jpg" } ?: a.imageUrl,
            )
        }
        optimistic = o.copy(activity = a)
        publishNowCasting(rawNowCasting)
    }

    /** Where a smart TV's video is now (it reports nothing back), estimated from our own commands. */
    private var dialPosSec = 0.0
    private var dialPosAtMs = 0L
    private fun dialPositionSec(tvId: String): Double {
        val playing = activityFor(tvId)?.isPlaying == true
        return dialPosSec + if (playing) (SystemClock.elapsedRealtime() - dialPosAtMs) / 1000.0 else 0.0
    }
    private fun setDialPosition(sec: Double, playing: Boolean? = null) {
        dialPosSec = sec.coerceAtLeast(0.0)
        dialPosAtMs = SystemClock.elapsedRealtime()
        optimistic?.let { o ->
            optimistic = o.copy(activity = o.activity.copy(currentTimeSec = dialPosSec, playerState = playing?.let { if (it) "PLAYING" else "PAUSED" } ?: o.activity.playerState))
            publishNowCasting(rawNowCasting)
        }
    }

    private fun castPlayPauseUnsafe(tvId: String) {
        val a = activityFor(tvId) ?: return
        if (usesYouTubeRemote(tvId)) {
            if (isDial(tvId)) setDialPosition(dialPositionSec(tvId), playing = !a.isPlaying)
            youTubeRemote(tvId, if (a.isPlaying) "pause" else "play")
        } else {
            tvWatchers.playPause(tvId, play = !a.isPlaying)
        }
    }

    private fun castSeekToUnsafe(tvId: String, seconds: Double) {
        val t = seconds.coerceAtLeast(0.0)
        if (usesYouTubeRemote(tvId)) {
            if (isDial(tvId)) setDialPosition(t)
            youTubeRemote(tvId, "seekTo", mapOf("newTime" to "%.1f".format(java.util.Locale.US, t)))
        } else {
            tvWatchers.seekTo(tvId, t)
        }
    }

    private fun castSkipUnsafe(tvId: String, deltaSec: Double) {
        val now = if (isDial(tvId)) dialPositionSec(tvId) else activityFor(tvId)?.currentTimeSec ?: return
        castSeekToUnsafe(tvId, now + deltaSec)
    }


    /** Stops whatever is on that TV. If it's our own Cast session, end that cleanly too. */
    private fun castStopUnsafe(tvId: String) {
        if (isDial(tvId)) {
            remoteWatchTv = null
            youTubeRemote(tvId, "stopVideo")
            optimistic = null
            publishNowCasting(rawNowCasting)
            resetYouTube()
            CastIndicator.hide(app)
            return
        }
        val a = rawNowCasting.firstOrNull { it.tvId == tvId }?.activity
        // Close the card immediately; the TV goes back to its "Ready to cast" screen.
        a?.sessionId?.let { stoppedSessions += it }
        publishNowCasting(rawNowCasting)
        if (server != null && a?.appId == CastStatus.APP_DEFAULT_MEDIA_RECEIVER) {
            stopMovie()
            return
        }
        tvWatchers.stopCasting(tvId)
        // Also over a connection of its own, so Stop works even when the TV isn't being watched right now
        // (app in the background or just restarted: the notification's Stop button).
        tvAddress(tvId)?.let { tv ->
            Thread({ runCatching { com.theatresync.core.CastStopper.stop({ TvWatchers.openTls(tv.address, tv.port) }) } }, "cast-stop").apply { isDaemon = true }.start()
        }
        if (a?.appId == CastStatus.APP_YOUTUBE) resetYouTube()
        if (castSession == null) CastIndicator.hide(app)
    }

    /** A TV's network address: from discovery, or remembered from before (works right after a restart too). */
    private fun tvAddress(tvId: String): TvWatchers.Tv? = knownTvs.firstOrNull { it.id == tvId }
        ?: prefs.getString("tvAddr_$tvId", null)?.split('|')?.takeIf { it.size == 3 }?.let { (name, ip, port) ->
            runCatching { TvWatchers.Tv(tvId, name, java.net.InetAddress.getByName(ip), port.toInt()) }.getOrNull()
        }

    /**
     * Signature Intro before YouTube or mirroring: plays the clip on a Chromecast and returns when it
     * ends (blocking; call off the main thread). Skipped for smart TVs (no media player we can use),
     * when switched off, or while a movie is running.
     */
    private fun playIntroBlocking(tvId: String) {
        if (!_ui.value.signatureIntro || isDial(tvId) || server != null) return
        val tv = tvAddress(tvId) ?: return CrashReporter.handled(app, "signature intro before cast", IllegalStateException("TV address unknown"))
        val ip = NetworkInfo.localIpv4For(app, tv.address) ?: return CrashReporter.handled(app, "signature intro before cast", IllegalStateException("no Wi-Fi address towards the TV"))
        val srv = MediaServer(
            senderId = deviceId,
            clockMs = { SystemClock.elapsedRealtime() },
            stateProvider = { null },
            helloProvider = { Payload.Hello(Build.MODEL.take(64).ifBlank { "Android" }, Platform.ANDROID, Role.HOST, BuildConfig.VERSION_NAME, listOf(1)) },
        )
        srv.intro = signatureCard()
        srv.files = liveCardFiles() // empty if they can't be read: then only the picture is offered
        try {
            val port = srv.start()
            val intro = CastIntro({ TvWatchers.openTls(tv.address, tv.port) })
            // First choice: the live card, drawn by the TV itself (smooth 60 fps, full glow). The next step (YouTube
            // or mirroring) takes over the TV anyway. If the TV can't open it, the animated picture as before.
            val live = srv.files.isNotEmpty() && runCatching { intro.showPage("http://$ip:$port/live/intro.html?mode=intro", showMs = LIVE_INTRO_MS) }
                .onFailure { CrashReporter.handled(app, "live signature intro (falling back to the picture)", it as? Exception ?: Exception(it)) }
                .getOrDefault(false)
            if (!live) intro.play("http://$ip:$port/intro", imageMs = INTRO_MS)
        } catch (e: Exception) {
            CrashReporter.handled(app, "signature intro before cast", e) // never block the cast itself
        } finally {
            srv.stop()
        }
    }

    /** Mirroring: show the intro on the TV first, then hand over to Android's screen-cast screen. */
    fun playIntroThen(tvId: String?, then: () -> Unit) = guard("intro then") {
        if (tvId == null || !_ui.value.signatureIntro) return@guard then()
        Thread({ playIntroBlocking(tvId); main.post(then) }, "intro").start()
    }

    /** The TV to use when the owner didn't pick one: the connected TV, else the only Chromecast with a screen. */
    fun defaultTvId(): String? =
        _ui.value.tvs.firstOrNull { it.name == _ui.value.connectedTv }?.id
            ?: _ui.value.tvs.filter { !it.youTubeOnly && !it.isSpeaker }.singleOrNull()?.id

    private val titleCache = java.util.concurrent.ConcurrentHashMap<String, Pair<String?, String?>>()
    private val upNextList = java.util.concurrent.ConcurrentHashMap<String, String>() // tvId → playlist ID

    /** Reads what's queued on the TV's YouTube and looks up the titles (YouTube oEmbed). */
    fun refreshUpNext(tvId: String) = guard("refreshUpNext") {
        if (tvName(tvId) == null) return@guard
        Thread({
            runCatching {
                val (lounge, session) = synchronized(youTubeRemotes) { youTubeRemotes[tvId] }
                    ?: YouTubeLounge().let { l -> (l to l.bind(l.loungeToken(youTubeScreenId(tvId)))).also { synchronized(youTubeRemotes) { youTubeRemotes[tvId] = it } } }
                val events = lounge.events(session)
                UpNext.listId(events)?.let { upNextList[tvId] = it }
                val ids = UpNext.parse(events)
                if (ids.isEmpty()) return@runCatching
                val videos = ids.map { id ->
                    val (title, channel) = titleCache.getOrPut(id) { oEmbed(id) }
                    UpNextVideo(id, title, channel)
                }
                main.post { _ui.update { it.copy(upNext = it.upNext + (tvId to videos)) } }
            }
        }, "up-next").apply { isDaemon = true }.start()
    }

    /** Title and channel of a YouTube video from its public oEmbed page; nulls if offline. */
    private fun oEmbed(videoId: String): Pair<String?, String?> = runCatching {
        val c = java.net.URL("https://www.youtube.com/oembed?format=json&url=" +
            java.net.URLEncoder.encode("https://www.youtube.com/watch?v=$videoId", "UTF-8")).openConnection() as java.net.HttpURLConnection
        c.connectTimeout = 5_000; c.readTimeout = 5_000
        val body = c.inputStream.use { it.readBytes().decodeToString() }
        fun field(name: String) = Regex(""""$name"\s*:\s*"((?:[^"\\]|\\.)*)"""").find(body)?.groupValues?.get(1)
            ?.replace("\\u0026", "&")?.replace("\\\"", "\"")
        field("title") to field("author_name")
    }.getOrDefault(null to null)

    /** Play one of the Up next videos now (inside the same playlist / Mix when there is one). */
    fun playUpNext(tvId: String, videoId: String) {
        val params = mutableMapOf("videoId" to videoId, "currentTime" to "0")
        upNextList[tvId]?.let { params["listId"] = it }
        youTubeRemote(tvId, "setPlaylist", params)
        _ui.update { it.copy(upNext = it.upNext + (tvId to (it.upNext[tvId].orEmpty().dropWhile { v -> v.videoId != videoId }.drop(1)))) }
    }

    /** One YouTube remote link per TV, reused so Next/Previous/captions respond quickly. */
    private val youTubeRemotes = HashMap<String, Pair<YouTubeLounge, YouTubeLounge.Session>>()

    /** Next / previous video on the TV's YouTube app. */
    fun youTubeNext(tvId: String) = youTubeSkipVideo(tvId, "next")
    fun youTubePrevious(tvId: String) = youTubeSkipVideo(tvId, "previous")

    /** Next/previous, then check the TV really changed video; YouTube ignores it with nothing queued. */
    private fun youTubeSkipVideo(tvId: String, command: String) {
        val before = activityFor(tvId)?.contentId
        youTubeRemote(tvId, command)
        if (isDial(tvId)) return // smart TVs report nothing back to compare with
        main.postDelayed({
            guard("check $command") {
                val after = activityFor(tvId)?.contentId
                if (before != null && after == before) {
                    say(if (command == "next") R.string.yt_no_next else R.string.yt_no_previous)
                    CrashReporter.handled(app, "YouTube $command had no effect", IllegalStateException("video stayed $before"))
                }
            }
        }, 5_000)
    }

    /** Captions on (in [language], e.g. "en") or off (null) for the video playing on the TV. */
    fun youTubeCaptions(tvId: String, videoId: String?, language: String?) =
        youTubeRemote(tvId, "setSubtitlesTrack", mapOf("videoId" to (videoId ?: ""), "languageCode" to (language ?: "")))

    private fun youTubeRemote(tvId: String, command: String, params: Map<String, String> = emptyMap()) = guard("YouTube $command") {
        if (tvName(tvId) == null) return@guard say(R.string.yt_no_tv)
        Thread({
            fun link(): Pair<YouTubeLounge, YouTubeLounge.Session> {
                val screenId = youTubeScreenId(tvId)
                val lounge = YouTubeLounge()
                return (lounge to lounge.bind(lounge.loungeToken(screenId))).also { synchronized(youTubeRemotes) { youTubeRemotes[tvId] = it } }
            }
            try {
                val (lounge, s) = synchronized(youTubeRemotes) { youTubeRemotes[tvId] } ?: link()
                try { lounge.command(s, command, params) } catch (_: Exception) {
                    // The link expires after a while: make a fresh one and try once more.
                    val (l2, s2) = link()
                    l2.command(s2, command, params)
                }
                if (!isDial(tvId)) main.postDelayed({ tvWatchers.pollNow(tvId) }, 800)
            } catch (e: Exception) {
                lastYouTubeError = "YouTube $command failed: ${e.javaClass.simpleName}: ${e.message}"
                CrashReporter.handled(app, "YouTube $command", e)
                main.post { say(R.string.yt_remote_failed) }
            }
        }, "youtube-remote").start()
    }

    /**
     * Plays a YouTube video on the chosen TV: starts the YouTube app on the Chromecast and
     * tells it which video to play (Lounge API). Runs off the main thread.
     */
    fun castYouTube(videoId: String, tvId: String) = guard("castYouTube") { castYouTubeUnsafe(videoId, tvId) }

    private fun castYouTubeUnsafe(videoId: String, tvId: String) {
        if (server != null) return say(R.string.yt_stop_movie_first)
        stopScreensaver() // YouTube takes over the TV
        val name = tvName(tvId) ?: return say(R.string.yt_no_tv)
        val tv = object { val id = tvId; val name = name }
        _ui.update { it.copy(youTube = YouTubeState.STARTING, youTubeVideoId = videoId, youTubeTvId = tv.id, message = null) }
        Thread({
            var step = "playing the Signature Intro"
            fun show(res: Int) = _ui.update { it.copy(youTubeStep = res) }
            val ok = try {
                // Faster start: YouTube's remote link only needs the TV's YouTube ID (remembered from last
                // time), so set it up while the intro plays instead of after it.
                val known = prefs.getString("ytScreen_$tvId", null)
                val early = known?.let { id ->
                    java.util.concurrent.FutureTask { runCatching { YouTubeLounge().let { l -> l to l.bind(l.loungeToken(id)) } }.getOrNull() }
                        .also { Thread(it, "youtube-prepare").start() }
                }
                if (_ui.value.signatureIntro && !isDial(tvId)) show(R.string.yt_step_intro)
                playIntroBlocking(tvId)
                step = "starting YouTube on the TV"
                show(R.string.yt_step_opening)
                val screenId = youTubeScreenId(tvId)
                prefs.edit { putString("ytScreen_$tvId", screenId) }
                if (!tvId.startsWith(AWAY)) rememberAway(name, screenId)
                step = "asking YouTube to play the video"
                show(R.string.yt_step_video)
                val prepared = if (screenId == known) runCatching { early?.get(8, java.util.concurrent.TimeUnit.SECONDS) }.getOrNull() else null
                var (lounge, session) = prepared ?: retrying { YouTubeLounge().let { l -> l to l.bind(l.loungeToken(screenId)) } }
                try {
                    lounge.setPlaylist(session, videoId)
                } catch (e: Exception) {
                    if (prepared == null) throw e
                    // The early link went stale: make a fresh one.
                    retrying { YouTubeLounge().let { l -> lounge = l; session = l.bind(l.loungeToken(screenId)) } }
                    retrying { lounge.setPlaylist(session, videoId) }
                }
                synchronized(youTubeRemotes) { youTubeRemotes[tvId] = lounge to session }
                // Away (over the internet): YouTube tells us whether the TV is connected to the link. If it
                // isn't, nothing will play there, so say so plainly instead of "connecting" for ever.
                if (tvId.startsWith(AWAY) && session.screenListening == false) {
                    lastYouTubeError = "Remote cast: the TV's YouTube isn't connected (loungeStatus has no LOUNGE_SCREEN)"
                    main.post { say(R.string.remote_not_listening) }
                }
                // Sound in headphones was on last time: switch it on again for this video.
                if (prefs.getBoolean("ytHeadphones", true) && currentHeadphones() != null) main.postDelayed({ setYouTubeHeadphones(tvId, true) }, 2_500)
                lastYouTubeError = null
                true
            } catch (e: Exception) {
                lastYouTubeError = "Failed while $step: ${e.javaClass.simpleName}: ${e.message}"
                CrashReporter.handled(app, "YouTube cast ($step)", e)
                false
            }
            main.post {
                if (ok) {
                    // Show the player straight away with the video's thumbnail; the TV's real
                    // status (title, channel, position) replaces it within a couple of seconds.
                    optimistic = TvWatchers.NowCasting(
                        tv.id, tv.name,
                        CastActivity(
                            appId = CastStatus.APP_YOUTUBE, appName = "YouTube", kind = CastActivity.Kind.YOUTUBE,
                            imageUrl = "https://i.ytimg.com/vi/$videoId/hqdefault.jpg", playerState = "BUFFERING",
                        ),
                    )
                    // Smart TVs (DIAL) send no status back, so keep their card until stopped.
                    optimisticUntilMs = SystemClock.elapsedRealtime() + if (isDial(tv.id)) 6 * 3_600_000L else 20_000L
                    if (isDial(tv.id)) { dialPosSec = 0.0; dialPosAtMs = SystemClock.elapsedRealtime() }
                    if (isDial(tv.id)) optimistic = optimistic?.copy(activity = optimistic!!.activity.copy(playerState = "PLAYING", contentId = videoId, title = null))
                    publishNowCasting(rawNowCasting)
                    if (!isDial(tv.id)) tvWatchers.pollNow(tv.id) else startRemoteWatch(tv.id)
                    CastIndicator.show(app, app.getString(R.string.casting_youtube_to, tv.name), tv.id)
                }
                _ui.update { it.copy(youTube = if (ok) YouTubeState.PLAYING else YouTubeState.FAILED, youTubeStep = null) }
            }
        }, "youtube-cast").start()
    }

    fun resetYouTube() = _ui.update { it.copy(youTube = YouTubeState.IDLE) }

    /** Network steps to YouTube: try up to 3 times (crash report: a Wi-Fi blip aborted the link mid-request). */
    private fun <T> retrying(block: () -> T): T {
        var last: Exception? = null
        repeat(3) { attempt ->
            try { return block() } catch (e: java.io.IOException) { last = e; Thread.sleep(800L * (attempt + 1)) }
        }
        throw last!!
    }


    private fun connectTvUnsafe(id: String) {
        router.routes.firstOrNull { it.id == id }?.select()
    }

    private fun disconnectTvUnsafe() {
        if (liveSaver != null) {
            endLiveSaver(stopOnTv = true)
            _ui.update { it.copy(connectedTv = null) }
            CastIndicator.hide(app)
        }
        castContext?.sessionManager?.endCurrentSession(true)
    }

    private fun sessionListener() = object : SessionManagerListener<CastSession> {
        override fun onSessionStarted(session: CastSession, sessionId: String) = guard("tv connected") { onTvConnected(session) }
        override fun onSessionResumed(session: CastSession, wasSuspended: Boolean) = guard("tv resumed") { onTvConnected(session) }
        override fun onSessionEnded(session: CastSession, error: Int) = guard("tv disconnected") { onTvDisconnected() }
        override fun onSessionStartFailed(session: CastSession, error: Int) = say(R.string.msg_tv_failed)
        override fun onSessionStarting(session: CastSession) {}
        override fun onSessionEnding(session: CastSession) {}
        override fun onSessionResuming(session: CastSession, sessionId: String) {}
        override fun onSessionResumeFailed(session: CastSession, error: Int) {}
        override fun onSessionSuspended(session: CastSession, reason: Int) {}
    }

    private fun onTvConnected(session: CastSession) {
        castSession = session
        endLiveSaver(stopOnTv = false) // connected again: the media player replaced any live screensaver
        restoreTvSoundIfWeMutedIt(session)
        val tvName = session.castDevice?.friendlyName ?: "Chromecast"
        _ui.update { it.copy(connectedTv = tvName, message = null) }
        if (server == null) CastIndicator.show(app, app.getString(R.string.casting_to, tvName))
        if (castContext != null) applyScanMode()
        refreshVerdict()
        // Back from the live screensaver to do something (start the movie): do it now, no screensaver.
        afterReconnect?.let { next -> afterReconnect = null; main.post { guard("after reconnect") { next() } }; return }
        // Nothing playing yet: show the screensaver instead of the Chromecast's grey "cast" screen.
        main.postDelayed({ guard("screensaver") { maybeStartScreensaver() } }, 2_000)
    }

    // ---------------------------------------------------------------- TV screensaver

    /** Serves the looping screensaver clip while the TV is connected but idle. */
    @Volatile private var screensaverServer: MediaServer? = null

    /**
     * Connected to a Chromecast with nothing on it: play the Quantari / TheatreSync screensaver so the projector
     * shows that instead of Google's grey cast screen. It's an endless live stream from the phone: the Signature
     * Intro as 12 different 15 s scenes (each rising from and dissolving into pure black, with its own timing,
     * glow swells, light sweeps and sparks), in an ever-changing random order ([EndlessHls]), never a short loop.
     * Leaves the TV alone if a movie, YouTube or anything else is playing.
     */
    private fun maybeStartScreensaver(force: Boolean = false) {
        val session = castSession?.takeIf { it.isConnected } ?: return
        if (!(_ui.value.screensaver || force) || server != null || screensaverServer != null) return
        val client = session.remoteMediaClient ?: return
        if (client.mediaInfo != null && client.playerState != MediaStatus.PLAYER_STATE_IDLE) return
        val ip = NetworkInfo.localIpv4For(app, session.castDevice?.inetAddress) ?: return
        val srv = MediaServer(
            senderId = deviceId,
            clockMs = { SystemClock.elapsedRealtime() },
            stateProvider = { null },
            helloProvider = { Payload.Hello(Build.MODEL.take(64).ifBlank { "Android" }, Platform.ANDROID, Role.HOST, BuildConfig.VERSION_NAME, listOf(1)) },
        )
        // The Signature title card as a still picture: the TV shows pictures full-screen with no player bar,
        // "LIVE" label or time, and it stays exactly as it is (no fade to black, no restart like a video).
        srv.intro = signatureCard()
        srv.files = liveCardFiles() // empty if they can't be read: then only the picture is offered
        val port = try { srv.start() } catch (_: Exception) { return }
        screensaverServer = srv
        val url = "http://$ip:$port/intro?screensaver"
        val pictureFallback = {
            if (castSession === session && session.isConnected) {
                client.load(MediaLoadRequestData.Builder().setMediaInfo(signatureCardInfo(url)).setAutoplay(true).build())
                    .setResultCallback { r -> if (!r.status.isSuccess) stopScreensaver() }
            }
        }
        // The live card first (smooth 60 fps, full glow; owner, 2026-12-04: the screensaver too). The TV switches to
        // DashCast, which ends TheatreSync's own Chromecast connection: the TV stays shown as connected
        // ([liveSaver]) and TheatreSync reconnects by itself when a movie starts. If DashCast won't open: the picture.
        val device = session.castDevice
        val busy = _ui.value.phase != Phase.SETUP || afterReconnect != null || SystemClock.elapsedRealtime() < noLiveSaverUntil
        if (device == null || busy || srv.files.isEmpty()) return pictureFallback()
        val saver = LiveSaver(router.selectedRoute.id, device.friendlyName ?: "Chromecast", device.inetAddress, device.servicePort, srv)
        liveSaver = saver
        Thread({
            val ok = runCatching {
                CastIntro({ TvWatchers.openTls(saver.address, saver.port) }).showPage("http://$ip:$port/live/intro.html", showMs = 0)
            }.onFailure { CrashReporter.handled(app, "live screensaver (falling back to the picture)", it as? Exception ?: Exception(it)) }.getOrDefault(false)
            main.post { guard("live screensaver") { if (!ok && liveSaver === saver) { liveSaver = null; pictureFallback() } } }
        }, "live-screensaver").apply { isDaemon = true }.start()
    }

    /** The live screensaver showing on a TV through DashCast (TheatreSync's own Chromecast connection let go meanwhile). */
    private data class LiveSaver(val routeId: String?, val tvName: String, val address: java.net.InetAddress, val port: Int, val server: MediaServer)
    @Volatile private var liveSaver: LiveSaver? = null
    /** Something to do once TheatreSync has reconnected to the TV after the live screensaver (e.g. start the movie). */
    private var afterReconnect: (() -> Unit)? = null
    /** No live screensaver until then (a movie is being prepared: converting, starting). */
    private var noLiveSaverUntil = 0L

    /** Ends the live screensaver; [stopOnTv] also closes it on the TV (back to the TV's own screen). */
    private fun endLiveSaver(stopOnTv: Boolean) {
        val s = liveSaver ?: return
        liveSaver = null
        if (screensaverServer === s.server) screensaverServer = null
        if (stopOnTv) Thread({ runCatching { CastIntro({ TvWatchers.openTls(s.address, s.port) }).stopApp() }; s.server.stop() }, "stop-live-screensaver").apply { isDaemon = true }.start()
        else s.server.stop()
    }

    /**
     * After the live screensaver: reconnects to that TV (its media player opens, replacing the screensaver) and
     * then does [then]. False if there's no live screensaver to come back from.
     */
    private fun reconnectAfterSaver(then: () -> Unit): Boolean {
        val s = liveSaver ?: return false
        val route = router.routes.firstOrNull { it.id == s.routeId } ?: router.routes.firstOrNull { it.name == s.tvName } ?: return false
        afterReconnect = then
        noLiveSaverUntil = SystemClock.elapsedRealtime() + 120_000
        endLiveSaver(stopOnTv = false)
        route.select()
        return true
    }

    /**
     * The Signature title card, alive: an animated picture that loops seamlessly forever (glow breathing and
     * drifting, shine across the swooshes, light along the line, wandering particles; the words stay still).
     * Pictures get no player bar, "LIVE" or time on the TV. Its first frame is the full card, so a TV that
     * doesn't animate pictures still shows the card. Made from docs/intro/loop.html.
     */
    private fun signatureCard() = RawResourceSource(app, R.raw.signature_card_live, "TheatreSync", "image/webp")

    /** The live Signature card (docs/intro/live.html) and its pre-rendered pictures, served to the TV by the phone. */
    /**
     * The live Signature card (docs/intro/live.html) and its pre-rendered pictures, served to the TV by the phone.
     * Read into memory (they're small), which works whether or not the app packed them compressed: 0.7.12 read the
     * page straight from the app file, Android had compressed it, and the intro and screensaver vanished. Never
     * throws: if anything can't be read, the map is empty and the TV gets the picture instead.
     */
    private fun liveCardFiles(): Map<String, com.theatresync.core.MediaSource> = runCatching {
        fun res(id: Int, name: String, type: String) = BytesSource(app.resources.openRawResource(id).use { it.readBytes() }, name, type)
        mapOf(
            "/live/intro.html" to res(R.raw.live_intro, "TheatreSync", "text/html; charset=utf-8"),
            "/live/intro_logo.png" to res(R.raw.intro_logo, "logo", "image/png"),
            "/live/intro_text.png" to res(R.raw.intro_text, "title", "image/png"),
            "/live/intro_bloom.png" to res(R.raw.intro_bloom, "glow", "image/png"),
        )
    }.onFailure { CrashReporter.handled(app, "live signature card files", it as? Exception ?: Exception(it)) }.getOrDefault(emptyMap())

    /** A picture for the TV: full-screen, no controls, no title, no progress bar. */
    private fun signatureCardInfo(url: String) = MediaInfo.Builder(url).setContentUrl(url)
        .setStreamType(MediaInfo.STREAM_TYPE_NONE).setContentType("image/webp")
        .setMetadata(MediaMetadata(MediaMetadata.MEDIA_TYPE_PHOTO))
        .build()

    private fun stopScreensaver() {
        if (liveSaver != null) {
            endLiveSaver(stopOnTv = true)
            // The TV goes back to its own screen and TheatreSync isn't connected to it any more.
            if (castSession == null) { _ui.update { it.copy(connectedTv = null) }; CastIndicator.hide(app) }
        }
        screensaverServer?.stop()
        screensaverServer = null
    }

    /**
     * Remote → Wake: turns the projector / TV and AV receiver on through the Chromecast. Starting playback
     * makes the Chromecast send HDMI-CEC "One Touch Play", which switches on CEC devices on its HDMI chain.
     */
    fun wakeTv(tvId: String) = guard("wakeTv") {
        val name = tvName(tvId)
        if (castSession?.isConnected == true && name != null && name == _ui.value.connectedTv) maybeStartScreensaver(force = true)
        else connectTvUnsafe(tvId) // connecting starts the screensaver (when on), which wakes the chain
        say(R.string.msg_wake_sent)
    }

    // ------------------------------------------------------------- projector & receiver on / off

    private var powerFoundAtMs = 0L
    private val powerDevices: List<com.theatresync.core.NetworkPower.Device>
        get() = prefs.getStringSet("powerDevices", emptySet()).orEmpty().mapNotNull { com.theatresync.core.NetworkPower.Device.decode(it) }

    private fun powerLabels() = powerDevices.map { "${it.kind.label} · ${it.host}" }.sorted()

    /**
     * Looks on the Wi-Fi for projectors and receivers that can be switched on and off (PJLink, Denon/Marantz,
     * Onkyo/Pioneer/Integra, Yamaha). Remembered, so On / Off work at once next time. At most every 10 min
     * unless [force].
     */
    fun findPowerDevices(force: Boolean = false) = guard("findPowerDevices") {
        if (_ui.value.powerSearching || (!force && SystemClock.elapsedRealtime() - powerFoundAtMs < 10 * 60_000 && powerFoundAtMs > 0)) return@guard
        val me = NetworkInfo.localIpv4(app) ?: return@guard
        val prefix = me.substringBeforeLast('.')
        _ui.update { it.copy(powerSearching = true, powerDevices = powerLabels()) }
        Thread({
            val pool = java.util.concurrent.Executors.newFixedThreadPool(48)
            val found = java.util.concurrent.ConcurrentLinkedQueue<com.theatresync.core.NetworkPower.Device>()
            try {
                val jobs = (1..254).map { "$prefix.$it" }.filter { it != me }.flatMap { host ->
                    com.theatresync.core.NetworkPower.Kind.entries.map { kind ->
                        pool.submit {
                            if (com.theatresync.core.NetworkPower.portOpen(host, kind.port)) {
                                com.theatresync.core.NetworkPower.probe(host, kind)?.let { found += it }
                            }
                        }
                    }
                }
                jobs.forEach { runCatching { it.get(10, java.util.concurrent.TimeUnit.SECONDS) } }
            } finally { pool.shutdownNow() }
            main.post {
                guard("power found") {
                    powerFoundAtMs = SystemClock.elapsedRealtime()
                    // Keep ones seen before (they may be in deep standby with the network off right now).
                    val all = (powerDevices + found).distinctBy { it.encode() }
                    prefs.edit { putStringSet("powerDevices", all.map { it.encode() }.toSet()) }
                    _ui.update { it.copy(powerSearching = false, powerDevices = powerLabels()) }
                }
            }
        }, "power-scan").apply { isDaemon = true }.start()
    }

    /**
     * Remote → On / Off. On: wakes the chain through the Chromecast (HDMI-CEC) and switches on every
     * projector / receiver found on the Wi-Fi. Off: puts those in standby (the Chromecast can't switch
     * anything off).
     */
    fun setRoomPower(tvId: String, on: Boolean) = guard("setRoomPower") {
        val devices = powerDevices
        if (on) wakeTv(tvId)
        if (devices.isEmpty()) {
            if (!on) say(R.string.msg_power_none)
            findPowerDevices(force = true)
            return@guard
        }
        Thread({
            val ok = devices.count { com.theatresync.core.NetworkPower.setPower(it, on) }
            main.post { guard("power result") { say(if (ok > 0) (if (on) R.string.msg_power_on else R.string.msg_power_off) else R.string.msg_power_failed) } }
        }, "power").apply { isDaemon = true }.start()
    }

    fun setScreensaver(on: Boolean) = guard("setScreensaver") {
        prefs.edit { putBoolean("screensaver", on) }
        _ui.update { it.copy(screensaver = on) }
        if (on) maybeStartScreensaver()
        else if (screensaverServer != null) { castSession?.remoteMediaClient?.stop(); stopScreensaver() }
    }

    private fun onTvDisconnected() {
        castSession = null
        // The live screensaver took the TV over (DashCast): the TV is still ours, keep it shown as connected.
        if (liveSaver != null) return
        stopScreensaver()
        CastIndicator.hide(app)
        if (_ui.value.phase != Phase.SETUP) teardown()
        _ui.update { it.copy(connectedTv = null, phase = Phase.SETUP) }
    }

    // ---------------------------------------------------------------- the movie

    /** What must happen before the connected TV can show the chosen movie at the chosen quality. */
    private fun currentPlan(): CastCompat.Plan {
        val ui = _ui.value
        return CastCompat.plan(movieMedia, ui.movieVerdict, ui.quality.shortSide)
    }

    private fun startMovieUnsafe() {
        val original = movie ?: return
        noLiveSaverUntil = SystemClock.elapsedRealtime() + 120_000 // preparing a movie: no live screensaver meanwhile
        if (castSession == null) { reconnectAfterSaver { startMovieUnsafe() }; return }
        // Start the movie service now, while the app is on screen: Android won't allow it later
        // from the background (e.g. when a conversion finishes after switching apps).
        HostService.start(app)
        val q = _ui.value.quality
        val plan = currentPlan()
        if (plan == CastCompat.Plan.NONE) return castMovie(original)
        if (plan == CastCompat.Plan.SOUND_ONLY && !_ui.value.roomSoundToo) {
            // Instant: the TV gets the picture only (index rewritten on the fly, nothing copied);
            // the sound plays in the headphones from the original file. Falls back to converting.
            _ui.update { it.copy(prepareProgress = 0, prepareEtaSec = null, prepareSoundOnly = false, message = null) }
            Thread({
                val pictureOnly = Mp4VideoOnly.of(original)
                main.post {
                    guard("cast picture only") {
                        _ui.update { it.copy(prepareProgress = null) }
                        if (pictureOnly != null) castMovie(original, tvSource = pictureOnly)
                        else { _ui.update { it.copy(roomSoundToo = true) }; startMovieUnsafe() }
                    }
                }
            }, "picture-only").start()
            return
        }
        converter.cachedFile(original.uri, q, plan)?.let { f ->
            return castMovie(ContentUriSource.from(app, Uri.fromFile(f))?.withTitle(original.title) ?: return say(R.string.msg_bad_file))
        }
        // Convert once on the phone, then cast. Progress + time left show on the Start button.
        val startedAt = SystemClock.elapsedRealtime()
        _ui.update { it.copy(prepareProgress = 0, prepareEtaSec = null, prepareSoundOnly = plan == CastCompat.Plan.SOUND_ONLY, message = null) }
        converter.start(original.uri, q, movieMedia, plan, object : MovieConverter.Listener {
            override fun onProgress(percent: Int) {
                val elapsed = (SystemClock.elapsedRealtime() - startedAt) / 1000
                val eta = if (percent in 3..99 && elapsed >= 5) elapsed * (100 - percent) / percent else null
                _ui.update { it.copy(prepareProgress = percent, prepareEtaSec = eta) }
            }
            override fun onDone(file: java.io.File) = guard("cast converted movie") {
                _ui.update { it.copy(prepareProgress = null, prepareEtaSec = null) }
                val src = ContentUriSource.from(app, Uri.fromFile(file))?.withTitle(original.title)
                if (src == null) say(R.string.msg_bad_file) else castMovie(src)
            }
            override fun onFailed(reason: String) {
                CrashReporter.handled(app, "convert movie ($q, $plan)", IllegalStateException(reason))
                if (server == null) HostService.stop(app)
                _ui.update { it.copy(prepareProgress = null, prepareEtaSec = null, message = app.getString(R.string.msg_convert_failed, reason)) }
            }
        })
    }

    // ------------------------------------------------------------- subtitles

    private var subtitleCues: List<Subtitles.Cue>? = null
    private val subtitleGenerator by lazy { SubtitleGenerator(app) }

    fun subtitlesSupported(): Boolean = subtitleGenerator.isSupported()

    /** A .srt / .vtt file the owner picked for the chosen movie. */
    fun loadSubtitles(uri: Uri) = guard("loadSubtitles") {
        Thread({
            val text = runCatching { app.contentResolver.openInputStream(uri)?.use { it.readBytes().decodeToString() } }.getOrNull()
            val cues = text?.let { Subtitles.parse(it) }.orEmpty()
            val name = runCatching { ContentUriSource.from(app, uri)?.title }.getOrNull() ?: app.getString(R.string.subtitles)
            main.post {
                if (cues.isEmpty()) say(R.string.msg_bad_subtitles)
                else { subtitleCues = cues; _ui.update { it.copy(subtitleName = name, subtitlesOn = true) }; applySubtitlesToTv() }
            }
        }, "subtitles-load").start()
    }

    /** Makes subtitles on the phone from the movie's speech ([spoken]), shown in [shownIn]. */
    fun generateSubtitles(spoken: String, shownIn: String, label: String) = guard("generateSubtitles") {
        val m = movie ?: return@guard
        subtitleGenerator.cachedFile(m.uri, spoken, shownIn)?.let { f ->
            subtitleCues = Subtitles.parse(f.readText())
            _ui.update { it.copy(subtitleName = label, subtitlesOn = true) }
            applySubtitlesToTv()
            return@guard
        }
        _ui.update { it.copy(subtitleProgress = 0, subtitleEtaSec = null, subtitleDownloading = false) }
        subtitleGenerator.start(m.uri, spoken, shownIn, object : SubtitleGenerator.Listener {
            override fun onDownloading(percent: Int) = _ui.update { it.copy(subtitleProgress = percent, subtitleEtaSec = null, subtitleDownloading = true) }
            override fun onProgress(percent: Int, etaSec: Long?) = _ui.update { it.copy(subtitleProgress = percent, subtitleEtaSec = etaSec, subtitleDownloading = false) }
            override fun onDone(srtFile: java.io.File) = guard("subtitles done") {
                subtitleCues = Subtitles.parse(srtFile.readText())
                _ui.update { it.copy(subtitleProgress = null, subtitleEtaSec = null, subtitleName = label, subtitlesOn = true) }
                applySubtitlesToTv()
            }
            override fun onFailed(reason: String) = _ui.update { it.copy(subtitleProgress = null, subtitleEtaSec = null, message = app.getString(R.string.msg_subtitles_failed, reason)) }
        })
    }

    fun cancelSubtitles() = guard("cancelSubtitles") {
        subtitleGenerator.cancel()
        _ui.update { it.copy(subtitleProgress = null, subtitleEtaSec = null) }
    }

    fun clearSubtitles() = guard("clearSubtitles") {
        subtitleCues = null
        server?.subtitlesVtt = null
        _ui.update { it.copy(subtitleName = null) }
        runCatching { castSession?.remoteMediaClient?.setActiveMediaTracks(longArrayOf()) }
    }

    /** CC on/off on the movie page: switches the TV's subtitle track. */
    fun setSubtitlesOn(on: Boolean) = guard("setSubtitlesOn") {
        _ui.update { it.copy(subtitlesOn = on) }
        runCatching { castSession?.remoteMediaClient?.setActiveMediaTracks(if (on && subtitleCues != null) longArrayOf(SUBTITLE_TRACK) else longArrayOf()) }
    }

    /** Subtitles chosen while a movie already plays: hand them to the server; they apply on the next start. */
    private fun applySubtitlesToTv() {
        server?.subtitlesVtt = subtitleCues?.let { Subtitles.toVtt(it) }
        if (server != null) say(R.string.msg_subtitles_next_start)
    }

    private fun subtitleTrack(ip: String, port: Int): com.google.android.gms.cast.MediaTrack? {
        if (subtitleCues == null) return null
        return com.google.android.gms.cast.MediaTrack.Builder(SUBTITLE_TRACK, com.google.android.gms.cast.MediaTrack.TYPE_TEXT)
            .setName(_ui.value.subtitleName ?: "Subtitles")
            .setSubtype(com.google.android.gms.cast.MediaTrack.SUBTYPE_SUBTITLES)
            .setContentId("http://$ip:$port/subs.vtt")
            .setContentType("text/vtt")
            .build()
    }

    /** The X on the chosen movie: forget it (and stop any preparation). */
    fun clearMovie() = guard("clearMovie") {
        converter.cancel()
        if (server == null) HostService.stop(app)
        movie = null
        movieMedia = null
        qualityChosenByUser = false
        prefs.edit { remove(KEY_MOVIE_URI) }
        _ui.update { it.copy(movieTitle = null, movieInfo = null, movieVerdict = null, prepareProgress = null, prepareEtaSec = null, quality = Quality.ORIGINAL, moviePlan = null) }
    }

    /** Where to start the next cast (restart with room sound keeps the spot). */
    private var pendingResumeMs = 0L

    /** Address the TV plays the movie from, and the intro's (when the signature intro is on). */
    private var movieUrl: String? = null
    private var introUrl: String? = null
    /** True once the TV has moved from the intro to the movie itself. */
    private var movieOnScreen = false
    /** Waiting for the TV to have enough of the movie before pressing play (see [StartGate]). */
    private var smartStarting = false
    private var startGate: com.theatresync.core.StartGate? = null
    private var tvFile: MediaSource? = null

    /** Sends [m] to the TV and starts headphone sound. */
    private fun castMovie(m: ContentUriSource, tvSource: MediaSource = m) {
        val session = castSession ?: return
        stopScreensaver() // the movie replaces it on the TV
        val client = session.remoteMediaClient ?: return say(R.string.msg_tv_failed)
        // Give the TV the address on its own network (a phone can have several).
        val tvAddress = session.castDevice?.inetAddress
        val ip = NetworkInfo.localIpv4For(app, tvAddress) ?: return say(R.string.msg_no_wifi)

        val srv = MediaServer(
            senderId = deviceId,
            clockMs = { SystemClock.elapsedRealtime() },
            stateProvider = { snapshot },
            helloProvider = {
                Payload.Hello(Build.MODEL.take(64).ifBlank { "Android" }, Platform.ANDROID, Role.HOST, BuildConfig.VERSION_NAME, listOf(1))
            },
        )
        srv.media = tvSource
        srv.audioMedia = m // TapIn guests get the movie's sound; until the sound-only view is ready, the whole file
        srv.subtitlesVtt = subtitleCues?.let { Subtitles.toVtt(it) }
        val port = try { srv.start() } catch (_: Exception) { return say(R.string.msg_no_wifi) }
        server = srv
        // A guest joining, leaving or being changed shows on the host's screen at once.
        srv.guests.onChange = { if (server === srv) _ui.update { it.copy(guests = srv.guests.list()) } }
        // Sound-only view (a few % of the file): guests start and jump almost instantly. Built off the main thread.
        Thread({
            val a = Mp4AudioOnly.of(m) ?: return@Thread
            srv.offerAudio(a)
            if (!a.browserPlayable && server === srv) _ui.update { it.copy(guestSoundUnsupported = true) }
        }, "tapin-audio").apply { isDaemon = true }.start()

        player = HeadphonePlayer(app, m.uri, playerEvents).also { it.setPreferredOutput(preferredOutputId) }

        val url = "http://$ip:$port/media?t=${System.currentTimeMillis()}"
        lastDiagnostics = Diagnostics(url, ip, tvAddress?.hostAddress)
        startedAtMs = SystemClock.elapsedRealtime()
        tvEverPlayed = false
        lastBytes = 0L
        lastBytesAtMs = startedAtMs
        speedSamples.clear()
        bufferingStarts.clear()
        speedWarned = false
        playingSinceMs = 0L
        headphoneWarned = false
        val meta = MediaMetadata(MediaMetadata.MEDIA_TYPE_MOVIE).apply { putString(MediaMetadata.KEY_TITLE, m.title) }
        val subsTrack = subtitleTrack(ip, port)
        val info = MediaInfo.Builder(url)
            .setContentUrl(url)
            .setStreamType(MediaInfo.STREAM_TYPE_BUFFERED)
            .setContentType(tvSource.mimeType)
            .setMetadata(meta)
            .apply { subsTrack?.let { setMediaTracks(listOf(it)) } }
            .build()
        val activeTracks = if (subsTrack != null && _ui.value.subtitlesOn) longArrayOf(SUBTITLE_TRACK) else null
        movieUrl = url
        movieOnScreen = false
        // Smart start: the movie loads paused and plays by itself once the TV has enough of it.
        startGate = null
        smartStarting = true
        tvFile = tvSource
        val resumeAt = pendingResumeMs
        pendingResumeMs = 0L
        _ui.update { it.copy(tvSoundless = tvSource !== m) }
        introUrl = null
        val movieRequest = MediaLoadRequestData.Builder().setMediaInfo(info).setAutoplay(false).setCurrentTime(resumeAt)
            .apply { activeTracks?.let { setActiveTrackIds(it) } }.build()
        fun loadMovie() {
            if (server !== srv) return // stopped meanwhile
            client.load(movieRequest).setResultCallback { result -> if (!result.status.isSuccess) say(R.string.msg_tv_cant_play) }
        }
        if (_ui.value.signatureIntro && resumeAt == 0L) {
            // Signature intro first: the title card as a still picture (no player bar, "LIVE" or time, which
            // made the video versions look like an advert), for a few seconds. Then the movie.
            srv.intro = signatureCard()
            val introAt = "http://$ip:$port/intro"
            introUrl = introAt
            val introInfo = signatureCardInfo(introAt)
            client.load(MediaLoadRequestData.Builder().setMediaInfo(introInfo).setAutoplay(true).build()).setResultCallback { r ->
                if (r.status.isSuccess) main.postDelayed({ guard("movie after intro") { loadMovie() } }, INTRO_MS + 400)
                else {
                    // Tell us why (uploaded with the problem reports), and never hold up the film.
                    CrashReporter.handled(app, "signature intro (movie)", IllegalStateException("TV refused the intro: status ${r.status.statusCode} ${r.status.statusMessage.orEmpty()}"))
                    loadMovie()
                }
            }
        } else {
            loadMovie()
        }

        applyTvMute()
        announcer.announce("TheatreSync · ${m.title}".take(60), ip, port)
        // TapIn NFC shares the address only while the owner has the "Share by NFC" screen open.
        wifiLock = (app.getSystemService(Context.WIFI_SERVICE) as WifiManager)
            .createWifiLock(WifiManager.WIFI_MODE_FULL_LOW_LATENCY, "theatresync").apply { acquire() }
        CastIndicator.hide(app) // the movie's own notification takes over (same cast icon)
        HostService.start(app)
        interrupted = false
        _ui.update { it.copy(phase = Phase.STARTING, joinAddress = "$ip:$port", message = null, positionMs = 0) }
        main.removeCallbacks(tick)
        main.post(tick)
    }

    /**
     * While the movie is loaded but paused at the start: count how much of it the TV has fetched and
     * press play once that's enough (no stalls at the start). Returns true while still waiting.
     */
    private fun smartStartStep(client: com.google.android.gms.cast.framework.media.RemoteMediaClient, showing: String?): Boolean {
        val state = client.playerState
        if (showing == null) { player?.follow(0, shouldPlay = false); return true } // still loading
        if (showing != movieUrl || state == MediaStatus.PLAYER_STATE_IDLE) { endSmartStart(); return false } // something else, or it failed
        if (state == MediaStatus.PLAYER_STATE_PLAYING) { endSmartStart(); return false } // the TV (or the owner) already started it
        val srv = server ?: return false
        val durationMs = client.streamDuration
        val file = tvFile
        if (startGate == null) {
            if (durationMs <= 0 || file == null) { player?.follow(0, shouldPlay = false); return true }
            startGate = com.theatresync.core.StartGate(file.sizeBytes * 8.0 / (durationMs / 1000.0))
        }
        val s = startGate!!.update(SystemClock.elapsedRealtime(), srv.mediaBytesSent)
        player?.follow(client.approximateStreamPosition.coerceAtLeast(0), shouldPlay = false) // headphones ready at the same spot
        if (s.ready) {
            endSmartStart()
            client.play()
            return false
        }
        _ui.update { it.copy(phase = Phase.STARTING, tvBuffering = false, tvReadyPercent = s.percent, tvReadyEtaSec = s.etaSec) }
        return true
    }

    private fun endSmartStart() {
        smartStarting = false
        startGate = null
        startedAtMs = SystemClock.elapsedRealtime() // the "TV can't play it" check counts from the real start
        _ui.update { it.copy(tvReadyPercent = null, tvReadyEtaSec = null) }
    }

    private fun stopMovieUnsafe() {
        castSession?.remoteMediaClient?.stop()
        teardown()
        if (_ui.value.screensaver) {
            // Stay connected and show the screensaver until the next movie.
            main.postDelayed({ guard("screensaver") { maybeStartScreensaver() } }, 1_500)
        } else {
            // Close the media player on the Chromecast so it returns to "Ready to cast".
            castContext?.sessionManager?.endCurrentSession(true)
        }
        _ui.update { it.copy(phase = Phase.SETUP, joinAddress = null, guestSoundUnsupported = false, guests = emptyList(), friends = 0, driftMs = null) }
        publishNowCasting(rawNowCasting)
    }

    private fun teardown() {
        main.removeCallbacks(tick)
        castSession?.let { s -> if (runCatching { s.setMute(false) }.isSuccess) prefs.edit { putBoolean(KEY_WE_MUTED, false) } }
        player?.release()
        player = null
        server?.stop()
        server = null
        TapInService.url = null
        snapshot = null
        announcer.stop()
        wifiLock?.let { if (it.isHeld) it.release() }
        wifiLock = null
        HostService.stop(app)
    }

    /** From the notification: pause or resume the movie on the TV. */
    fun notificationPlayPause() = togglePause()

    private fun togglePauseUnsafe() {
        val c = castSession?.remoteMediaClient ?: return
        if (c.isPlaying) c.pause() else c.play()
    }

    /** Drag on the movie's progress bar: jump the TV there (the headphones follow). */
    fun seekTo(positionMs: Long) = guard("seekTo") {
        val c = castSession?.remoteMediaClient ?: return@guard
        c.seek(MediaSeekOptions.Builder().setPosition(positionMs.coerceAtLeast(0)).build())
    }

    private fun skipUnsafe(deltaMs: Long) {
        val c = castSession?.remoteMediaClient ?: return
        val duration = c.streamDuration
        val wanted = (c.approximateStreamPosition + deltaMs).coerceAtLeast(0)
        // Duration is 0 until the Chromecast reports it — don't clamp to 0 then.
        val pos = if (duration > 0) wanted.coerceAtMost(duration) else wanted
        c.seek(MediaSeekOptions.Builder().setPosition(pos).build())
    }

    fun setFx(settings: HeadphoneFx.Settings) = guard("setFx") {
        HeadphoneFx.save(app, settings)
        player?.applyFx(settings)
        _ui.update { it.copy(fx = settings) }
    }

    /** Headphone settings → Re-sync now: re-lock onto the TV from scratch (sync is otherwise automatic). */
    fun resetHeadphoneSync() = guard("resetHeadphoneSync") { player?.resetSync() }

    /** The sound check's "Start the sound again": reloads YouTube's phone player, or re-locks the movie sound. */
    fun restartHeadphoneSound() = guard("restartHeadphoneSound") {
        val tv = _ui.value.youTubeHeadphonesTv
        if (tv == null) { player?.resetSync(); return@guard }
        soundSinceMs = 0L
        _ui.update { it.copy(youTubeHeadphonesTv = null, youTubeHeadphonesProblem = null, soundCheck = SoundCheck.Verdict.STARTING) }
        main.postDelayed({ guard("restartHeadphoneSound") { setYouTubeHeadphones(tv, true) } }, 700)
    }

    // ------------------------------------------------------------- YouTube ad skipper

    private val adSkipper = AdSkipper(
        connect = { tvId ->
            val l = YouTubeLounge()
            val remembered = prefs.getString("ytScreen_$tvId", null)
            try {
                l to l.bind(l.loungeToken(remembered ?: youTubeScreenId(tvId)))
            } catch (e: Exception) {
                // YouTube revokes old TV codes from time to time: get a fresh one and remember it.
                if (remembered == null) throw e
                val fresh = youTubeScreenId(tvId)
                prefs.edit { putString("ytScreen_$tvId", fresh) }
                l to l.bind(l.loungeToken(fresh))
            }
        },
        // Pause / seek / next on the TV: fetch its exact position now, so headphones follow at once.
        onPlayerChange = { tvId -> main.post { tvWatchers.pollNow(tvId) } },
        // Mute adverts with the Chromecast's own volume: instant, and the volume level is left untouched.
        // Not while YouTube sound is in the headphones (the TV is meant to stay quiet then).
        setTvMuted = { tvId, muted ->
            if (isDial(tvId)) false
            else if (_ui.value.youTubeHeadphonesTv == tvId) true
            else {
                // Only if the TV is being watched right now (e.g. not after 10+ minutes in the background):
                // otherwise false, and YouTube's own mute is used, so adverts are always muted and unmuted.
                val done = java.util.concurrent.CountDownLatch(1)
                var ok = false
                main.post { try { ok = tvWatchers.setMuted(tvId, muted) != null } finally { done.countDown() } }
                done.await(2, java.util.concurrent.TimeUnit.SECONDS) && ok
            }
        },
        positionSec = { tvId -> rawNowCasting.firstOrNull { it.tvId == tvId }?.activity?.currentTimeSec },
        onAction = { _, what ->
            main.post {
                adStats = adStats.let { (ads, sponsors) -> if (what == AdSkipper.Action.SKIPPED_SPONSOR) ads to sponsors + 1 else ads + 1 to sponsors }
            }
        },
    )
    /** Ads handled and sponsor segments skipped this session (shown in Settings). */
    @Volatile var adStats = 0 to 0
        private set

    fun setAutoDivert(on: Boolean) = guard("setAutoDivert") {
        prefs.edit { putBoolean("autoDivert", on) }
        _ui.update { it.copy(autoDivert = on) }
    }

    /** Headphones this phone has used with TheatreSync before (by name): the "known" ones that switch automatically. */
    private fun knownHeadphones(): Set<String> = prefs.getStringSet("knownHeadphones", emptySet()).orEmpty()
    private fun rememberHeadphones(name: String) {
        val now = knownHeadphones()
        if (name !in now) prefs.edit { putStringSet("knownHeadphones", now + name) }
    }

    /**
     * Experimental (owner, 2026-12-02): known headphones connected while something plays through TheatreSync — the
     * sound moves into them by itself, like YouTube does on a phone. A movie from this phone: its sound moves to the
     * headphones (and stays in step). YouTube on a TV: "sound in headphones" switches on, and the TV only goes quiet
     * once the headphones are playing in step, so there's no gap.
     */
    private fun autoDivertTo(d: android.media.AudioDeviceInfo, name: String): Boolean {
        val ui = _ui.value
        if (!ui.autoDivert || name !in knownHeadphones()) return false
        if (player != null) {
            setPreferredOutput(d.id)
            if (!ui.headphonesHere) setHeadphonesHere(true)
            say(app.getString(R.string.now_on_device, name))
            return true
        }
        val yt = ui.nowCasting.firstOrNull { it.activity.kind == CastActivity.Kind.YOUTUBE && it.activity.contentId != null && it.activity.isPlaying && !it.tvId.startsWith(AWAY) }?.tvId
            ?: return false
        if (ui.youTubeHeadphonesTv == yt) return true
        setYouTubeHeadphones(yt, true)
        say(app.getString(R.string.auto_divert_youtube, name))
        return true
    }

    fun setRemoteCast(on: Boolean) = guard("setRemoteCast") {
        prefs.edit { putBoolean("remoteCast", on) }
        _ui.update { it.copy(remoteCast = on) }
        publishTvs()
    }

    fun setAdSkipper(on: Boolean) = guard("setAdSkipper") {
        prefs.edit { putBoolean("adSkipper", on) }
        _ui.update { it.copy(adSkipper = on) }
        publishNowCasting(rawNowCasting)
    }

    fun setMultiAudio(on: Boolean) = guard("setMultiAudio") {
        prefs.edit { putBoolean("multiAudio", on) }
        _ui.update { it.copy(multiAudio = on) }
    }

    fun setSignatureIntro(on: Boolean) = guard("setSignatureIntro") {
        prefs.edit { putBoolean("signatureIntro", on) }
        _ui.update { it.copy(signatureIntro = on) }
    }

    fun setRoomSoundToo(on: Boolean) = guard("setRoomSoundToo") { _ui.update { it.copy(roomSoundToo = on) } }

    /**
     * Connects the headphones to whatever is being cast, in step: YouTube on a TV gets "sound in headphones"
     * switched on; a movie from this phone gets its headphone sound switched on and re-locked. False if nothing
     * is playing that the headphones could join.
     */
    fun connectHeadphonesToCast(): Boolean {
        val ui = _ui.value
        if (server != null && ui.phase != Phase.SETUP) {
            if (!ui.headphonesHere) setHeadphonesHere(true)
            player?.resetSync()
            return true
        }
        val yt = ui.youTubeHeadphonesTv ?: ui.nowCasting.firstOrNull { it.activity.kind == CastActivity.Kind.YOUTUBE && it.activity.contentId != null && !it.tvId.startsWith(AWAY) }?.tvId
            ?: return false
        if (ui.youTubeHeadphonesTv == yt) restartHeadphoneSound() else setYouTubeHeadphones(yt, true)
        return true
    }

    /** What's playing through TheatreSync right now that the sound check should listen to (null: nothing). */
    fun liveSoundSource(): SoundTest.Source? {
        val ui = _ui.value
        return when {
            ui.youTubeHeadphonesTv != null -> SoundTest.Source.YOUTUBE
            server != null && ui.headphonesHere && ui.phase == Phase.PLAYING -> SoundTest.Source.MOVIE
            else -> null
        }
    }

    /** Headphones on/off for the movie: takes effect on this tap (not the next sync step). */
    fun setHeadphonesHere(on: Boolean) {
        _ui.update { it.copy(headphonesHere = on) }
        if (server != null) runCatching { step() }.onFailure { CrashReporter.handled(app, "headphones toggle", it as? Exception ?: Exception(it)) }
    }

    private fun setMuteTvUnsafe(on: Boolean) {
        _ui.update { it.copy(muteTv = on) }
        applyTvMute()
    }

    fun dismissMessage() = _ui.update { it.copy(message = null) }

    private fun applyTvMute() {
        val s = castSession ?: return
        val mute = _ui.value.muteTv && server != null // only while a movie is running
        // Many Chromecasts on an AV receiver have fixed (HDMI/CEC) device volume and ignore
        // device mute, so also mute the movie's own audio stream on the receiver.
        runCatching { s.remoteMediaClient?.setStreamMute(mute) }
        // Belt and braces: also turn the movie stream's own volume to zero (restore when unmuting).
        runCatching { s.remoteMediaClient?.setStreamVolume(if (mute) 0.0 else 1.0) }
        if (runCatching { s.setMute(mute) }.isSuccess) prefs.edit { putBoolean(KEY_WE_MUTED, mute) }
        muteRequestedAtMs = if (mute) SystemClock.elapsedRealtime() else 0L
        if (!mute) _ui.update { it.copy(tvMuteConfirmed = null) }
    }

    private var muteRequestedAtMs = 0L

    /** Did the TV actually go quiet? Checked from the Chromecast's own status. */
    private fun checkMute(client: com.google.android.gms.cast.framework.media.RemoteMediaClient) {
        if (muteRequestedAtMs == 0L || SystemClock.elapsedRealtime() - muteRequestedAtMs < 2_000) return
        val status = client.mediaStatus ?: return
        val session = castSession ?: return
        val quiet = status.isMute || status.streamVolume <= 0.01 || runCatching { session.isMute }.getOrDefault(false)
        if (_ui.value.tvMuteConfirmed != quiet) _ui.update { it.copy(tvMuteConfirmed = quiet) }
    }

    /** If the app was killed mid-movie, the TV may still be muted by us: undo that. */
    private fun restoreTvSoundIfWeMutedIt(session: CastSession) {
        if (server == null && prefs.getBoolean(KEY_WE_MUTED, false)) {
            if (runCatching { session.setMute(false) }.isSuccess) prefs.edit { putBoolean(KEY_WE_MUTED, false) }
        }
    }

    private val playerEvents = object : HeadphonePlayer.Events {
        override fun onShouldPause() {
            castSession?.remoteMediaClient?.pause()
            say(R.string.msg_paused_headphones)
        }

        override fun onInterrupted(interrupted: Boolean) {
            val c = castSession?.remoteMediaClient ?: return
            if (interrupted && c.isPlaying) {
                this@MovieSession.interrupted = true
                c.pause()
            } else if (!interrupted && this@MovieSession.interrupted) {
                this@MovieSession.interrupted = false
                c.play()
            }
        }

        override fun onError(message: String) {
            lastHeadphoneProblem = message
            CrashReporter.handled(app, "headphone player", IllegalStateException(message))
            _ui.update { it.copy(message = message) }
        }
    }

    private val tick = object : Runnable {
        override fun run() {
            try {
                step()
            } catch (e: Exception) {
                CrashReporter.handled(app, "sync loop", e)
            }
            main.postDelayed(this, TICK_MS)
        }
    }

    private fun step() {
        val client = castSession?.takeIf { it.isConnected }?.remoteMediaClient
        if (client == null) {
            // Wi-Fi blip / TV connection suspended: hold the headphone sound until the TV is back.
            player?.follow(0, shouldPlay = false)
            return
        }
        val now = SystemClock.elapsedRealtime()
        // Signature intro on screen: keep the headphones quiet and the movie at 0 until the film starts.
        val showing = client.mediaInfo?.contentId
        if (introUrl != null && !movieOnScreen) {
            if (showing != null && showing == movieUrl) movieOnScreen = true
            else {
                player?.follow(0, shouldPlay = false)
                _ui.update { it.copy(phase = Phase.STARTING, tvBuffering = false, positionMs = 0, introPlaying = showing == introUrl) }
                return
            }
        }
        if (_ui.value.introPlaying) _ui.update { it.copy(introPlaying = false) }
        if (smartStarting && smartStartStep(client, showing)) return
        val castPos = client.approximateStreamPosition.coerceAtLeast(0)
        val castState = client.playerState
        val playing = castState == MediaStatus.PLAYER_STATE_PLAYING
        val title = movie?.title

        snapshot = Payload.PlaybackState(
            state = when (castState) {
                MediaStatus.PLAYER_STATE_PLAYING -> Payload.PlaybackState.State.PLAYING
                MediaStatus.PLAYER_STATE_PAUSED -> Payload.PlaybackState.State.PAUSED
                MediaStatus.PLAYER_STATE_BUFFERING, MediaStatus.PLAYER_STATE_LOADING -> Payload.PlaybackState.State.BUFFERING
                else -> Payload.PlaybackState.State.STOPPED
            },
            mediaPositionMs = castPos,
            hostTimeMs = now,
            playbackRate = 1.0,
            mediaTitle = title?.take(256),
        )

        val ui = _ui.value
        val target = (castPos - ui.soundDelayMs).coerceAtLeast(0)
        player?.follow(target, shouldPlay = playing && ui.headphonesHere)

        val finished = castState == MediaStatus.PLAYER_STATE_IDLE && client.idleReason == MediaStatus.IDLE_REASON_FINISHED
        val failed = castState == MediaStatus.PLAYER_STATE_IDLE && client.idleReason == MediaStatus.IDLE_REASON_ERROR
        if (failed && ui.message == null) say(R.string.msg_tv_cant_play)

        checkMute(client)

        // Speed check: how fast is the movie reaching the TV, and does it keep stalling?
        val buffering = castState == MediaStatus.PLAYER_STATE_BUFFERING
        if (buffering && !wasBuffering && tvEverPlayed) bufferingStarts.addLast(now)
        wasBuffering = buffering
        while (bufferingStarts.isNotEmpty() && now - bufferingStarts.first() > 60_000) bufferingStarts.removeFirst()
        val srv = server
        if (srv != null && now - lastBytesAtMs >= 2_000) {
            val bytes = srv.totalBytesSent
            speedSamples.addLast((bytes - lastBytes) * 8.0 / ((now - lastBytesAtMs) / 1000.0) / 1_000_000)
            while (speedSamples.size > 10) speedSamples.removeFirst()
            streamMbps = speedSamples.average()
            lastBytes = bytes
            lastBytesAtMs = now
            val durationSec = client.streamDuration / 1000.0
            movie?.let { m -> if (durationSec > 0) videoMbps = m.sizeBytes * 8.0 / durationSec / 1_000_000 }
        }
        val need = videoMbps
        val got = streamMbps
        if (!speedWarned && bufferingStarts.size >= 3 && need != null && got != null && ui.message == null) {
            speedWarned = true
            lastSpeedProblem = "TV stalled ${bufferingStarts.size}x in 60 s; video needs %.1f Mbit/s, TV got %.1f Mbit/s".format(need, got)
            CrashReporter.handled(app, "streaming too slow", IllegalStateException(lastSpeedProblem))
            _ui.update { it.copy(message = app.getString(R.string.msg_wifi_too_slow, need, got)) }
        }

        // Watchdog: the TV says nothing when it can't reach the phone; it just waits.
        if (playing && !tvEverPlayed) applyTvMute() // stream mute needs loaded media
        if (playing) tvEverPlayed = true

        // Headphone watchdog: the TV is playing but no sound in the headphones.
        if (playing && ui.headphonesHere) {
            if (playingSinceMs == 0L) playingSinceMs = SystemClock.elapsedRealtime()
            val p = player
            val silent = p == null || !p.exo.isPlaying
            if (silent && SystemClock.elapsedRealtime() - playingSinceMs > 8_000 && !headphoneWarned) {
                headphoneWarned = true
                val why = p?.lastError ?: "player state ${p?.exo?.playbackState}, suppression ${p?.exo?.playbackSuppressionReason}, seeks ${p?.seeks}, lead ${p?.startLeadMs} ms"
                lastHeadphoneProblem = why
                CrashReporter.handled(app, "headphone sound didn't start", IllegalStateException(why))
                say(R.string.msg_headphones_silent)
            }
        } else {
            playingSinceMs = 0L
        }
        val waitedMs = SystemClock.elapsedRealtime() - startedAtMs
        if (!tvEverPlayed && waitedMs > TV_START_TIMEOUT_MS && ui.message == null) {
            say(if ((server?.mediaRequests ?: 0) == 0) R.string.msg_tv_cant_reach else R.string.msg_tv_cant_play)
        }

        val phase = when {
            finished -> Phase.ENDED
            playing -> Phase.PLAYING
            castState == MediaStatus.PLAYER_STATE_PAUSED -> Phase.PAUSED
            else -> if (ui.phase == Phase.SETUP) Phase.STARTING else ui.phase
        }
        if (tickCount++ % 10 == 0) _ui.update { it.copy(headphoneName = currentHeadphones()) }
        _ui.update {
            it.copy(
                phase = phase,
                tvBuffering = buffering || castState == MediaStatus.PLAYER_STATE_LOADING,
                positionMs = castPos,
                durationMs = maxOf(0, client.streamDuration),
                friends = server?.activeListeners() ?: 0,
                guests = server?.guests?.list() ?: emptyList(),
                driftMs = player?.lastDriftMs,
            )
        }
    }

    private fun currentHeadphones(): String? {
        val am = app.getSystemService(AudioManager::class.java) ?: return null
        val hp = am.getDevices(AudioManager.GET_DEVICES_OUTPUTS).firstOrNull { it.isSink && AudioOutputs.isHeadphones(it.type) } ?: return null
        return headphoneName(hp)
    }

    /** Host controls for a TapIn guest; they reach the guest's phone within a second. */
    fun setGuestSound(id: String, on: Boolean) { server?.guests?.setMuted(id, !on) }
    fun setGuestVolume(id: String, volume: Int) { server?.guests?.setVolume(id, volume) }
    fun removeGuest(id: String) { server?.guests?.remove(id) }

    private fun say(res: Int) = _ui.update { it.copy(message = app.getString(res)) }
    private fun say(text: String) = _ui.update { it.copy(message = text) }
    /** Something is playing through TheatreSync, so it must keep running in the background whatever the idle limit. */
    fun busyInBackground(): Boolean =
        server != null || playAlong.running || _ui.value.youTubeHeadphonesTv != null || _ui.value.guests.isNotEmpty() || _ui.value.phase != Phase.SETUP

    /** Links a smart TV's YouTube by the code it shows (YouTube → Settings → Link with TV code). */
    fun linkTvCode(tvName: String, code: String) = guard("linkTvCode") {
        _ui.update { it.copy(tvCodeStatus = TvCodeStatus.LINKING) }
        Thread({
            val r = runCatching { YouTubeLounge().screenIdForCode(code) }
            main.post {
                r.onSuccess { id ->
                    prefs.edit { putString("ytPaired_$tvName", id) }
                    rememberAway(tvName, id)
                    _ui.update { it.copy(tvCodeStatus = TvCodeStatus.LINKED, youTube = YouTubeState.IDLE) }
                }.onFailure { e ->
                    lastYouTubeError = "TV code: ${e.javaClass.simpleName}: ${e.message}"
                    _ui.update { it.copy(tvCodeStatus = TvCodeStatus.FAILED) }
                }
            }
        }, "tv-code").apply { isDaemon = true }.start()
    }

    enum class TvCodeStatus { LINKING, LINKED, FAILED }

    /** Why the last YouTube cast failed, in short (shown under the failure so a screenshot says it). */
    fun youTubeProblem(): String? = lastYouTubeError

    /** A plain message on the current page (from the screen layer). */
    fun notice(text: String) = say(text)

    // ---------------------------------------------------------------- crash safety
    //
    // Every action that talks to the TV, the network or a file provider goes through
    // guard(): an unexpected problem is recorded in the crash timeline, the user sees a
    // calm message, and the app keeps running instead of closing.

    fun chooseMovie(uri: Uri) = guard("chooseMovie") { chooseMovieUnsafe(uri) }
    fun startTvSearch() = guard("startTvSearch") { startTvSearchUnsafe() }
    fun stopTvSearch() = guard("stopTvSearch") { stopTvSearchUnsafe() }
    fun connectTv(id: String) = guard("connectTv") { connectTvUnsafe(id) }
    fun disconnectTv() = guard("disconnectTv") { disconnectTvUnsafe() }
    fun castPlayPause(tvId: String) = guard("castPlayPause") { castPlayPauseUnsafe(tvId) }

    /** Picture-in-picture play/pause: the movie if one runs, else whatever is on a TV. */
    fun pipPlayPause() = guard("pipPlayPause") {
        if (server != null) togglePauseUnsafe()
        else _ui.value.nowCasting.firstOrNull()?.let { castPlayPauseUnsafe(it.tvId) }
    }
    fun castStop(tvId: String) = guard("castStop") { castStopUnsafe(tvId) }
    fun startMovie() = guard("startMovie") { startMovieUnsafe() }
    fun stopMovie() = guard("stopMovie") { stopMovieUnsafe() }
    fun togglePause() = guard("togglePause") { togglePauseUnsafe() }
    fun skip(deltaMs: Long) = guard("skip") { skipUnsafe(deltaMs) }
    fun setMuteTv(on: Boolean) = guard("setMuteTv") { setMuteTvUnsafe(on) }

    /**
     * Audio → Room speakers (TV) checkbox. On: the TV plays the sound too (for a movie whose sound the
     * TV can't play, it restarts at the same spot with the sound converted). Off: the TV is silent.
     */
    fun setRoomSpeakers(on: Boolean) = guard("setRoomSpeakers") {
        prefs.edit { putBoolean("roomSpeakers", on) }
        _ui.update { it.copy(muteTv = !on, roomSoundToo = on) }
        if (on && server != null && _ui.value.tvSoundless) restartWithRoomSound() else applyTvMute()
    }

    /** Restart the running movie at the same spot, this time giving the TV sound as well. */
    private fun restartWithRoomSound() {
        pendingResumeMs = _ui.value.positionMs
        castSession?.remoteMediaClient?.stop()
        teardown()
        _ui.update { it.copy(phase = Phase.SETUP, joinAddress = null, tvSoundless = false, message = app.getString(R.string.msg_room_sound_restart)) }
        startMovieUnsafe()
    }

    /** Pull to refresh: look for TVs and smart TVs again right now. */
    fun refreshDevices() = guard("refreshDevices") {
        lastDialScanMs = 0L
        scanDial()
        if (castContext != null) {
            router.addCallback(selector, routerCallback, MediaRouter.CALLBACK_FLAG_PERFORM_ACTIVE_SCAN)
            refreshTvs()
            main.postDelayed({ guard("scan mode") { applyScanMode() } }, 10_000)
        }
    }

    fun castSkip(tvId: String, deltaSec: Double) = guard("castSkip") { castSkipUnsafe(tvId, deltaSec) }
    fun castSeekTo(tvId: String, seconds: Double) = guard("castSeekTo") { castSeekToUnsafe(tvId, seconds) }
    fun castVolume(tvId: String, level: Double) = guard("castVolume") {
        lastVolume[tvId] = level
        // Smart TVs: YouTube's own volume (0–100). Chromecasts: the Chromecast's volume.
        if (isDial(tvId)) youTubeRemote(tvId, "setVolume", mapOf("volume" to "${(level * 100).toInt()}")) else tvWatchers.setVolume(tvId, level)
    }
    /** Remote − / + : change the TV volume by [delta] (0..1 scale). */
    fun castVolumeStep(tvId: String, delta: Double) = guard("castVolumeStep") {
        val now = rawNowCasting.firstOrNull { it.tvId == tvId }?.activity?.volumeLevel ?: lastVolume[tvId] ?: 0.5
        val next = (now + delta).coerceIn(0.0, 1.0)
        castVolume(tvId, next)
    }
    private val lastVolume = HashMap<String, Double>()

    // ---------------------------------------------------------------- YouTube sound in the headphones

    private data class YtAnchor(val activity: CastActivity, val atMs: Long)
    private val ytAnchors = java.util.concurrent.ConcurrentHashMap<String, YtAnchor>() // also read by the TapIn server
    private val playAnchors = java.util.concurrent.ConcurrentHashMap<String, YtAnchor>()

    /** Where a TV is in what it's playing now (ms) and whether it plays, from its last status. */
    private fun tvPositionMs(tvId: String): Pair<Long, Boolean>? {
        val (a, at) = playAnchors[tvId] ?: return null
        val t = a.currentTimeSec ?: return null
        val playing = a.playerState == "PLAYING"
        return ((t * 1000).toLong() + if (playing) SystemClock.elapsedRealtime() - at else 0L) to playing
    }

    /** Play along (Netflix / Prime Video on [tvId], the same title in the app on this phone, in step). */
    val playAlong by lazy { PlayAlong(app).also { p -> p.onStatus = { st -> _ui.update { it.copy(playAlong = st, playAlongTv = if (st.on) it.playAlongTv else null) } } } }

    fun setPlayAlong(tvId: String, on: Boolean) = guard("setPlayAlong") {
        val appName = rawNowCasting.firstOrNull { it.tvId == tvId }?.activity?.appName
        val kind = PlayAlong.appFor(appName)
        if (!on || kind == null) { playAlong.stop(); _ui.update { it.copy(playAlongTv = null) }; return@guard }
        _ui.update { it.copy(playAlongTv = tvId) }
        playAlong.start(kind) { tvPositionMs(tvId) }
    }

    /** Remembers when each TV's YouTube status arrived, so its position can be followed between updates. */
    private fun noteYouTubePositions(list: List<TvWatchers.NowCasting>) {
        val now = SystemClock.elapsedRealtime()
        for (n in list) {
            val a = n.activity
            // Any app's position (Netflix, Prime Video…), for Play along.
            if (a.currentTimeSec != null && playAnchors[n.tvId]?.activity != a) playAnchors[n.tvId] = YtAnchor(a, now)
            if (a.kind != CastActivity.Kind.YOUTUBE || a.currentTimeSec == null) continue
            if (ytAnchors[n.tvId]?.activity != a) ytAnchors[n.tvId] = YtAnchor(a, now)
            a.contentId?.let { if (_ui.value.youTubeHeadphonesTv == n.tvId && _ui.value.youTubeHeadphonesVideo != it) _ui.update { u -> u.copy(youTubeHeadphonesVideo = it) } }
        }
        // YouTube closed on the TV: the headphones player stops too. Only when it has really gone: missing from the
        // TV's status for 45 s and YouTube itself hasn't reported the video in that time. A single late or partial
        // status used to switch the headphones off 10–20 s after turning them on (owner, 2026-11-29).
        val on = _ui.value.youTubeHeadphonesTv ?: run { ytMissingSinceMs = 0L; return }
        if (list.any { it.tvId == on && it.activity.kind == CastActivity.Kind.YOUTUBE }) { ytMissingSinceMs = 0L; return }
        if (ytMissingSinceMs == 0L) ytMissingSinceMs = now
        val heardFromYouTube = loungeAnchors[on]?.let { now - it.atMs < YT_GONE_MS } == true
        if (now - ytMissingSinceMs > YT_GONE_MS && !heardFromYouTube) { ytMissingSinceMs = 0L; stopHeadphonesWatch(); _ui.update { it.copy(youTubeHeadphonesTv = null, youTubeHeadphonesVideo = null) } }
    }

    /** Where the TV's YouTube video is right now (followed on from its last status). */
    fun youTubeTarget(tvId: String): YouTubeHeadphones.Target? {
        val now = SystemClock.elapsedRealtime()
        val fromCast = ytAnchors[tvId]?.let { (a, at) ->
            val id = a.contentId ?: return@let null
            val playing = a.playerState == "PLAYING"
            val pos = (a.currentTimeSec ?: return@let null) + if (playing) (now - at) / 1000.0 else 0.0
            YouTubeHeadphones.Target(id, pos, playing) to at
        }
        // YouTube's own report (asked for while headphones are on): works for any TV, including smart TVs.
        val fromYouTube = loungeAnchors[tvId]?.let { l -> YouTubeHeadphones.Target(l.videoId, l.posSec + if (l.playing) (now - l.atMs) / 1000.0 else 0.0, l.playing) to l.atMs }
        return listOfNotNull(fromCast, fromYouTube).maxByOrNull { it.second }?.first
    }

    // ------------------------------------------------------------- YouTube headphones: where the TV is

    private data class LoungeAnchor(val videoId: String, val posSec: Double, val playing: Boolean, val atMs: Long)
    private val loungeAnchors = java.util.concurrent.ConcurrentHashMap<String, LoungeAnchor>()
    @Volatile private var hpWatchTv: String? = null
    private var ytMissingSinceMs = 0L
    private val YT_GONE_MS = 45_000L

    /**
     * While YouTube sound is in the headphones: asks YouTube itself where the TV's video is (its own link to the
     * TV, separate from the remote's), right away and every 10 s, so the phone player starts at once and never
     * waits on the TV's Cast status (which some TVs never send, and Chromecasts send late).
     */
    private fun startHeadphonesWatch(tvId: String) {
        if (hpWatchTv == tvId) return
        hpWatchTv = tvId
        Thread({
            var link: Pair<YouTubeLounge, YouTubeLounge.Session>? = null
            var lastAsk = 0L
            var video: String? = null
            while (hpWatchTv == tvId) {
                try {
                    val (l, s) = link ?: YouTubeLounge().let { l -> l to l.bind(l.loungeToken(youTubeScreenId(tvId))) }.also { link = it }
                    val now = SystemClock.elapsedRealtime()
                    if (now - lastAsk > 10_000) { lastAsk = now; runCatching { l.command(s, "getNowPlaying") } }
                    val asked = SystemClock.elapsedRealtime()
                    val st = com.theatresync.core.LoungeState.parse(l.events(s, 4_000))
                    video = st?.videoId ?: video
                    val id = video
                    val pos = st?.positionSec ?: loungeAnchors[tvId]?.takeIf { it.videoId == id }?.let { a -> a.posSec + if (a.playing) (SystemClock.elapsedRealtime() - a.atMs) / 1000.0 else 0.0 }
                    if (st != null && id != null && pos != null) {
                        loungeAnchors[tvId] = LoungeAnchor(id, pos, st.play == com.theatresync.core.LoungeState.Play.PLAYING, SystemClock.elapsedRealtime())
                        noteHeadphonesVideo(tvId, id)
                    }
                    // Never a tight loop: if YouTube answered at once with nothing new, wait a moment.
                    if (st == null && SystemClock.elapsedRealtime() - asked < 500) Thread.sleep(500)
                } catch (_: InterruptedException) {
                    return@Thread
                } catch (e: Exception) {
                    link = null; lastAsk = 0L
                    runCatching { Thread.sleep(2_000) }
                }
            }
        }, "yt-headphones-watch").apply { isDaemon = true }.start()
    }

    private fun stopHeadphonesWatch() { hpWatchTv = null }

    /** Remembers which video the headphones player follows (from whichever report knows it first). */
    private fun noteHeadphonesVideo(tvId: String, videoId: String) = main.post {
        if (_ui.value.youTubeHeadphonesTv == tvId && _ui.value.youTubeHeadphonesVideo != videoId) _ui.update { it.copy(youTubeHeadphonesVideo = videoId) }
    }

    // ------------------------------------------------------------- TapIn for YouTube

    @Volatile private var ytTapInTv: String? = null
    private var ytTapInServer: MediaServer? = null

    /**
     * TapIn for YouTube on [tvId] (cast from any phone): guests open this page (QR / NFC) and hear the
     * TV's YouTube in their own headphones, kept in step by their browser. Starts a small server on first
     * use; null without Wi-Fi.
     */
    fun youTubeTapInUrl(tvId: String): String? {
        ytTapInTv = tvId
        val ip = NetworkInfo.localIpv4(app) ?: return null
        val srv = ytTapInServer ?: MediaServer(
            senderId = deviceId,
            clockMs = { SystemClock.elapsedRealtime() },
            stateProvider = { null },
            helloProvider = { Payload.Hello(Build.MODEL.take(64).ifBlank { "Android" }, Platform.ANDROID, Role.HOST, BuildConfig.VERSION_NAME, listOf(1)) },
        ).also { s ->
            s.youTube = { ytTapInTv?.let { id -> youTubeTarget(id)?.let { t -> com.theatresync.core.YouTubeTapIn.State(t.videoId, t.positionSec, t.playing) } } }
            runCatching { s.start() }.onFailure { return null }
            ytTapInServer = s
        }
        return "http://$ip:${srv.port}/yt"
    }

    /** Headphones on for YouTube: the TV goes quiet and the phone plays the same video's sound in step. */
    fun setYouTubeHeadphones(tvId: String, on: Boolean) = guard("setYouTubeHeadphones") {
        prefs.edit { putBoolean("ytHeadphones", on) } // remembered for the next YouTube cast
        // Smooth hand-over: the TV keeps its sound until the headphones are playing in step (first in-step report),
        // so there's never a silent gap while the phone player loads. Off: the TV's sound comes back at once.
        if (on) tvMutePending = tvId else { tvMutePending = null; castMute(tvId, false) }
        ytMissingSinceMs = 0L
        if (on) { startHeadphonesWatch(tvId); if (!isDial(tvId)) tvWatchers.pollNow(tvId) } else stopHeadphonesWatch()
        val known = if (on) youTubeTarget(tvId)?.videoId ?: rawNowCasting.firstOrNull { it.tvId == tvId }?.activity?.contentId ?: optimistic?.takeIf { it.tvId == tvId }?.activity?.contentId else null
        _ui.update { it.copy(youTubeHeadphonesTv = if (on) tvId else null, youTubeHeadphonesVideo = known, youTubeHeadphonesDriftMs = null, youTubeHeadphonesProblem = null) }
    }

    @Volatile private var tvMutePending: String? = null

    fun onYouTubeHeadphonesReport(r: YouTubeHeadphones.Report) = guard("ytHeadphonesReport") {
        val ui = _ui.value
        // Headphones now playing in step: now the TV goes quiet.
        tvMutePending?.takeIf { r.driftMs != null && r.problem == null && ui.youTubeHeadphonesTv == it }?.let { tv -> tvMutePending = null; castMute(tv, true) }
        // The phone player refused this video: give the TV its sound back.
        if (r.problem != null && ui.youTubeHeadphonesProblem == null) ui.youTubeHeadphonesTv?.let { castMute(it, false) }
        _ui.update { it.copy(youTubeHeadphonesDriftMs = r.driftMs ?: it.youTubeHeadphonesDriftMs, youTubeHeadphonesProblem = r.problem) }
    }

    fun castMute(tvId: String, muted: Boolean) = guard("castMute") {
        if (isDial(tvId)) youTubeRemote(tvId, "setVolume", mapOf("volume" to if (muted) "0" else "${((lastVolume[tvId] ?: 0.5) * 100).toInt()}"))
        else tvWatchers.setMuted(tvId, muted)
    }

    private inline fun guard(where: String, block: () -> Unit) {
        try {
            block()
        } catch (e: Exception) {
            CrashReporter.handled(app, where, e)
            _ui.update { it.copy(message = app.getString(R.string.msg_problem_handled)) }
        }
    }

    companion object {
        private const val TICK_MS = 200L
        private const val KEY_MOVIE_URI = "movieUri"
        private const val TV_START_TIMEOUT_MS = 20_000L
        /** How long the Signature title card stays on the TV before the movie / YouTube / mirroring. */
        private const val INTRO_MS = 4_500L
        /** The live card before YouTube / mirroring: about 1 s for the TV to open the page, then the 6.6 s card. */
        private const val LIVE_INTRO_MS = 7_600L
        private const val SUBTITLE_TRACK = 1L
        private const val KEY_WE_MUTED = "weMutedTv"
    }

    /** If Android closed the app in the background, bring back the movie the owner had chosen. */
    private fun restoreMovie() {
        val saved = prefs.getString(KEY_MOVIE_URI, null) ?: return
        val uri = saved.toUri()
        val stillAllowed = app.contentResolver.persistedUriPermissions.any { it.uri == uri && it.isReadPermission }
        if (!stillAllowed) return
        val source = try { ContentUriSource.from(app, uri) } catch (_: Exception) { null } ?: return
        movie = source
        _ui.update { it.copy(movieTitle = source.title) }
        inspectMovie(source)
    }

    // ---------------------------------------------------------------- quality & conversion

    private var movieMedia: CastCompat.Media? = null
    private var qualityChosenByUser = false
    private val converter by lazy { MovieConverter(app) }

    private fun inspectMovie(source: ContentUriSource) {
        Thread({
            val media = MovieInspector.inspect(app, source.uri, source.sizeBytes)
            main.post {
                if (movie?.uri != source.uri) return@post
                movieMedia = media
                refreshVerdict()
            }
        }, "inspect-movie").apply { isDaemon = true }.start()
    }

    /** Re-judge the movie against the connected TV and pick a sensible default quality. */
    private fun refreshVerdict() {
        val media = movieMedia ?: return
        val verdict = CastCompat.verdict(media, castSession?.castDevice?.modelName)
        // Default to the fastest choice the TV can show: the original picture whenever possible
        // (only the sound is fixed if needed); scale down only if the picture itself can't play.
        val default = when {
            CastCompat.Problem.RESOLUTION in verdict.problems -> Quality.P1080
            else -> Quality.ORIGINAL
        }
        _ui.update {
            it.copy(
                movieInfo = media.label.ifBlank { null },
                movieVerdict = verdict,
                quality = if (qualityChosenByUser) it.quality else default,
            )
        }
        _ui.update { it.copy(moviePlan = currentPlan()) }
    }

    fun setQuality(q: Quality) = guard("setQuality") {
        qualityChosenByUser = true
        _ui.update { it.copy(quality = q) }
        _ui.update { it.copy(moviePlan = currentPlan()) }
    }

    fun cancelPrepare() = guard("cancelPrepare") {
        converter.cancel()
        if (server == null) HostService.stop(app)
        _ui.update { it.copy(prepareProgress = null, prepareEtaSec = null) }
    }

    /** Which output TheatreSync's sound plays on (null = Android decides). */
    private var preferredOutputId: Int? = null

    fun setPreferredOutput(id: Int?) = guard("choose output") {
        preferredOutputId = id
        id?.let { wanted -> audioManager?.getDevices(android.media.AudioManager.GET_DEVICES_OUTPUTS)?.firstOrNull { it.id == wanted }?.takeIf(::isHeadphone)?.let { rememberHeadphones(headphoneName(it)) } }
        _ui.update { it.copy(preferredOutputId = id, newDevice = null) }
        player?.setPreferredOutput(id)
    }

    fun dismissNewDevice() = _ui.update { it.copy(newDevice = null) }

    fun setAutoSwitch(on: Boolean) = guard("setAutoSwitch") {
        prefs.edit { putBoolean("autoSwitch", on) }
        _ui.update { it.copy(autoSwitch = on) }
    }

    // ------------------------------------------------------------- headphones coming and going

    private val audioManager = app.getSystemService(android.media.AudioManager::class.java)
    private var deviceWatchStartedAt = 0L

    // The BLE types are plain int constants: on older Android they simply never match.
    @android.annotation.SuppressLint("InlinedApi")
    private fun isHeadphone(d: android.media.AudioDeviceInfo) = d.isSink && AudioOutputs.isHeadphones(d.type)

    /**
     * A name people recognise. Wired headphones and USB-C earphones are often reported under the phone's own model
     * name (e.g. "motorola edge 40") or none: those show as "Wired headphones".
     */
    private fun headphoneName(d: android.media.AudioDeviceInfo): String {
        val raw = d.productName?.toString()?.trim().orEmpty()
        return when {
            AudioOutputs.isWired(d.type) && (raw.isBlank() || raw.equals(Build.MODEL, true) || raw.equals(Build.DEVICE, true)) -> app.getString(R.string.wired_headphones)
            raw.isBlank() -> app.getString(R.string.headphones)
            else -> raw
        }
    }

    private val deviceCallback = object : android.media.AudioDeviceCallback() {
        override fun onAudioDevicesAdded(added: Array<out android.media.AudioDeviceInfo>) = guard("headphones added") {
            _ui.update { it.copy(audioDevicesVersion = it.audioDevicesVersion + 1) }
            // The first callback lists devices that were already there: not "new".
            if (SystemClock.elapsedRealtime() - deviceWatchStartedAt < 1_500) return@guard
            val d = added.firstOrNull(::isHeadphone) ?: return@guard
            val name = headphoneName(d)
            val diverted = autoDivertTo(d, name)
            rememberHeadphones(name) // known from now on
            when {
                diverted -> Unit
                player == null -> Unit // nothing of ours playing: Android routes new headphones itself
                _ui.value.autoSwitch -> { setPreferredOutput(d.id); say(app.getString(R.string.now_on_device, name)) }
                else -> _ui.update { it.copy(newDevice = NewDevice(d.id, name)) }
            }
        }

        override fun onAudioDevicesRemoved(removed: Array<out android.media.AudioDeviceInfo>) = guard("headphones removed") {
            _ui.update { it.copy(audioDevicesVersion = it.audioDevicesVersion + 1) }
            if (removed.any { it.id == preferredOutputId }) setPreferredOutput(null) // follow Android to what's left
            if (removed.any { it.id == _ui.value.newDevice?.id }) dismissNewDevice()
        }
    }

    // IMPORTANT: this init block must stay LAST in the class. Kotlin runs property
    // initialisers and init blocks top to bottom, so anything it touches (routerCallback,
    // tick, playerEvents, …) must already be declared above. Having it earlier caused a
    // crash on start-up whenever a Chromecast was already connected (e.g. after Android
    // restarted the app while the file picker was open).
    init {
        main.post { guard("restore movie") { restoreMovie() } }
        _ui.update { it.copy(autoSwitch = prefs.getBoolean("autoSwitch", false), signatureIntro = prefs.getBoolean("signatureIntro", true), screensaver = prefs.getBoolean("screensaver", true), multiAudio = prefs.getBoolean("multiAudio", false), adSkipper = prefs.getBoolean("adSkipper", true), remoteCast = prefs.getBoolean("remoteCast", true), autoDivert = prefs.getBoolean("autoDivert", false)) }
        prefs.getBoolean("roomSpeakers", false).let { on -> _ui.update { it.copy(muteTv = !on, roomSoundToo = on) } }
        deviceWatchStartedAt = SystemClock.elapsedRealtime()
        runCatching { audioManager?.registerAudioDeviceCallback(deviceCallback, main) }
        if (castContext == null) {
            _ui.update { it.copy(castAvailable = false, message = app.getString(R.string.msg_no_cast)) }
        } else {
            castContext.sessionManager.addSessionManagerListener(sessionListener(), CastSession::class.java)
            // Defer: let construction finish before reacting to an already-running session.
            main.post { guard("resume tv") { castContext.sessionManager.currentCastSession?.let { onTvConnected(it) } } }
        }
    }
}
