package com.theatresync.app

import android.annotation.SuppressLint
import android.media.AudioDeviceInfo
import com.theatresync.core.OutputRoute

/** Maps Android audio device types onto protocol [OutputRoute]s. Pure function so it is unit-testable. */
object AudioOutputs {
    // Comparing against newer TYPE_* ints is safe on old APIs: they simply never match.
    @SuppressLint("InlinedApi")
    fun routeFor(deviceType: Int): OutputRoute = when (deviceType) {
        AudioDeviceInfo.TYPE_BLUETOOTH_A2DP -> OutputRoute.BLUETOOTH_A2DP
        AudioDeviceInfo.TYPE_BLE_HEADSET, AudioDeviceInfo.TYPE_BLE_SPEAKER,
        AudioDeviceInfo.TYPE_BLE_BROADCAST -> OutputRoute.BLUETOOTH_LE_AUDIO
        in WIRED_TYPES -> OutputRoute.WIRED
        AudioDeviceInfo.TYPE_BUILTIN_SPEAKER, AudioDeviceInfo.TYPE_BUILTIN_EARPIECE -> OutputRoute.SPEAKER
        else -> OutputRoute.UNKNOWN
    }

    /**
     * Wired listening devices: headphones/earphones in a 3.5 mm jack (with or without a microphone, or detected as a
     * plain line out), USB-C earphones, and USB-C or USB audio adapters/DACs (many report as a general USB device).
     */
    @SuppressLint("InlinedApi")
    val WIRED_TYPES = setOf(
        AudioDeviceInfo.TYPE_WIRED_HEADSET, AudioDeviceInfo.TYPE_WIRED_HEADPHONES, AudioDeviceInfo.TYPE_LINE_ANALOG,
        AudioDeviceInfo.TYPE_USB_HEADSET, AudioDeviceInfo.TYPE_USB_DEVICE, AudioDeviceInfo.TYPE_USB_ACCESSORY,
    )

    @SuppressLint("InlinedApi")
    val BLUETOOTH_TYPES = setOf(AudioDeviceInfo.TYPE_BLUETOOTH_A2DP, AudioDeviceInfo.TYPE_BLE_HEADSET, AudioDeviceInfo.TYPE_BLE_SPEAKER)

    /** Headphones of any kind, Bluetooth or wired (the one definition used everywhere in the app). */
    fun isHeadphones(deviceType: Int?): Boolean = deviceType != null && (deviceType in BLUETOOTH_TYPES || deviceType in WIRED_TYPES)
    fun isWired(deviceType: Int?): Boolean = deviceType != null && deviceType in WIRED_TYPES
}
