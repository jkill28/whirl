package au.howesthat.whirl.core.network

import au.howesthat.whirl.core.model.WhirlpoolError
import kotlinx.coroutines.test.runTest
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import okhttp3.Cookie
import okhttp3.CookieJar
import okhttp3.HttpUrl
import org.junit.jupiter.api.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull

class ChallengeSolverTest {

    private class MemoryCookieJar : CookieJar {
        val cookies = mutableListOf<Cookie>()
        override fun saveFromResponse(url: HttpUrl, cookies: List<Cookie>) {
            this.cookies.addAll(cookies)
        }
        override fun loadForRequest(url: HttpUrl): List<Cookie> = cookies.toList()
    }

    @Test
    fun `solves challenge once, strips API key from solver URL, and retries with clearance UA and cookie`() = runTest {
        MockWebServer().use { server ->
            server.start()
            server.enqueue(MockResponse.Builder().code(403).addHeader("cf-mitigated", "challenge").build())
            server.enqueue(MockResponse.Builder().body("""{"AUTH":{"ID":1,"NAME":"u"}}""").build())

            val jar = MemoryCookieJar()
            val client = WhirlpoolHttp.client(
                userAgent = "Whirl/test",
                cookieJar = jar,
                challengeUserAgent = { "Mozilla/5.0 Chrome/130.0" },
            )
            var solvedUrl: HttpUrl? = null
            val solver = ChallengeSolver { url ->
                solvedUrl = url
                jar.cookies.add(Cookie.Builder().name(CF_CLEARANCE_COOKIE).value("token123").domain(url.host).build())
                true
            }
            val api = WhirlpoolApi(client, { "SECRET_KEY" }, server.url("/api/"), RetryPolicy.NONE, solver)

            val user = api.user()
            assertEquals(1L, user.id)
            assertEquals("/", solvedUrl?.encodedPath)
            assertNull(solvedUrl?.query)

            val first = server.takeRequest()
            assertEquals("Whirl/test", first.headers["User-Agent"])
            assertNull(first.headers["Cookie"])

            val second = server.takeRequest()
            assertEquals("Mozilla/5.0 Chrome/130.0", second.headers["User-Agent"])
            assertEquals("cf_clearance=token123", second.headers["Cookie"])
        }
    }

    @Test
    fun `does not loop if retry is still challenged`() = runTest {
        MockWebServer().use { server ->
            server.start()
            server.enqueue(MockResponse.Builder().code(403).addHeader("cf-mitigated", "challenge").build())
            server.enqueue(MockResponse.Builder().code(403).addHeader("cf-mitigated", "challenge").build())

            var calls = 0
            val web = WhirlpoolWeb(
                WhirlpoolHttp.client("Whirl/test"),
                retry = RetryPolicy.NONE,
                challengeSolver = ChallengeSolver {
                    calls++
                    true
                },
            )
            assertFailsWith<WhirlpoolError.Challenge> { web.get(server.url("/forum/92")) }
            assertEquals(1, calls)
        }
    }

    @Test
    fun `throws immediately when solver declines`() = runTest {
        MockWebServer().use { server ->
            server.start()
            server.enqueue(MockResponse.Builder().code(403).addHeader("cf-mitigated", "challenge").build())

            val web = WhirlpoolWeb(
                WhirlpoolHttp.client("Whirl/test"),
                retry = RetryPolicy.NONE,
                challengeSolver = ChallengeSolver { false },
            )
            assertFailsWith<WhirlpoolError.Challenge> { web.get(server.url("/forum/92")) }
            assertEquals(1, server.requestCount)
        }
    }
}
