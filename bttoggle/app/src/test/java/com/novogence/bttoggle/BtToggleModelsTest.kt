package com.novogence.bttoggle

import com.novogence.bttoggle.bluetooth.ConnectionState
import com.novogence.bttoggle.bluetooth.DeviceCategory
import com.novogence.bttoggle.bluetooth.PairedDeviceInfo
import com.novogence.bttoggle.bluetooth.SavedDevice
import com.novogence.bttoggle.ui.BtToggleUiState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BtToggleModelsTest {

    @Test
    fun defaultUiState_isDisconnectedWithNoSavedDevice() {
        val state = BtToggleUiState()

        assertTrue(state.isBluetoothSupported)
        assertFalse(state.isBluetoothEnabled)
        assertFalse(state.hasPermission)
        assertNull(state.savedDevice)
        assertEquals(ConnectionState.DISCONNECTED, state.connectionState)
        assertTrue(state.pairedDevices.isEmpty())
        assertNull(state.statusMessage)
        assertFalse(state.needsSystemBluetoothSettings)
    }

    @Test
    fun savedDevice_holdsNameAndMacAddress() {
        val device = SavedDevice(name = "Living Room Speaker", address = "AA:BB:CC:DD:EE:FF")

        assertEquals("Living Room Speaker", device.name)
        assertEquals("AA:BB:CC:DD:EE:FF", device.address)
    }

    @Test
    fun pairedDeviceInfo_tracksCategoryAndConnectionState() {
        val speaker = PairedDeviceInfo(
            name = "JBL Flip",
            address = "11:22:33:44:55:66",
            category = DeviceCategory.AUDIO,
            isConnected = true
        )

        assertEquals(DeviceCategory.AUDIO, speaker.category)
        assertTrue(speaker.isConnected)
    }
}
