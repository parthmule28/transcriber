package com.parthmule.transcriber.audio

import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MicrophoneReaderTest {
    @Test
    fun negativeRead_endsCaptureAndKeepsEarlierSamples() = runTest {
        for (errorCode in listOf(-1, -2, -3, -6)) {
            val reads = ArrayDeque(listOf(1_600, 0, 1_600, errorCode))
            val captured = mutableListOf<Int>()

            val ok = readMicrophone(
                keepGoing = { reads.isNotEmpty() },
                read = reads::removeFirst,
                onSamples = { captured += it },
            )

            assertFalse("code $errorCode", ok)
            assertEquals(listOf(1_600, 1_600), captured)
        }
    }

    @Test
    fun stopping_isNotAFailure() = runTest {
        var remaining = 3
        assertTrue(readMicrophone(keepGoing = { remaining-- > 0 }, read = { 100 }, onSamples = {}))
    }
}
