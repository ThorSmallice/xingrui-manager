package com.xingrui.manager.ui

import androidx.lifecycle.SavedStateHandle
import com.xingrui.manager.WifiTransfer
import org.junit.Assert.*
import org.junit.Test

class TransferPickerStateTest {
    private fun recreate(handle: SavedStateHandle): TransferPickerState = TransferPickerState(
        SavedStateHandle(handle.keys().associateWith { key -> handle.get<ArrayList<String>>(key) }),
    )

    @Test fun nativePickerRestorationKeepsItsDestinationAndCanOnlyBeConsumedOnce() {
        val handle = SavedStateHandle()
        val original = TransferPickerState(handle)
        val native = TransferDestination.NativePeer("Phone", "192.168.43.2", 8899)
        original.select(native.peer())
        assertTrue(original.begin())

        val restored = recreate(handle)
        assertEquals(native, restored.selected)
        assertEquals(native, restored.consume())
        assertNull(restored.consume())
    }

    @Test fun anExplicitWebShareSurvivesRestoration() {
        val handle = SavedStateHandle()
        val original = TransferPickerState(handle)
        original.select(null)
        assertTrue(original.begin())

        assertEquals(TransferDestination.WebShare, recreate(handle).consume())
    }

    @Test fun pickerSnapshotDoesNotFollowLaterUiSelection() {
        val state = TransferPickerState(SavedStateHandle())
        state.select(WifiTransfer.Peer("Phone", "192.168.43.2", 8899))
        assertTrue(state.begin())
        state.select(null)

        assertTrue(state.consume() is TransferDestination.NativePeer)
    }

    @Test fun missingOrIncompleteStateCannotBecomeWebSharing() {
        val empty = TransferPickerState(SavedStateHandle())
        assertFalse(empty.begin())
        assertNull(empty.consume())
        assertNull(TransferDestination.restore(null))
        assertNull(TransferDestination.restore(listOf("peer", "Phone", "192.168.43.2")))
        assertNull(TransferDestination.restore(listOf("peer", "Phone", "", "8899")))
        assertNull(TransferDestination.restore(listOf("peer", "Phone", "192.168.43.2", "0")))
        assertNull(TransferDestination.restore(listOf("peer", "Phone", "192.168.43.2", "65536")))
        assertNull(TransferDestination.restore(listOf("web", "unexpected")))
    }

    @Test fun canceledPickerCannotReuseThePreviousDestination() {
        val state = TransferPickerState(SavedStateHandle())
        state.select(WifiTransfer.Peer("Phone", "192.168.43.2", 8899))
        assertTrue(state.begin())
        state.cancel()

        assertNull(state.consume())
    }
}
