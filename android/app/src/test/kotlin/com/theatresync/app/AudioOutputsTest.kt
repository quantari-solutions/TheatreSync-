package com.theatresync.app

import android.media.AudioDeviceInfo
import com.theatresync.core.OutputRoute
import org.junit.Assert.assertEquals
import org.junit.Test

class AudioOutputsTest {
    @Test fun a2dpIsBluetooth() = assertEquals(OutputRoute.BLUETOOTH_A2DP, AudioOutputs.routeFor(AudioDeviceInfo.TYPE_BLUETOOTH_A2DP))
    @Test fun speaker() = assertEquals(OutputRoute.SPEAKER, AudioOutputs.routeFor(AudioDeviceInfo.TYPE_BUILTIN_SPEAKER))
    @Test fun usbIsWired() = assertEquals(OutputRoute.WIRED, AudioOutputs.routeFor(AudioDeviceInfo.TYPE_USB_HEADSET))
    @Test fun unknownFallsBack() = assertEquals(OutputRoute.UNKNOWN, AudioOutputs.routeFor(-12345))
    @Test fun jackHeadphonesAndUsbCAdaptersAreWiredHeadphones() {
        for (t in listOf(AudioDeviceInfo.TYPE_WIRED_HEADPHONES, AudioDeviceInfo.TYPE_WIRED_HEADSET, AudioDeviceInfo.TYPE_LINE_ANALOG,
            AudioDeviceInfo.TYPE_USB_HEADSET, AudioDeviceInfo.TYPE_USB_DEVICE, AudioDeviceInfo.TYPE_USB_ACCESSORY)) {
            assertEquals(OutputRoute.WIRED, AudioOutputs.routeFor(t))
            org.junit.Assert.assertTrue(AudioOutputs.isHeadphones(t))
            org.junit.Assert.assertTrue(AudioOutputs.isWired(t))
        }
    }
    @Test fun bluetoothIsHeadphonesButNotWired() {
        org.junit.Assert.assertTrue(AudioOutputs.isHeadphones(AudioDeviceInfo.TYPE_BLUETOOTH_A2DP))
        org.junit.Assert.assertFalse(AudioOutputs.isWired(AudioDeviceInfo.TYPE_BLUETOOTH_A2DP))
    }
    @Test fun speakerAndHdmiAreNotHeadphones() {
        org.junit.Assert.assertFalse(AudioOutputs.isHeadphones(AudioDeviceInfo.TYPE_BUILTIN_SPEAKER))
        org.junit.Assert.assertFalse(AudioOutputs.isHeadphones(AudioDeviceInfo.TYPE_HDMI))
        org.junit.Assert.assertFalse(AudioOutputs.isHeadphones(null))
    }
}
