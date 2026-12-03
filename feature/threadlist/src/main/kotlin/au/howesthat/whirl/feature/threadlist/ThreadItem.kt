package au.howesthat.whirl.feature.threadlist

import au.howesthat.whirl.core.data.WatchedPosition
import au.howesthat.whirl.core.model.ForumRef
import au.howesthat.whirl.core.model.RowKind
import au.howesthat.whirl.core.model.ThreadId
import au.howesthat.whirl.core.model.ThreadListPage
import au.howesthat.whirl.core.model.ThreadRow
import au.howesthat.whirl.core.model.ThreadSummary
import au.howesthat.whirl.core.model.WatchedThread
import java.time.Instant

/** A thread list row, from any source. */
data class ThreadItem(
    val id: ThreadId,
    /** Where tapping goes: the thread, a moved thread's target, a deleted thread's replacement, or null (not openable). */
    val openId: ThreadId?,
    val title: String,
    val kind: RowKind = RowKind.THREAD,
    /** "moved to Modems/Routers" and the like on moved/deleted rows. */
    val note: String? = null,
    val forum: ForumRef?,
    val group: String? = null,
    val isSticky: Boolean = false,
    val isClosed: Boolean = false,
    /** From the API only; scraped pages always look read without a web session. */
    val isUnread: Boolean = false,
    /** Watched threads' unread post count. */
    val unreadCount: Int = 0,
    val replies: Int? = null,
    val pageCount: Int? = null,
    val lastPoster: String? = null,
    /** Scraped pages give text ("22h", "Yesterday at 9:39 pm"); the API gives an instant. */
    val lastPostedText: String? = null,
    val lastPostedAt: Instant? = null,
    val watched: WatchedPosition? = null,
)

/** A list section: a forum header (null for an ungrouped list) and its rows. */
data class Section(val forum: ForumRef?, val items: List<ThreadItem>)

fun ThreadRow.toItem(pageForum: ForumRef?, unreadIds: Set<ThreadId> = emptySet()) = ThreadItem(
    id = id,
    openId = when (kind) {
        RowKind.THREAD, RowKind.MOVED -> linkId
        RowKind.DELETED -> redirectId
    },
    title = title,
    kind = kind,
    note = note,
    forum = section ?: pageForum,
    group = group?.title,
    isSticky = isSticky,
    isClosed = isClosed,
    isUnread = id in unreadIds,
    replies = replies,
    pageCount = pageCount,
    lastPoster = lastPoster?.name ?: firstPoster?.name,
    lastPostedText = lastPostedText ?: firstPostedText,
)

fun ThreadSummary.toItem() = ThreadItem(
    id = id,
    openId = id,
    title = title,
    forum = ForumRef(forumId, forumName),
    group = group,
    isUnread = isUnread,
    replies = replies,
    lastPoster = lastPoster.name,
    lastPostedAt = lastDate.toInstant(),
)

fun WatchedThread.toItem() = ThreadItem(
    id = id,
    openId = id,
    title = title,
    forum = ForumRef(forumId, forumName),
    isUnread = unreadCount > 0,
    unreadCount = unreadCount,
    replies = replies,
    // LASTPAGE is the page of the last read post, not the thread's length.
    lastPoster = lastPoster.name,
    lastPostedAt = lastDate.toInstant(),
    watched = WatchedPosition(lastPage, lastReadPost),
)

/** Groups rows under forum headers, forums in order of first appearance (so the most active forum leads). */
fun groupByForum(items: List<ThreadItem>): List<Section> =
    items.groupBy { it.forum?.id }.values.map { rows -> Section(rows.first().forum?.copy(groupId = null), rows) }

/** Keeps a scraped page's own section headers (Popular, search), or one unheaded section for a forum page. */
fun sectionsOf(items: List<ThreadItem>, sectioned: Boolean): List<Section> =
    if (!sectioned) listOf(Section(null, items))
    else items.fold(mutableListOf<Section>()) { acc, item ->
        val last = acc.lastOrNull()
        if (last != null && last.forum?.id == item.forum?.id) acc[acc.lastIndex] = last.copy(items = last.items + item)
        else acc += Section(item.forum, listOf(item))
        acc
    }

/**
 * Merges a scraped forum page 1 with the forum's live API thread list (`get=threads&forumids=N&threadcount=100`).
 *
 * Logged-out forum HTML can be cached upstream so new or recently bumped threads lag behind the API. Merging the API
 * list into page 1 surfaces new threads immediately and keeps reply counts/last-post times fresh while preserving
 * pinned stickies, moved/deleted rows, and page boundaries (API threads older than page 1 stay off page 1).
 */
fun mergeForumPage1(page: ThreadListPage, apiThreads: List<ThreadSummary>, groupId: Int? = null): List<ThreadItem> {
    val unreadIds = apiThreads.filter { it.isUnread }.mapTo(mutableSetOf()) { it.id }
    val selectedGroup = groupId?.let { id -> page.groups.firstOrNull { it.id == id }?.name }
    if (apiThreads.isEmpty() || (groupId != null && selectedGroup == null)) {
        return page.rows.map { it.toItem(page.forum, unreadIds) }
    }
    val relevantApi = if (selectedGroup != null) {
        apiThreads.filter { it.group.equals(selectedGroup, ignoreCase = true) }
    } else {
        apiThreads
    }
    if (relevantApi.isEmpty()) return page.rows.map { it.toItem(page.forum, unreadIds) }

    val apiById = relevantApi.associateBy { it.id }
    val (stickies, nonStickies) = page.rows.partition { it.isSticky }
    val stickyIds = stickies.mapTo(mutableSetOf()) { it.id }
    val scrapedById = nonStickies.associateBy { it.id }
    val nonStickyThreadIds = nonStickies.filter { it.kind == RowKind.THREAD }.mapTo(mutableSetOf()) { it.id }
    val tombstoneIds = nonStickies.filter { it.kind != RowKind.THREAD }.mapTo(mutableSetOf()) { it.id }

    val apiNonSticky = relevantApi.filterNot { it.id in stickyIds || it.id in tombstoneIds }
    val lastMatchedIndex = apiNonSticky.indexOfLast { it.id in nonStickyThreadIds }
    val apiPrefix = when {
        page.pageCount <= 1 -> apiNonSticky
        lastMatchedIndex >= 0 -> apiNonSticky.subList(0, lastMatchedIndex + 1)
        else -> apiNonSticky.take(maxOf(nonStickies.size, DEFAULT_FORUM_PAGE_SIZE))
    }
    val apiPrefixIds = apiPrefix.mapTo(mutableSetOf()) { it.id }

    val result = ArrayList<ThreadItem>(stickies.size + nonStickies.size + apiPrefix.size)
    val emitted = mutableSetOf<ThreadId>()

    for (row in stickies) {
        if (emitted.add(row.id)) {
            result += row.toMergedItem(page.forum, unreadIds, apiById[row.id])
        }
    }

    var scrapedCursor = 0
    for (summary in apiPrefix) {
        while (scrapedCursor < nonStickies.size) {
            val row = nonStickies[scrapedCursor]
            when {
                row.id in emitted -> scrapedCursor++
                row.kind != RowKind.THREAD -> {
                    if (emitted.add(row.id)) result += row.toItem(page.forum, unreadIds)
                    scrapedCursor++
                }
                summary.id in scrapedById && row.id !in apiPrefixIds -> {
                    if (emitted.add(row.id)) result += row.toItem(page.forum, unreadIds)
                    scrapedCursor++
                }
                else -> break
            }
        }
        if (emitted.add(summary.id)) {
            val existing = scrapedById[summary.id]
            result += existing?.toMergedItem(page.forum, unreadIds, summary) ?: summary.toItem()
        }
        if (scrapedCursor < nonStickies.size && nonStickies[scrapedCursor].id == summary.id) {
            scrapedCursor++
        }
    }

    for (row in nonStickies) {
        if (emitted.add(row.id)) {
            result += row.toItem(page.forum, unreadIds)
        }
    }

    return result
}

private fun ThreadRow.toMergedItem(pageForum: ForumRef?, unreadIds: Set<ThreadId>, api: ThreadSummary?): ThreadItem {
    val base = toItem(pageForum, unreadIds)
    if (api == null || kind != RowKind.THREAD) return base
    val scrapedReplies = replies
    val useApiFreshness = scrapedReplies == null || api.replies >= scrapedReplies
    return if (useApiFreshness) {
        base.copy(
            replies = api.replies,
            pageCount = maxOf(pageCount, api.replies / POSTS_PER_PAGE + 1),
            lastPoster = api.lastPoster.name.ifEmpty { base.lastPoster },
            lastPostedAt = api.lastDate.toInstant(),
            lastPostedText = null,
            isUnread = api.isUnread || base.isUnread,
        )
    } else {
        base
    }
}

private const val DEFAULT_FORUM_PAGE_SIZE = 50
private const val POSTS_PER_PAGE = 20
