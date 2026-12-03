package au.howesthat.whirl.feature.threadlist

import au.howesthat.whirl.core.data.WatchedPosition
import au.howesthat.whirl.core.model.ForumGroup
import au.howesthat.whirl.core.model.ForumRef
import au.howesthat.whirl.core.model.RowKind
import au.howesthat.whirl.core.model.ThreadId
import au.howesthat.whirl.core.model.ThreadListPage
import au.howesthat.whirl.core.model.ThreadRow
import au.howesthat.whirl.core.model.ThreadSummary
import au.howesthat.whirl.core.model.UserRef
import au.howesthat.whirl.core.model.WatchedThread
import au.howesthat.whirl.core.scraper.ThreadListParser
import org.junit.Test
import java.io.File
import java.time.OffsetDateTime
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ThreadItemTest {
    private fun html(name: String) = File(System.getProperty("whirl.fixtures"), "html/$name").readText()

    @Test
    fun `forum page rows keep kinds, open targets and the unread overlay`() {
        val page = ThreadListParser.parse(html("forum92_p1.html"))
        val firstThread = page.rows.first { it.kind == RowKind.THREAD }
        val items = page.rows.map { it.toItem(page.forum, unreadIds = setOf(firstThread.id)) }
        assertEquals(50, items.size)
        assertEquals(1, items.count { it.isUnread })
        assertTrue(items.all { it.forum?.id == 92 })

        val moved = items.single { it.kind == RowKind.MOVED }
        assertEquals(page.rows.single { it.kind == RowKind.MOVED }.linkId, moved.openId, "moved rows open their target")
        val deleted = items.single { it.kind == RowKind.DELETED }
        assertEquals(page.rows.single { it.kind == RowKind.DELETED }.redirectId, deleted.openId)

        val sections = sectionsOf(items, sectioned = false)
        assertEquals(1, sections.size)
        assertNull(sections.single().forum)
    }

    @Test
    fun `popular keeps its forum sections in page order`() {
        val page = ThreadListParser.parse(html("popular.html"))
        val sections = sectionsOf(page.rows.map { it.toItem(null) }, sectioned = true)
        assertEquals(page.sections.map { it.id }, sections.map { it.forum?.id })
        assertEquals(183, sections.sumOf { it.items.size })
        assertEquals(2, sections.flatMap { it.items }.count { it.isSticky })
    }

    private val date = OffsetDateTime.parse("2026-10-19T20:39:50+10:00")

    private fun summary(
        id: String,
        forumId: Int,
        forumName: String,
        replies: Int = 4,
        group: String? = null,
        lastDate: OffsetDateTime = date,
        lastPoster: String = "b",
        isUnread: Boolean = id == "b",
    ) = ThreadSummary(
        ThreadId(id), "T $id", replies, forumId, forumName, group, date, UserRef(1, "a"), lastDate, UserRef(2, lastPoster),
        isSubscribed = false, isUnread = isUnread, hasParticipated = false,
    )

    private fun scrapedRow(
        id: String,
        kind: RowKind = RowKind.THREAD,
        isSticky: Boolean = false,
        replies: Int? = 4,
        pageCount: Int = 1,
    ) = ThreadRow(
        id = ThreadId(id),
        kind = kind,
        title = "Scraped $id",
        linkId = ThreadId(id),
        note = if (kind == RowKind.THREAD) null else "note",
        redirectId = null,
        isSticky = isSticky,
        isClosed = false,
        pageCount = pageCount,
        replies = replies,
        views = 100,
        firstPoster = UserRef(1, "op"),
        firstPostedText = "1h",
        lastPoster = UserRef(2, "old"),
        lastPostedText = "10m",
        section = null,
        group = null,
    )

    @Test
    fun `API lists group by forum in order of first appearance`() {
        val items = listOf(summary("a", 92, "ISP"), summary("b", 7, "Broadband"), summary("c", 92, "ISP")).map { it.toItem() }
        val sections = groupByForum(items)
        assertEquals(listOf(92, 7), sections.map { it.forum?.id })
        assertEquals(listOf("a", "c"), sections[0].items.map { it.id.value })
        assertEquals(listOf(true), sections[1].items.map { it.isUnread })
    }

    @Test
    fun `watched threads carry their read position and unread count`() {
        val w = WatchedThread(ThreadId("3pxj858k"), "NBN", 250, 92, "ISP", date, UserRef(1, "a"), date, UserRef(2, "b"), 4, 247, 13).toItem()
        assertEquals(WatchedPosition(13, 247), w.watched)
        assertEquals(4, w.unreadCount)
        assertTrue(w.isUnread)
        assertEquals(ForumRef(92, "ISP"), w.forum)
    }

    @Test
    fun `mergeForumPage1 surfaces new and bumped API threads below stickies without leaking page 2`() {
        val page = ThreadListPage(
            forum = ForumRef(92, "Choosing an ISP"),
            page = 1,
            pageCount = 5,
            groups = emptyList(),
            sections = emptyList(),
            rows = listOf(
                scrapedRow("sticky1", isSticky = true, replies = 100),
                scrapedRow("t1", replies = 10),
                scrapedRow("moved1", kind = RowKind.MOVED, replies = null),
                scrapedRow("t2", replies = 19, pageCount = 1),
                scrapedRow("deleted1", kind = RowKind.DELETED, replies = null),
                scrapedRow("old1", replies = 3),
            ),
        )
        val newerDate = date.plusMinutes(5)
        val api = listOf(
            summary("new0", 92, "Choosing an ISP", replies = 0, lastDate = newerDate, lastPoster = "alice", isUnread = true),
            summary("t2", 92, "Choosing an ISP", replies = 20, lastDate = newerDate, lastPoster = "bob", isUnread = true),
            summary("sticky1", 92, "Choosing an ISP", replies = 101, lastDate = newerDate, lastPoster = "mod", isUnread = false),
            summary("t1", 92, "Choosing an ISP", replies = 10, lastDate = date, lastPoster = "old", isUnread = false),
            summary("page2thread", 92, "Choosing an ISP", replies = 2, lastDate = date.minusDays(1), lastPoster = "p2", isUnread = false),
        )

        val merged = mergeForumPage1(page, api)
        assertEquals(listOf("sticky1", "new0", "t2", "t1", "moved1", "deleted1", "old1"), merged.map { it.id.value })
        assertEquals(merged.size, merged.map { it.id }.toSet().size, "no duplicate ids")
        assertFalse("page2thread" in merged.map { it.id.value }, "API threads older than page 1 must not appear on page 1")

        val sticky = merged.first()
        assertTrue(sticky.isSticky)
        assertEquals(101, sticky.replies)
        assertEquals("mod", sticky.lastPoster)

        val newThread = merged[1]
        assertEquals(0, newThread.replies)
        assertEquals("alice", newThread.lastPoster)
        assertTrue(newThread.isUnread)

        val bumped = merged[2]
        assertEquals(20, bumped.replies)
        assertEquals(2, bumped.pageCount, "reply bump onto page 2 updates pageCount")
        assertEquals("bob", bumped.lastPoster)
        assertEquals(newerDate.toInstant(), bumped.lastPostedAt)
        assertTrue(bumped.isUnread)
    }

    @Test
    fun `mergeForumPage1 respects group filter and keeps tombstones intact`() {
        val page = ThreadListPage(
            forum = ForumRef(7, "Desktops", groupId = 179),
            page = 1,
            pageCount = 10,
            groups = listOf(ForumGroup(179, "GPUs"), ForumGroup(76, "Storage")),
            sections = emptyList(),
            rows = listOf(
                scrapedRow("gpu1", replies = 5),
                scrapedRow("moved1", kind = RowKind.MOVED, replies = null),
            ),
        )
        val api = listOf(
            summary("newGpu", 7, "Desktops", replies = 0, group = "GPUs", isUnread = true),
            summary("newStorage", 7, "Desktops", replies = 0, group = "Storage", isUnread = true),
            summary("moved1", 7, "Desktops", replies = 1, group = "GPUs", isUnread = false),
            summary("gpu1", 7, "Desktops", replies = 5, group = "GPUs", isUnread = false),
        )

        val merged = mergeForumPage1(page, api, groupId = 179)
        assertEquals(listOf("newGpu", "gpu1", "moved1"), merged.map { it.id.value })
        assertEquals(RowKind.MOVED, merged.last().kind)
        assertFalse("newStorage" in merged.map { it.id.value })

        // Unknown group id falls back to scraped rows only (with unread overlay).
        val unknownGroup = mergeForumPage1(page, api, groupId = 999)
        assertEquals(listOf("gpu1", "moved1"), unknownGroup.map { it.id.value })
    }

    @Test
    fun `mergeForumPage1 preserves fresher scraped threads when API is stale`() {
        val page = ThreadListPage(
            forum = ForumRef(92, "Choosing an ISP"),
            page = 1,
            pageCount = 2,
            groups = emptyList(),
            sections = emptyList(),
            rows = listOf(
                scrapedRow("scrapedNew", replies = 1),
                scrapedRow("t1", replies = 12),
                scrapedRow("t2", replies = 5),
            ),
        )
        val staleApi = listOf(
            summary("t1", 92, "Choosing an ISP", replies = 10, isUnread = false),
            summary("t2", 92, "Choosing an ISP", replies = 5, isUnread = false),
        )

        val merged = mergeForumPage1(page, staleApi)
        assertEquals(listOf("scrapedNew", "t1", "t2"), merged.map { it.id.value })
        assertEquals(12, merged[1].replies, "stale API must not downgrade a fresher scraped reply count")
    }
}
