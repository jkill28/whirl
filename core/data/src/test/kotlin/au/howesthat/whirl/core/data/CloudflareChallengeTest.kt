package au.howesthat.whirl.core.data

import kotlinx.coroutines.async
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.junit.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class CloudflareChallengeTest {

    @Test
    fun `parseCloudflareCookies keeps only Cloudflare cookies`() {
        val url = "https://forums.whirlpool.net.au/forum/92".toHttpUrl()
        val cookies = parseCloudflareCookies(
            url,
            "session_id=secret; cf_clearance=abc123; __cf_bm=bm456; wp_user=alice",
        )
        assertEquals(mapOf("cf_clearance" to "abc123", "__cf_bm" to "bm456"), cookies.associate { it.name to it.value })
    }

    @Test
    fun `coordinator returns false when no UI is attached`() = runTest {
        val coordinator = CloudflareChallengeCoordinator()
        assertFalse(coordinator.solve("https://forums.whirlpool.net.au/".toHttpUrl()))
        assertNull(coordinator.pending.value)
    }

    @Test
    fun `coordinator coalesces concurrent requests and shares outcome`() = runTest {
        val coordinator = CloudflareChallengeCoordinator()
        coordinator.setUiAvailable(true)
        val url = "https://forums.whirlpool.net.au/".toHttpUrl()

        val r1 = async { coordinator.solve(url) }
        val r2 = async { coordinator.solve(url) }

        val req = coordinator.pending.first { it != null }!!
        assertEquals("https://forums.whirlpool.net.au/", req.url)
        req.onResult(true)

        assertTrue(r1.await())
        assertTrue(r2.await())
        assertNull(coordinator.pending.value)
    }

    @Test
    fun `coordinator cancels pending prompt when UI goes away`() = runTest {
        val coordinator = CloudflareChallengeCoordinator()
        coordinator.setUiAvailable(true)
        val url = "https://forums.whirlpool.net.au/".toHttpUrl()

        val r1 = async { coordinator.solve(url) }
        coordinator.pending.first { it != null }
        coordinator.setUiAvailable(false)

        assertFalse(r1.await())
        assertNull(coordinator.pending.value)
    }
}
