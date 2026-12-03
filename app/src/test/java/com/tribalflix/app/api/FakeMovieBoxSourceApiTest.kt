package com.tribalflix.app.api

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The recording fake's own contract.
 *
 * Every accounting assertion elsewhere depends on this one: if the fake
 * miscounts, every budget assertion built on it is worthless.
 */
class FakeMovieBoxSourceApiTest {

    @Test
    fun `it counts one logical operation per call`() = runBlocking {
        val api = FakeMovieBoxSourceApi()

        api.ensureSession()
        api.getDetails("sub-1")
        api.getDetails("sub-2")

        assertEquals(2, api.countOf("getDetails"))
        assertEquals(1, api.countOf("ensureSession"))
        assertEquals(0, api.countOf("getResources"))
        assertEquals(0, api.countOf("getExtCaptions"))
    }

    @Test
    fun `it records the order and the arguments`() = runBlocking {
        val api = FakeMovieBoxSourceApi()

        api.getPlayInfo("sub-1", 4, 1)
        api.getResources("sub-1", 4, 1, 1, 20, 1080)

        assertEquals(listOf("getPlayInfo", "getResources"), api.callOrder)
        assertEquals(listOf<Any?>("sub-1", 4, 1), api.callsTo("getPlayInfo").single().args)
        assertEquals(listOf<Any?>("sub-1", 4, 1, 1, 20, 1080), api.callsTo("getResources").single().args)
    }

    @Test
    fun `a failed call is still counted as an attempted operation`() = runBlocking {
        val api = FakeMovieBoxSourceApi()
        api.failWith("getResources", IllegalStateException("boom"))

        var thrown = false
        try {
            api.getResources("sub-1", 0, 0, 1, 20, null)
        } catch (e: IllegalStateException) {
            thrown = true
        }

        assertTrue("the failure must reach the caller", thrown)
        assertEquals(1, api.countOf("getResources"))
    }

    @Test
    fun `reset clears the recording and the counts`() = runBlocking {
        val api = FakeMovieBoxSourceApi()
        api.ensureSession()

        api.reset()

        assertEquals(0, api.countOf("ensureSession"))
        assertTrue(api.calls.isEmpty())
    }

    @Test
    fun `it carries the user agent it was built with`() {
        assertEquals("fake-user-agent", FakeMovieBoxSourceApi().userAgent)
        assertEquals("other-agent", FakeMovieBoxSourceApi("other-agent").userAgent)
    }
}
