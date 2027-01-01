package au.howesthat.whirl.core.data

import android.content.Context
import android.webkit.WebSettings
import au.howesthat.whirl.core.network.WhirlpoolApi
import au.howesthat.whirl.core.network.WhirlpoolHttp
import au.howesthat.whirl.core.network.WhirlpoolWeb
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import okhttp3.OkHttpClient
import java.time.Clock
import javax.inject.Singleton

/** Provided by the app module. */
data class AppInfo(val versionName: String) {
    val userAgent: String get() = "Whirl/$versionName (Android; +https://github.com/dalbo/whirl)"
}

@Module
@InstallIn(SingletonComponent::class)
object NetworkModule {
    @Provides
    @Singleton
    fun okHttp(
        @ApplicationContext context: Context,
        appInfo: AppInfo,
        cookieJar: CloudflareCookieJar,
    ): OkHttpClient {
        val webViewUa = lazy { runCatching { WebSettings.getDefaultUserAgent(context) }.getOrNull() }
        return WhirlpoolHttp.client(
            userAgent = appInfo.userAgent,
            cookieJar = cookieJar,
            challengeUserAgent = { webViewUa.value },
        )
    }

    @Provides
    @Singleton
    fun api(
        client: OkHttpClient,
        settings: SettingsRepository,
        challengeSolver: CloudflareChallengeCoordinator,
    ): WhirlpoolApi = WhirlpoolApi(client, settings::apiKey, challengeSolver = challengeSolver)

    @Provides
    @Singleton
    fun web(
        client: OkHttpClient,
        challengeSolver: CloudflareChallengeCoordinator,
    ): WhirlpoolWeb = WhirlpoolWeb(client, challengeSolver = challengeSolver)

    @Provides
    fun clock(): Clock = Clock.systemDefaultZone()
}
