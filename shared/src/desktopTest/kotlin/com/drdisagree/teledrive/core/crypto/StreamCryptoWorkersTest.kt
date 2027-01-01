package com.drdisagree.teledrive.core.crypto

import org.junit.Assert.assertEquals
import org.junit.Test

class StreamCryptoWorkersTest {

    @Test
    fun `parallel crypto pool sized for eight workers`() {
        assertEquals(8, StreamCrypto.MAX_PARALLEL_WORKERS)
    }
}
