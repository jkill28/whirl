package au.howesthat.whirl.core.data

import android.webkit.CookieManager
import au.howesthat.whirl.core.network.CF_CLEARANCE_COOKIE
import okhttp3.Cookie
import okhttp3.CookieJar
import okhttp3.HttpUrl
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Bridges Cloudflare cookies (`cf_clearance`, `__cf_bm`) between Android's WebView [CookieManager] and OkHttp.
 *
 * All other cookies are intentionally ignored so Whirl never sends a Whirlpool web session cookie.
 */
@Singleton
class CloudflareCookieJar @Inject constructor() : CookieJar {

    private val manager: CookieManager? by lazy { runCatching { CookieManager.getInstance() }.getOrNull() }

    override fun loadForRequest(url: HttpUrl): List<Cookie> {
        val header = runCatching { manager?.getCookie(url.toString()) }.getOrNull()
        return parseCloudflareCookies(url, header)
    }

    override fun saveFromResponse(url: HttpUrl, cookies: List<Cookie>) {
        val cf = cookies.filter { it.name in CLOUDFLARE_COOKIES }
        if (cf.isEmpty()) return
        val cm = manager ?: return
        runCatching {
            val target = url.toString()
            cf.forEach { cm.setCookie(target, it.toString()) }
            cm.flush()
        }
    }
}

internal val CLOUDFLARE_COOKIES: Set<String> = setOf(CF_CLEARANCE_COOKIE, "__cf_bm")

internal fun parseCloudflareCookies(url: HttpUrl, header: String?): List<Cookie> {
    if (header.isNullOrBlank()) return emptyList()
    return header.split(';').mapNotNull { part ->
        val eq = part.indexOf('=')
        if (eq <= 0) return@mapNotNull null
        val name = part.substring(0, eq).trim()
        val value = part.substring(eq + 1).trim()
        if (name !in CLOUDFLARE_COOKIES || value.isEmpty()) return@mapNotNull null
        Cookie.Builder().name(name).value(value).domain(url.host).build()
    }
}
