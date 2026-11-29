package com.theatresync.app

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import kotlin.math.PI
import kotlin.math.sin

/**
 * Headphone sound check. While something is playing through TheatreSync (a movie from this phone, or YouTube
 * sound in headphones) it checks that real stream, live: is it making sound right now, and which device is
 * Android sending it to (owner, 2026-11-29: "a real-time check of the end process"). With nothing playing it
 * plays a short beep through the same kind of output the movie sound uses (media usage, movie content type,
 * the chosen output) and reports where Android routed it.
 */
object SoundTest {
    /** What was checked: the movie's own sound, YouTube's sound, or a test beep (nothing playing). */
    enum class Source { MOVIE, YOUTUBE, BEEP }

    data class Result(
        val deviceName: String?,
        val deviceType: Int?,
        val route: String,
        val error: String? = null,
        val source: Source = Source.BEEP,
        /** Live checks: was the stream actually making sound? (null for the beep, which always plays) */
        val soundPlaying: Boolean? = null,
    ) {
        val isHeadphones: Boolean
            @android.annotation.SuppressLint("InlinedApi") // newer TYPE_* ints simply never match on old phones
            get() = deviceType in setOf(
                AudioDeviceInfo.TYPE_BLUETOOTH_A2DP, AudioDeviceInfo.TYPE_BLE_HEADSET, AudioDeviceInfo.TYPE_BLE_SPEAKER,
                AudioDeviceInfo.TYPE_WIRED_HEADPHONES, AudioDeviceInfo.TYPE_WIRED_HEADSET, AudioDeviceInfo.TYPE_USB_HEADSET,
            )
    }

    /**
     * The live check of what's playing now ([source]): watches TheatreSync's own players for up to 3 s (blocking,
     * call from a background thread) and reports whether sound is coming out and the device it goes to.
     */
    @android.annotation.SuppressLint("InlinedApi")
    fun live(context: Context, source: Source): Result {
        val am = context.getSystemService(AudioManager::class.java)
        val headphoneTypes = setOf(
            AudioDeviceInfo.TYPE_BLUETOOTH_A2DP, AudioDeviceInfo.TYPE_BLE_HEADSET, AudioDeviceInfo.TYPE_BLE_SPEAKER,
            AudioDeviceInfo.TYPE_WIRED_HEADPHONES, AudioDeviceInfo.TYPE_WIRED_HEADSET, AudioDeviceInfo.TYPE_USB_HEADSET,
        )
        var playing = false
        var device: AudioDeviceInfo? = null
        val until = System.currentTimeMillis() + 3_000
        try {
            while (System.currentTimeMillis() < until) {
                playing = playing || am.isMusicActive
                // Where this app's own players are going (Android 13+ says per player).
                if (android.os.Build.VERSION.SDK_INT >= 33) {
                    val devices = am.activePlaybackConfigurations.mapNotNull { it.audioDeviceInfo }
                    device = devices.firstOrNull { it.type in headphoneTypes } ?: devices.firstOrNull() ?: device
                }
                if (playing && device != null) break
                Thread.sleep(250)
            }
            // Older Android doesn't say per player: media goes to connected headphones if there are any.
            if (device == null) device = am.getDevices(AudioManager.GET_DEVICES_OUTPUTS).firstOrNull { it.type in headphoneTypes }
                ?: am.getDevices(AudioManager.GET_DEVICES_OUTPUTS).firstOrNull { it.type == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER }
        } catch (e: Exception) {
            return Result(null, null, "ERROR", "${e.javaClass.simpleName}: ${e.message}", source, null)
        }
        return Result(
            device?.productName?.toString()?.takeIf { it.isNotBlank() },
            device?.type,
            device?.let { AudioOutputs.routeFor(it.type).name } ?: "UNKNOWN",
            source = source,
            soundPlaying = playing,
        )
    }

    /** Blocking (about 2 seconds): call from a background thread. */
    @android.annotation.SuppressLint("InlinedApi")
    fun run(context: Context, preferredOutputId: Int?): Result {
        val rate = 48_000
        val seconds = 1.5
        val frames = (rate * seconds).toInt()
        val pcm = ShortArray(frames * 2)
        for (i in 0 until frames) {
            // Two gentle beeps with a short gap, fading in/out to avoid clicks.
            val t = i.toDouble() / rate
            val inBeep = (t % 0.75) < 0.5
            val env = if (inBeep) minOf(1.0, (t % 0.75) * 40, (0.5 - (t % 0.75)) * 40) else 0.0
            val v = (sin(2 * PI * 880 * t) * 6000 * env).toInt().toShort()
            pcm[i * 2] = v
            pcm[i * 2 + 1] = v
        }
        var track: AudioTrack? = null
        return try {
            track = AudioTrack.Builder()
                .setAudioAttributes(
                    AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_MOVIE).build(),
                )
                .setAudioFormat(
                    AudioFormat.Builder().setEncoding(AudioFormat.ENCODING_PCM_16BIT).setSampleRate(rate)
                        .setChannelMask(AudioFormat.CHANNEL_OUT_STEREO).build(),
                )
                .setTransferMode(AudioTrack.MODE_STATIC)
                .setBufferSizeInBytes(pcm.size * 2)
                .build()
            track.write(pcm, 0, pcm.size)
            preferredOutputId?.let { id ->
                context.getSystemService(AudioManager::class.java)
                    .getDevices(AudioManager.GET_DEVICES_OUTPUTS).firstOrNull { it.id == id }
                    ?.let { track.setPreferredDevice(it) }
            }
            track.play()
            Thread.sleep(400)
            val routed = track.routedDevice
            Thread.sleep((seconds * 1000).toLong() - 300)
            Result(
                routed?.productName?.toString()?.takeIf { it.isNotBlank() },
                routed?.type,
                routed?.let { AudioOutputs.routeFor(it.type).name } ?: "UNKNOWN",
            )
        } catch (e: Exception) {
            Result(null, null, "ERROR", "${e.javaClass.simpleName}: ${e.message}")
        } finally {
            runCatching { track?.stop() }
            runCatching { track?.release() }
        }
    }
}
