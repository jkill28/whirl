package au.howesthat.whirl.feature.threadlist

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import au.howesthat.whirl.core.data.ForumRepository
import au.howesthat.whirl.core.data.OpenedFrom
import au.howesthat.whirl.core.data.SettingsRepository
import au.howesthat.whirl.core.data.WatchedRepository
import au.howesthat.whirl.core.database.WhirlDatabase
import au.howesthat.whirl.core.model.ForumRef
import au.howesthat.whirl.core.model.ThreadId
import au.howesthat.whirl.core.network.WhirlpoolApi
import au.howesthat.whirl.core.network.WhirlpoolHttp
import au.howesthat.whirl.core.ui.WhirlTheme
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.junit.After
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.time.Clock
import kotlin.time.Duration

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ThreadListBodyTest {

    @get:Rule val compose = createComposeRule()

    private val db = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext(), WhirlDatabase::class.java)
        .allowMainThreadQueries().build()
    private val appScope = CoroutineScope(Dispatchers.IO + SupervisorJob())
    private val api = WhirlpoolApi(WhirlpoolHttp.client("t"), { null })
    private val deps = ListDeps(
        SettingsRepository(ApplicationProvider.getApplicationContext()),
        ForumRepository(api, db.forumDao(), db.fetchLogDao(), Clock.systemUTC()),
        WatchedRepository(api, db.threadDao(), db.fetchLogDao(), Clock.systemUTC(), appScope),
    )
    private val vm = object : ListViewModel(deps, OpenedFrom.LIST) {
        override suspend fun fetch(force: Boolean, maxAge: Duration) = Unit
    }
    private val nav = ThreadListNav(openThread = {}, openForum = {}, openSearch = {})

    @After
    fun tearDown() {
        appScope.cancel()
        db.close()
    }

    private fun threadItem(id: String, title: String) = ThreadItem(
        id = ThreadId(id),
        openId = ThreadId(id),
        title = title,
        forum = ForumRef(92, "Choosing an ISP"),
        replies = 0,
        lastPoster = "alice",
        lastPostedText = "Just now",
    )

    @Test
    fun `prepending a new thread while at the top keeps the new thread visible`() {
        var sections by mutableStateOf(
            listOf(
                Section(
                    forum = null,
                    items = listOf(
                        threadItem("old1", "Existing First Thread"),
                        threadItem("old2", "Existing Second Thread"),
                    ),
                ),
            ),
        )

        compose.setContent {
            WhirlTheme(darkTheme = false, dynamicColor = false) {
                ThreadListBody(
                    sections = sections,
                    refreshing = false,
                    error = null,
                    onRefresh = {},
                    viewModel = vm,
                    nav = nav,
                    emptyText = "Empty",
                )
            }
        }

        compose.onNodeWithText("Existing First Thread").assertIsDisplayed()

        sections = listOf(
            Section(
                forum = null,
                items = listOf(
                    threadItem("new1", "Brand New Thread"),
                    threadItem("old1", "Existing First Thread"),
                    threadItem("old2", "Existing Second Thread"),
                ),
            ),
        )
        compose.waitForIdle()

        compose.onNodeWithText("Brand New Thread").assertIsDisplayed()
        compose.onNodeWithText("Existing First Thread").assertIsDisplayed()
    }
}
