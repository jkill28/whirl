package au.howesthat.whirl.core.network

import au.howesthat.whirl.core.model.WhirlpoolError
import kotlinx.coroutines.delay
import okhttp3.CookieJar
import okhttp3.HttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.coroutines.executeAsync
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

const val CF_CLEARANCE_COOKIE = "cf_clearance"

/**
 * Solves a Cloudflare Managed Challenge for [url] (typically via an in-app WebView) so the caller can retry once
 * with the resulting `cf_clearance` cookie.
 */
fun interface ChallengeSolver {
    /** Returns true if clearance was obtained and the request should be retried once. */
    suspend fun solve(url: HttpUrl): Boolean

    companion object {
        val NONE = ChallengeSolver { false }
    }
}

/**
 * Shared HTTP plumbing for the API and the web pages.
 *
 * When a `cf_clearance` cookie is present in [cookieJar], requests switch to [challengeUserAgent] (the WebView's
 * User-Agent) because Cloudflare binds `cf_clearance` to the solving client's User-Agent. Otherwise [userAgent] is used.
 *
 * The API key travels in the query string, so nothing here logs request URLs or puts them in exception messages.
 */
object WhirlpoolHttp {

    fun client(
        userAgent: String,
        cookieJar: CookieJar = CookieJar.NO_COOKIES,
        challengeUserAgent: () -> String? = { null },
    ): OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .cookieJar(cookieJar)
        .addInterceptor { chain ->
            val request = chain.request()
            val hasClearance = cookieJar.loadForRequest(request.url).any { it.name == CF_CLEARANCE_COOKIE }
            val ua = if (hasClearance) challengeUserAgent() ?: userAgent else userAgent
            chain.proceed(
                request.newBuilder()
                    .header("User-Agent", ua)
                    .header("Cache-Control", "no-cache")
                    .build(),
            )
        }
        .build()
}

/** How often and how long to back off on 5xx/429/509. Never retries a challenge, a 403 or a parse failure. */
data class RetryPolicy(val maxRetries: Int = 2, val baseDelay: Duration = 2.seconds, val maxDelay: Duration = 30.seconds) {
    companion object {
        val NONE = RetryPolicy(maxRetries = 0)
    }
}

/** A response body; [finalUrl] is where redirects ended. */
internal class HttpBody(val code: Int, val body: String, val finalUrl: HttpUrl)

/**
 * Executes [request], retrying transient failures per [retry], and returns the body of any response that is not a
 * Cloudflare challenge, rate limit or server error. 4xx bodies are returned for the caller to interpret.
 *
 * If Cloudflare challenges the request, [challengeSolver] is invoked at most once with a sanitized root URL (never
 * including query parameters such as the API key); if solved, the request is retried once.
 */
internal suspend fun OkHttpClient.fetch(
    request: Request,
    retry: RetryPolicy,
    challengeSolver: ChallengeSolver = ChallengeSolver.NONE,
): HttpBody {
    var attempt = 0
    var challengeAttempted = false
    while (true) {
        val error = try {
            newCall(request).executeAsync().use { response -> return classify(response) }
        } catch (e: WhirlpoolError) {
            e
        } catch (e: IOException) {
            WhirlpoolError.Network(e)
        }
        if (error is WhirlpoolError.Challenge && !challengeAttempted) {
            challengeAttempted = true
            if (challengeSolver.solve(challengeUrl(request.url))) continue
        }
        val retryable = error is WhirlpoolError.Maintenance || error is WhirlpoolError.RateLimited
        if (!retryable || attempt >= retry.maxRetries) throw error
        val wait = (error as? WhirlpoolError.RateLimited)?.retryAfterSeconds?.seconds
            ?: (retry.baseDelay * (1 shl attempt))
        delay(minOf(wait, retry.maxDelay))
        attempt++
    }
}

/** Strips path, query and fragment so API keys or sensitive query params never reach a WebView solver. */
internal fun challengeUrl(url: HttpUrl): HttpUrl = url.newBuilder()
    .encodedPath("/")
    .query(null)
    .fragment(null)
    .build()

private fun classify(response: Response): HttpBody {
    if (response.header("cf-mitigated").equals("challenge", ignoreCase = true)) throw WhirlpoolError.Challenge()
    val code = response.code
    when {
        code == 429 || code == 509 -> throw WhirlpoolError.RateLimited(response.header("Retry-After")?.trim()?.toLongOrNull())
        code >= 500 -> throw WhirlpoolError.Maintenance(code)
    }
    val body = response.body.string()
    if (isChallengePage(body)) throw WhirlpoolError.Challenge()
    return HttpBody(code, body, response.request.url)
}

/** Cloudflare's interstitial, in case it arrives without the `cf-mitigated` header. */
internal fun isChallengePage(body: String): Boolean {
    val head = body.take(4096)
    return head.contains("<title>Just a moment", ignoreCase = true) || head.contains("challenges.cloudflare.com")
}
