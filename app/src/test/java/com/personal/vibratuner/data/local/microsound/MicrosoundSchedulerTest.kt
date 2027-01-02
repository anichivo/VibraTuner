package com.personal.vibratuner.data.local.microsound

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class MicrosoundSchedulerTest {
    @Test
    fun sameRequestCodeDoesNotMeanSameAlarm() {
        with(MicrosoundScheduler) {
            assertEquals(4001, requestCode(1))
            assertEquals(requestCode(1), requestCode(5001))
            assertNotEquals(identifier(1), identifier(5001))
            assertTrue(requestCode(Long.MAX_VALUE) in 4000..8999)
            assertNotEquals(identifier(Long.MAX_VALUE), identifier(Long.MAX_VALUE - 5000))
        }
    }
}
