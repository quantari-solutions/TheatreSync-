package com.theatresync.app

import org.junit.Assert.assertEquals
import org.junit.Test

class BytesSourceTest {
    @Test fun servesWholeFileAndFromAnOffset() {
        val s = BytesSource("hello world".toByteArray(), "t", "text/plain")
        assertEquals(11L, s.sizeBytes)
        assertEquals("hello world", s.open(0).readBytes().decodeToString())
        assertEquals("world", s.open(6).readBytes().decodeToString())
        assertEquals("", s.open(11).readBytes().decodeToString())
    }
}
