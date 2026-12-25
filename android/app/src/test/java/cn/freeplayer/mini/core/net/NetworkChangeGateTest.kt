package cn.freeplayer.mini.core.net

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class NetworkChangeGateTest {
    @Test
    fun reportsOnlyRealDefaultNetworkTransitions() {
        val gate = NetworkChangeGate("1:wifi")
        assertFalse(gate.update("1:wifi"))
        assertTrue(gate.update("2:cell"))
        assertFalse(gate.update("2:cell"))
        assertTrue(gate.update(""))
        assertTrue(gate.update("3:wifi"))
        assertTrue(gate.update("2:cell"))
    }

    @Test
    fun initialEmptyKeyDoesNotFireBeforeFirstNetwork() {
        val gate = NetworkChangeGate("")
        assertFalse(gate.update(""))
        assertTrue(gate.update("7:wifi"))
        assertFalse(gate.update("7:wifi"))
    }
}
