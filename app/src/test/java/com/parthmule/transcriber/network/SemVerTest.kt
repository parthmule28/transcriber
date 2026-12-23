package com.parthmule.transcriber.network

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SemVerTest {
    @Test
    fun compare_ordersEachComponentNumerically() {
        assertTrue(SemVer.compare("v1.9.9", "1.10.0") < 0)
        assertTrue(SemVer.compare("0.4.9", "0.4.10") < 0)
        assertTrue(SemVer.compare("2.0.0", "1.99.99") > 0)
    }

    @Test
    fun compare_ignoresLeadingVAndMissingTrailingComponents() {
        assertEquals(0, SemVer.compare("v0.5.0", "0.5.0"))
        assertEquals(0, SemVer.compare("0.5", "v0.5.0"))
    }

    @Test
    fun compare_treatsPreReleaseAsOlderThanItsFinalRelease() {
        assertTrue(SemVer.compare("0.5.0-beta.1", "0.5.0") < 0)
        assertTrue(SemVer.compare("0.5.0", "0.5.0-beta.1") > 0)
        assertTrue(SemVer.compare("0.4.0", "0.5.0-beta.1") < 0)
    }

    @Test
    fun compare_ignoresBuildMetadata() {
        assertEquals(0, SemVer.compare("0.5.0+42", "0.5.0"))
    }

    @Test
    fun compare_treatsMalformedVersionsAsEqualSoNoUpdateIsOffered() {
        for (bad in listOf("", "nightly", "1.x.0", "1.2.3.4", "1..2", "99999999999999999999.0.0")) {
            assertEquals("malformed latest '$bad'", 0, SemVer.compare("0.5.0", bad))
            assertEquals("malformed current '$bad'", 0, SemVer.compare(bad, "0.5.0"))
        }
    }
}
