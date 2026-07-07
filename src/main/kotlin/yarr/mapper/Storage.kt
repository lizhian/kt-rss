package yarr.mapper

import com.fasterxml.jackson.module.kotlin.jacksonObjectMapper
import com.fasterxml.jackson.module.kotlin.readValue
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.jdbc.core.ResultSetExtractor
import org.springframework.jdbc.datasource.SingleConnectionDataSource
import yarr.pojo.AuthConfig
import yarr.pojo.Feed
import yarr.pojo.FeedContentModeEmbed
import yarr.pojo.FeedContentModeNormal
import yarr.pojo.FeedContentModeReadability
import yarr.pojo.FeedEntity
import yarr.pojo.FeedStat
import yarr.pojo.Folder
import yarr.pojo.FolderEntity
import yarr.pojo.GeneratedRSSItem
import yarr.pojo.GeneratedRSSSource
import yarr.pojo.HTTPState
import yarr.pojo.Item
import yarr.pojo.ItemFilter
import yarr.pojo.ItemStatus
import yarr.pojo.MarkFilter
import yarr.pojo.SettingEntity
import yarr.pojo.cleanFeedTitle
import yarr.pojo.isRefreshMetadataPlaceholder
import yarr.pojo.validFeedContentMode
import java.sql.DriverManager
import java.sql.ResultSet
import java.time.Instant
import java.time.format.DateTimeFormatter

private const val CurrentSchemaVersion = 14
private const val ItemsKeepSize = 50
private const val ItemsKeepDays = 90L
private const val AuthEnabledKey = "auth_enabled"
private const val AuthUsernameKey = "auth_username"
private const val AuthPasswordKey = "auth_password"
private val JsonMapper = jacksonObjectMapper()
val BackupTableNames = listOf(
    "folders",
    "feeds",
    "items",
    "settings",
    "http_states",
    "feed_errors",
    "feed_sizes",
    "generated_rss_sources",
    "generated_rss_items",
)

class Storage(
    private val dataSource: SingleConnectionDataSource,
    private val folderRepository: FolderRepository? = null,
    private val feedRepository: FeedRepository? = null,
    private val settingRepository: SettingRepository? = null,
    private val ownsDataSource: Boolean = true,
) : AutoCloseable {
    private val jdbc = JdbcTemplate(dataSource)

    init {
        // SQLite 仍负责迁移、FTS 和部分 upsert 语义；普通表读写优先交给 JPA Repository。
        jdbc.execute("pragma foreign_keys = on")
        jdbc.execute("pragma journal_mode = WAL")
        jdbc.execute("pragma synchronous = NORMAL")
        jdbc.execute("pragma busy_timeout = 5000")
        migrate()
    }

    @Synchronized
    fun createFolder(title: String): Folder? {
        folderRepository?.let { repository ->
            val entity = repository.findByTitle(title)
                ?: repository.save(FolderEntity(title = title, isExpanded = true))
            return entity.toModel()
        }
        val expanded = true
        val id = jdbc.queryForObject(
            """
            insert into folders (title, is_expanded) values (?, ?)
            on conflict (title) do update set title = ?
            returning id
            """.trimIndent(),
            Long::class.java,
            title,
            expanded,
            title,
        ) ?: return null
        return Folder(id = id, title = title, isExpanded = expanded)
    }

    @Synchronized
    fun deleteFolder(folderId: Long): Boolean {
        folderRepository?.let { repository ->
            repository.deleteById(folderId)
            return true
        }
        return jdbc.update("delete from folders where id = ?", folderId) >= 0
    }

    @Synchronized
    fun renameFolder(folderId: Long, newTitle: String): Boolean {
        folderRepository?.let { repository ->
            val entity = repository.findById(folderId).orElse(null) ?: return false
            entity.title = newTitle
            repository.save(entity)
            return true
        }
        return jdbc.update("update folders set title = ? where id = ?", newTitle, folderId) >= 0
    }

    @Synchronized
    fun toggleFolderExpanded(folderId: Long, isExpanded: Boolean): Boolean {
        folderRepository?.let { repository ->
            val entity = repository.findById(folderId).orElse(null) ?: return false
            entity.isExpanded = isExpanded
            repository.save(entity)
            return true
        }
        return jdbc.update("update folders set is_expanded = ? where id = ?", isExpanded, folderId) >= 0
    }

    @Synchronized
    fun listFolders(): List<Folder> =
        folderRepository?.findAllOrdered()?.map { it.toModel() }
            ?: jdbc.query(
            """
            select id, title, is_expanded
            from folders
            order by title collate nocase
            """.trimIndent(),
        ) { rs, _ ->
            Folder(
                id = rs.getLong("id"),
                title = rs.getString("title"),
                isExpanded = rs.getBoolean("is_expanded"),
            )
        }

    @Synchronized
    fun createFeed(
        title: String,
        description: String,
        link: String,
        feedLink: String,
        folderId: Long?,
    ): Feed? = createFeedWithContentSelector(title, description, link, feedLink, "", folderId)

    @Synchronized
    fun createFeedWithContentSelector(
        title: String,
        description: String,
        link: String,
        feedLink: String,
        contentSelector: String,
        folderId: Long?,
    ): Feed? = createFeedWithContentMode(title, description, link, feedLink, contentSelector, "", folderId)

    @Synchronized
    fun createFeedWithContentMode(
        rawTitle: String,
        description: String,
        link: String,
        feedLink: String,
        contentSelector: String,
        requestedContentMode: String,
        folderId: Long?,
    ): Feed? {
        var title = cleanFeedTitle(rawTitle)
        if (title.isEmpty()) {
            title = feedLink
        }
        val contentMode = if (validFeedContentMode(requestedContentMode)) requestedContentMode else ""
        feedRepository?.let { repository ->
            // 复刻 Go/SQLite 的 on conflict 行为：重复订阅只更新归属、选择器和显式内容模式。
            val existing = repository.findByFeedLink(feedLink)
            val entity = if (existing == null) {
                FeedEntity(
                    folderId = folderId,
                    title = title,
                    description = description,
                    link = link,
                    feedLink = feedLink,
                    contentSelector = contentSelector,
                    contentMode = contentMode.ifBlank { FeedContentModeNormal },
                )
            } else {
                existing.folderId = folderId
                if (contentSelector.isNotBlank()) {
                    existing.contentSelector = contentSelector
                }
                if (contentMode.isNotBlank()) {
                    existing.contentMode = contentMode
                }
                existing
            }
            return repository.save(entity).toModel()
        }
        val row = jdbc.queryForObject(
            """
            insert into feeds (title, description, link, feed_link, content_selector, content_mode, folder_id)
            values (?, ?, ?, ?, ?, case when ? != '' then ? else 'normal' end, ?)
            on conflict (feed_link) do update set
                folder_id = ?,
                content_selector = case
                    when excluded.content_selector != '' then excluded.content_selector
                    else feeds.content_selector
                end,
                content_mode = case
                    when ? != '' then ?
                    else feeds.content_mode
                end
            returning id, content_selector, content_mode, icon_url
            """.trimIndent(),
            { rs, _ ->
                Feed(
                    id = rs.getLong("id"),
                    folderId = folderId,
                    title = title,
                    description = description,
                    link = link,
                    feedLink = feedLink,
                    contentSelector = rs.getString("content_selector"),
                    contentMode = rs.getString("content_mode"),
                    iconUrl = rs.getString("icon_url"),
                )
            },
            title,
            description,
            link,
            feedLink,
            contentSelector,
            contentMode,
            contentMode,
            folderId,
            folderId,
            contentMode,
            contentMode,
        )
        return row
    }

    @Synchronized
    fun deleteFeed(feedId: Long): Boolean {
        feedRepository?.let { repository ->
            if (!repository.existsById(feedId)) {
                return false
            }
            repository.deleteById(feedId)
            return true
        }
        return jdbc.update("delete from feeds where id = ?", feedId) == 1
    }

    @Synchronized
    fun renameFeed(feedId: Long, newTitle: String): Boolean {
        feedRepository?.let { repository ->
            val entity = repository.findById(feedId).orElse(null) ?: return false
            entity.title = cleanFeedTitle(newTitle)
            repository.save(entity)
            return true
        }
        return jdbc.update("update feeds set title = ? where id = ?", cleanFeedTitle(newTitle), feedId) >= 0
    }

    @Synchronized
    fun updateFeedFolder(feedId: Long, newFolderId: Long?): Boolean {
        feedRepository?.let { repository ->
            val entity = repository.findById(feedId).orElse(null) ?: return false
            entity.folderId = newFolderId
            repository.save(entity)
            return true
        }
        return jdbc.update("update feeds set folder_id = ? where id = ?", newFolderId, feedId) >= 0
    }

    @Synchronized
    fun updateFeedLink(feedId: Long, newLink: String): Boolean {
        feedRepository?.let { repository ->
            val entity = repository.findById(feedId).orElse(null) ?: return false
            entity.feedLink = newLink
            repository.save(entity)
            return true
        }
        return jdbc.update("update feeds set feed_link = ? where id = ?", newLink, feedId) >= 0
    }

    @Synchronized
    fun updateFeedMetadata(feedId: Long, rawTitle: String, rawLink: String, feedLink: String): Boolean {
        var title = cleanFeedTitle(rawTitle)
        var link = rawLink.trim()
        val existing = getFeed(feedId)
        if (existing != null) {
            if (!isRefreshMetadataPlaceholder(existing.title)) {
                title = ""
            }
            if (!isRefreshMetadataPlaceholder(existing.link)) {
                link = ""
            }
        }
        feedRepository?.let { repository ->
            val entity = repository.findById(feedId).orElse(null) ?: return false
            if (title.isNotBlank()) {
                entity.title = title
            }
            if (link.isNotBlank()) {
                entity.link = link
            }
            if (feedLink.isNotBlank()) {
                entity.feedLink = feedLink
            }
            repository.save(entity)
            return true
        }
        return jdbc.update(
            """
            update feeds set
                title = case when ? != '' then ? else title end,
                link = case when ? != '' then ? else link end,
                feed_link = case when ? != '' then ? else feed_link end
            where id = ?
            """.trimIndent(),
            title,
            title,
            link,
            link,
            feedLink,
            feedLink,
            feedId,
        ) >= 0
    }

    @Synchronized
    fun updateFeedContentSelector(feedId: Long, selector: String): Boolean {
        feedRepository?.let { repository ->
            val entity = repository.findById(feedId).orElse(null) ?: return false
            entity.contentSelector = selector
            repository.save(entity)
            return true
        }
        return jdbc.update("update feeds set content_selector = ? where id = ?", selector, feedId) >= 0
    }

    @Synchronized
    fun updateFeedContentMode(feedId: Long, mode: String): Boolean {
        if (!validFeedContentMode(mode)) {
            return false
        }
        feedRepository?.let { repository ->
            val entity = repository.findById(feedId).orElse(null) ?: return false
            entity.contentMode = mode
            repository.save(entity)
            return true
        }
        return jdbc.update("update feeds set content_mode = ? where id = ?", mode, feedId) >= 0
    }

    @Synchronized
    fun updateFeedIconUrl(feedId: Long, iconUrl: String): Boolean {
        feedRepository?.let { repository ->
            val entity = repository.findById(feedId).orElse(null) ?: return false
            entity.iconUrl = iconUrl
            repository.save(entity)
            return true
        }
        return jdbc.update("update feeds set icon_url = ? where id = ?", iconUrl, feedId) >= 0
    }

    @Synchronized
    fun listFeeds(): List<Feed> =
        feedRepository?.findAllOrdered()?.map { it.toModel() }
            ?: jdbc.query(
            """
            select id, folder_id, title, description, link, feed_link, content_selector, content_mode, icon_url
            from feeds
            order by title collate nocase
            """.trimIndent(),
            feedRowMapper(),
        )

    @Synchronized
    fun listFeedsMissingIconUrls(): List<Feed> =
        feedRepository?.findByIconUrl("")?.map { it.toModel() }
            ?: jdbc.query(
            """
            select id, folder_id, title, description, link, feed_link, content_selector, content_mode, icon_url
            from feeds
            where icon_url = ''
            """.trimIndent(),
            feedRowMapper(),
        )

    @Synchronized
    fun getFeed(id: Long): Feed? =
        feedRepository?.findById(id)?.orElse(null)?.toModel()
            ?: jdbc.query(
            """
            select id, folder_id, title, description, link, feed_link, content_selector, content_mode, icon_url
            from feeds where id = ?
            """.trimIndent(),
            feedRowMapper(),
            id,
        ).firstOrNull()

    @Synchronized
    fun resetFeedErrors() {
        jdbc.update("delete from feed_errors")
    }

    @Synchronized
    fun setFeedError(feedId: Long, error: String) {
        jdbc.update(
            """
            insert into feed_errors (feed_id, error)
            values (?, ?)
            on conflict (feed_id) do update set error = excluded.error
            """.trimIndent(),
            feedId,
            error,
        )
    }

    @Synchronized
    fun getFeedErrors(): Map<Long, String> =
        jdbc.query(
            "select feed_id, error from feed_errors",
        ) { rs, _ ->
            rs.getLong("feed_id") to rs.getString("error")
        }.toMap()

    @Synchronized
    fun setFeedSize(feedId: Long, size: Int) {
        jdbc.update(
            """
            insert into feed_sizes (feed_id, size)
            values (?, ?)
            on conflict (feed_id) do update set size = excluded.size
            """.trimIndent(),
            feedId,
            size,
        )
    }

    @Synchronized
    fun getSettingsValue(key: String): Any? {
        if (key !in SettingsDefaults) {
            return null
        }
        settingRepository?.let { repository ->
            val entity = repository.findById(key).orElse(null) ?: return SettingsDefaults[key]
            if (entity.value.isEmpty()) {
                return null
            }
            return normalizeSetting(key, JsonMapper.readValue<Any>(entity.value))
        }
        val rows = jdbc.query(
            "select val from settings where key = ?",
            { rs, _ -> rs.getBytes("val") },
            key,
        )
        if (rows.isEmpty()) {
            return SettingsDefaults[key]
        }
        val raw = rows.first()
        if (raw.isEmpty()) {
            return null
        }
        return normalizeSetting(key, JsonMapper.readValue<Any>(raw))
    }

    @Synchronized
    fun getSettingsValueInt64(key: String): Long =
        when (val value = getSettingsValue(key)) {
            is Number -> value.toLong()
            else -> 0
        }

    @Synchronized
    fun getSettingsValueString(key: String): String =
        getSettingsValue(key) as? String ?: ""

    @Synchronized
    fun getSettingsValueBool(key: String): Boolean =
        getSettingsValue(key) as? Boolean ?: false

    @Synchronized
    fun getSettings(): Map<String, Any> {
        val result = SettingsDefaults.toMutableMap()
        settingRepository?.let { repository ->
            repository.findAll().forEach { setting ->
                if (setting.key in result) {
                    result[setting.key] = normalizeSetting(setting.key, JsonMapper.readValue<Any?>(setting.value))
                        ?: SettingsDefaults.getValue(setting.key)
                }
            }
            return result
        }
        jdbc.query(
            "select key, val from settings",
        ) { rs ->
            val key = rs.getString("key")
            if (key in result) {
                result[key] = normalizeSetting(key, JsonMapper.readValue<Any?>(rs.getBytes("val"))) ?: SettingsDefaults.getValue(key)
            }
        }
        return result
    }

    @Synchronized
    fun updateSettings(values: Map<String, Any?>): Boolean {
        try {
            for ((key, rawValue) in values) {
                if (key !in SettingsDefaults) {
                    continue
                }
                var value = normalizeSetting(key, rawValue) ?: return false
                if (key == "rsshub_base_url") {
                    value = normalizeRssHubBaseList(value as? String ?: return false)
                }
                val encoded = JsonMapper.writeValueAsBytes(value)
                if (settingRepository != null) {
                    settingRepository.save(SettingEntity(key = key, value = encoded))
                    continue
                }
                jdbc.update(
                    """
                    insert into settings (key, val) values (?, ?)
                    on conflict (key) do update set val = ?
                    """.trimIndent(),
                    key,
                    encoded,
                    encoded,
                )
            }
        } catch (_: RuntimeException) {
            return false
        }
        return true
    }

    @Synchronized
    fun getAuthConfig(): AuthConfig {
        val enabled = getAuthSetting(AuthEnabledKey) as? Boolean ?: false
        val username = (getAuthSetting(AuthUsernameKey) as? String).orEmpty().trim()
        val password = (getAuthSetting(AuthPasswordKey) as? String).orEmpty()
        if (!enabled || username.isEmpty() || password.isEmpty()) {
            return AuthConfig()
        }
        return AuthConfig(enabled = true, username = username, password = password)
    }

    @Synchronized
    fun setAuthConfig(enabled: Boolean, username: String, password: String): Boolean {
        val normalizedUsername = username.trim()
        if (!enabled) {
            settingRepository?.let { repository ->
                repository.deleteAllById(listOf(AuthEnabledKey, AuthUsernameKey, AuthPasswordKey))
                return true
            }
            jdbc.update(
                "delete from settings where key in (?, ?, ?)",
                AuthEnabledKey,
                AuthUsernameKey,
                AuthPasswordKey,
            )
            return true
        }
        if (normalizedUsername.isEmpty() || password.isEmpty()) {
            return false
        }
        settingRepository?.let { repository ->
            return try {
                mapOf(
                    AuthEnabledKey to true,
                    AuthUsernameKey to normalizedUsername,
                    AuthPasswordKey to password,
                ).forEach { (key, value) ->
                    repository.save(SettingEntity(key = key, value = JsonMapper.writeValueAsBytes(value)))
                }
                true
            } catch (_: RuntimeException) {
                false
            }
        }
        dataSource.connection.autoCommit = false
        return try {
            mapOf(
                AuthEnabledKey to true,
                AuthUsernameKey to normalizedUsername,
                AuthPasswordKey to password,
            ).forEach { (key, value) ->
                val encoded = JsonMapper.writeValueAsBytes(value)
                jdbc.update(
                    """
                    insert into settings (key, val) values (?, ?)
                    on conflict (key) do update set val = ?
                    """.trimIndent(),
                    key,
                    encoded,
                    encoded,
                )
            }
            dataSource.connection.commit()
            true
        } catch (_: RuntimeException) {
            dataSource.connection.rollback()
            false
        } finally {
            dataSource.connection.autoCommit = true
        }
    }

    @Synchronized
    fun listHTTPStates(): Map<Long, HTTPState> =
        jdbc.query(
            "select feed_id, last_refreshed, last_modified, etag from http_states",
            httpStateRowMapper(),
        ).associateBy { it.feedId }

    @Synchronized
    fun getHTTPState(feedId: Long): HTTPState? =
        jdbc.query(
            "select feed_id, last_refreshed, last_modified, etag from http_states where feed_id = ?",
            httpStateRowMapper(),
            feedId,
        ).firstOrNull()

    @Synchronized
    fun setHTTPState(feedId: Long, lastModified: String, etag: String) {
        jdbc.update(
            """
            insert into http_states (feed_id, last_modified, etag, last_refreshed)
            values (?, ?, ?, datetime())
            on conflict (feed_id) do update set last_modified = ?, etag = ?, last_refreshed = datetime()
            """.trimIndent(),
            feedId,
            lastModified,
            etag,
            lastModified,
            etag,
        )
    }

    @Synchronized
    fun createItems(items: List<Item>): Boolean {
        val sorted = items.sortedWith(compareBy<Item> { it.date }.thenBy { it.guid })
        val now = sqliteTimestamp(Instant.now())
        // item 写入依赖 SQLite 的冲突更新和 JSON 函数，保留 JDBC 可以避免 ORM 改写导致语义偏差。
        dataSource.connection.autoCommit = false
        return try {
            for (item in sorted) {
                jdbc.update(
                    """
                    insert into items (
                        guid, feed_id, title, link, date,
                        content, media_links,
                        date_arrived, status
                    )
                    values (?, ?, ?, ?, ?, ?, ?, ?, ?)
                    on conflict (feed_id, guid) do update set
                        media_links = case
                            when json_array_length(coalesce(items.media_links, '[]')) = 0
                             and json_array_length(coalesce(excluded.media_links, '[]')) > 0
                            then excluded.media_links
                            else items.media_links
                        end
                    """.trimIndent(),
                    item.guid,
                    item.feedId,
                    item.title,
                    item.link,
                    sqliteTimestamp(item.date),
                    item.content,
                    JsonMapper.writeValueAsString(item.mediaLinks),
                    now,
                    ItemStatus.UNREAD.dbValue,
                )
            }
            dataSource.connection.commit()
            true
        } catch (_: RuntimeException) {
            dataSource.connection.rollback()
            false
        } finally {
            dataSource.connection.autoCommit = true
        }
    }

    @Synchronized
    fun countItems(filter: ItemFilter): Int {
        val predicate = itemListPredicate(filter, newestFirst = false)
        return jdbc.queryForObject(
            "select count(*) from items i where ${predicate.sql}",
            Int::class.java,
            *predicate.args.toTypedArray(),
        ) ?: 0
    }

    @Synchronized
    fun listItems(filter: ItemFilter = ItemFilter(), limit: Int, newestFirst: Boolean, withContent: Boolean): List<Item> {
        val predicate = itemListPredicate(filter, newestFirst)
        var order = if (newestFirst) "date desc, id desc" else "date asc, id asc"
        if (filter.ids != null || filter.sinceId != null) {
            order = "i.id asc"
        }
        if (filter.maxId != null) {
            order = "i.id desc"
        }
        val contentColumn = if (withContent) "i.content" else "'' as content"
        return jdbc.query(
            """
            select i.id, i.guid, i.feed_id, i.title, i.link, i.date, i.status, i.media_links, $contentColumn
            from items i
            where ${predicate.sql}
            order by $order
            limit ?
            """.trimIndent(),
            itemRowMapper(),
            *(predicate.args + limit).toTypedArray(),
        )
    }

    @Synchronized
    fun getItem(id: Long): Item? =
        jdbc.query(
            """
            select i.id, i.guid, i.feed_id, i.title, i.link, i.date, i.status, i.media_links, i.content
            from items i
            where i.id = ?
            """.trimIndent(),
            itemRowMapper(),
            id,
        ).firstOrNull()

    @Synchronized
    fun updateItemStatus(itemId: Long, status: ItemStatus): Boolean =
        jdbc.update("update items set status = ? where id = ?", status.dbValue, itemId) >= 0

    @Synchronized
    fun markItemsRead(filter: MarkFilter): Boolean {
        val predicate = itemListPredicate(
            ItemFilter(
                folderId = filter.folderId,
                feedId = filter.feedId,
                search = filter.search,
                before = filter.before,
            ),
            newestFirst = false,
        )
        return jdbc.update(
            """
            update items as i set status = ?
            where ${predicate.sql} and i.status != ?
            """.trimIndent(),
            *(listOf(ItemStatus.READ.dbValue) + predicate.args + ItemStatus.STARRED.dbValue).toTypedArray(),
        ) >= 0
    }

    @Synchronized
    fun feedStats(): List<FeedStat> =
        jdbc.query(
            """
            select
                feed_id,
                sum(case status when ? then 1 else 0 end) as unread,
                sum(case status when ? then 1 else 0 end) as starred
            from items
            group by feed_id
            """.trimIndent(),
            { rs, _ ->
                FeedStat(
                    feedId = rs.getLong("feed_id"),
                    unreadCount = rs.getLong("unread"),
                    starredCount = rs.getLong("starred"),
                )
            },
            ItemStatus.UNREAD.dbValue,
            ItemStatus.STARRED.dbValue,
        )

    @Synchronized
    fun deleteOldItems() {
        deleteOldItems(Instant.now(), ItemsKeepSize, ItemsKeepDays)
    }

    @Synchronized
    internal fun deleteOldItems(now: Instant, keepSize: Int, keepDays: Long) {
        // 清理策略按 feed 保留最近 N 条，并永远保留星标；这是阅读器历史数据体积控制的核心逻辑。
        val feedLimits = jdbc.query(
            """
            select
                i.feed_id,
                max(coalesce(s.size, 0), ?) as max_items
            from items i
            left outer join feed_sizes s on s.feed_id = i.feed_id
            where status != ?
            group by i.feed_id
            """.trimIndent(),
            { rs, _ -> rs.getLong("feed_id") to rs.getLong("max_items") },
            keepSize,
            ItemStatus.STARRED.dbValue,
        )
        val cutoff = sqliteTimestamp(now.minusSeconds(keepDays * 24 * 60 * 60))
        for ((feedId, limit) in feedLimits) {
            jdbc.update(
                """
                delete from items
                where id in (
                    select i.id
                    from items i
                    where i.feed_id = ? and status != ?
                    order by date desc
                    limit -1 offset ?
                ) and date_arrived < ?
                """.trimIndent(),
                feedId,
                ItemStatus.STARRED.dbValue,
                limit,
                cutoff,
            )
        }
    }

    @Synchronized
    fun syncSearch() {
        // SQLite FTS 使用独立虚表，新增 item 后需要把纯文本内容同步到 search 表。
        val items = jdbc.query(
            """
            select id, title, content
            from items
            where search_rowid is null
            """.trimIndent(),
        ) { rs, _ ->
            Triple(rs.getLong("id"), rs.getString("title").orEmpty(), rs.getString("content").orEmpty())
        }

        for ((id, title, content) in items) {
            val key = org.springframework.jdbc.support.GeneratedKeyHolder()
            jdbc.update({ connection ->
                connection.prepareStatement(
                    "insert into search (title, description, content) values (?, '', ?)",
                    java.sql.Statement.RETURN_GENERATED_KEYS,
                ).apply {
                    setString(1, title)
                    setString(2, org.jsoup.Jsoup.parse(content).text())
                }
            }, key)
            val rowId = key.key?.toLong()
            if (rowId != null) {
                jdbc.update("update items set search_rowid = ? where id = ?", rowId, id)
            }
        }
    }

    @Synchronized
    fun upsertGeneratedRSSSource(key: String, title: String, link: String, description: String): GeneratedRSSSource? {
        val now = sqliteTimestamp(Instant.now())
        return jdbc.query(
            """
            insert into generated_rss_sources (
                key, title, link, description, created_at, updated_at
            )
            values (?, ?, ?, ?, ?, ?)
            on conflict (key) do update set
                title = excluded.title,
                link = excluded.link,
                description = excluded.description,
                updated_at = excluded.updated_at
            returning id, key, title, link, description
            """.trimIndent(),
            generatedRSSSourceRowMapper(),
            key,
            title,
            link,
            description,
            now,
            now,
        ).firstOrNull()
    }

    @Synchronized
    fun getGeneratedRSSSource(key: String): GeneratedRSSSource? =
        jdbc.query(
            """
            select id, key, title, link, description
            from generated_rss_sources
            where key = ?
            """.trimIndent(),
            generatedRSSSourceRowMapper(),
            key,
        ).firstOrNull()

    @Synchronized
    fun upsertGeneratedRSSItem(
        sourceKey: String,
        guid: String,
        title: String,
        link: String,
        content: String,
        publishedAt: Instant,
    ): Boolean {
        val source = getGeneratedRSSSource(sourceKey) ?: return false
        val now = sqliteTimestamp(Instant.now())
        return jdbc.update(
            """
            insert into generated_rss_items (
                source_id, guid, title, link, content, published_at, created_at, updated_at
            )
            values (?, ?, ?, ?, ?, ?, ?, ?)
            on conflict (source_id, guid) do update set
                title = excluded.title,
                link = excluded.link,
                content = excluded.content,
                published_at = excluded.published_at,
                updated_at = excluded.updated_at
            """.trimIndent(),
            source.id,
            guid,
            title,
            link,
            content,
            sqliteTimestamp(publishedAt),
            now,
            now,
        ) >= 0
    }

    @Synchronized
    fun listGeneratedRSSItems(sourceKey: String, limit: Int): List<GeneratedRSSItem> {
        if (limit <= 0) {
            return emptyList()
        }
        return jdbc.query(
            """
            select i.id, i.source_id, i.guid, i.title, i.link, i.content, i.published_at
            from generated_rss_items i
            join generated_rss_sources s on s.id = i.source_id
            where s.key = ?
            order by i.published_at desc, i.id desc
            limit ?
            """.trimIndent(),
            generatedRSSItemRowMapper(),
            sourceKey,
            limit,
        )
    }

    @Synchronized
    fun backupTables(): Map<String, List<Map<String, Any?>>> =
        BackupTableNames.associateWith { backupTable(it) }

    @Synchronized
    fun userVersion(): Int =
        jdbc.queryForObject("pragma user_version", Int::class.java) ?: 0

    private fun migrate() {
        val version = userVersion()
        if (version >= CurrentSchemaVersion) {
            return
        }
        if (version == 0) {
            CurrentSchemaStatements.forEach(jdbc::execute)
            jdbc.execute("pragma user_version = $CurrentSchemaVersion")
            return
        }

        for (nextVersion in (version + 1)..CurrentSchemaVersion) {
            if (nextVersion == 3) {
                jdbc.execute("pragma foreign_keys = off")
            }
            val connection = dataSource.connection
            connection.autoCommit = false
            try {
                MigrationStatements.getValue(nextVersion).forEach(jdbc::execute)
                jdbc.execute("pragma user_version = $nextVersion")
                connection.commit()
            } catch (error: RuntimeException) {
                connection.rollback()
                throw error
            } finally {
                connection.autoCommit = true
                if (nextVersion == 3) {
                    jdbc.execute("pragma foreign_keys = on")
                }
            }
        }
    }

    private fun getAuthSetting(key: String): Any? =
        settingRepository?.findById(key)?.orElse(null)?.let { JsonMapper.readValue<Any?>(it.value) }
            ?: jdbc.query(
            "select val from settings where key = ?",
            { rs, _ -> rs.getBytes("val") },
            key,
        ).firstOrNull()?.let { JsonMapper.readValue<Any?>(it) }

    private fun backupTable(table: String): List<Map<String, Any?>> =
        jdbc.query("select * from $table order by rowid", ResultSetExtractor { rs ->
            val metadata = rs.metaData
            val rows = mutableListOf<Map<String, Any?>>()
            while (rs.next()) {
                rows += (1..metadata.columnCount).associate { index ->
                    val column = metadata.getColumnName(index)
                    column to backupValue(table, column, rs, index)
                }
            }
            rows
        })

    @Synchronized
    override fun close() {
        if (ownsDataSource) {
            dataSource.destroy()
        }
    }

    companion object {
        fun open(path: String): Storage {
            val url = if (path == ":memory:") {
                "jdbc:sqlite::memory:"
            } else if ('?' in path) {
                "jdbc:sqlite:$path"
            } else {
                "jdbc:sqlite:$path"
            }
            val connection = DriverManager.getConnection(url)
            return Storage(SingleConnectionDataSource(connection, true))
        }
    }
}

private fun feedRowMapper() = { rs: java.sql.ResultSet, _: Int ->
    val folderId = rs.getLong("folder_id")
    val folderIdWasNull = rs.wasNull()
    Feed(
        id = rs.getLong("id"),
        folderId = if (folderIdWasNull) null else folderId,
        title = rs.getString("title"),
        description = rs.getString("description").orEmpty(),
        link = rs.getString("link").orEmpty(),
        feedLink = rs.getString("feed_link"),
        contentSelector = rs.getString("content_selector"),
        contentMode = rs.getString("content_mode"),
        iconUrl = rs.getString("icon_url"),
    )
}

private fun FolderEntity.toModel(): Folder =
    Folder(
        id = id ?: 0,
        title = title,
        isExpanded = isExpanded,
    )

private fun FeedEntity.toModel(): Feed =
    Feed(
        id = id ?: 0,
        folderId = folderId,
        title = title,
        description = description.orEmpty(),
        link = link.orEmpty(),
        feedLink = feedLink,
        contentSelector = contentSelector,
        contentMode = contentMode,
        iconUrl = iconUrl,
    )

private fun httpStateRowMapper() = { rs: java.sql.ResultSet, _: Int ->
    HTTPState(
        feedId = rs.getLong("feed_id"),
        lastRefreshed = parseSqliteInstant(rs.getString("last_refreshed")),
        lastModified = rs.getString("last_modified"),
        etag = rs.getString("etag"),
    )
}

private data class SqlPredicate(
    val sql: String,
    val args: List<Any>,
)

private fun itemListPredicate(filter: ItemFilter, newestFirst: Boolean): SqlPredicate {
    val conditions = mutableListOf<String>()
    val args = mutableListOf<Any>()
    if (filter.folderId != null) {
        conditions += "i.feed_id in (select id from feeds where folder_id = ?)"
        args += filter.folderId
    }
    if (filter.feedId != null) {
        conditions += "i.feed_id = ?"
        args += filter.feedId
    }
    if (filter.status != null) {
        conditions += "i.status = ?"
        args += filter.status.dbValue
    }
    if (!filter.search.isNullOrBlank()) {
        val query = filter.search.split(Regex("\\s+")).joinToString(" ") { "$it*" }
        conditions += "i.search_rowid in (select rowid from search where search match ?)"
        args += query
    }
    if (filter.after != null) {
        val compare = if (newestFirst) "<" else ">"
        conditions += "(i.date, i.id) $compare (select date, id from items where id = ?)"
        args += filter.after
    }
    if (!filter.ids.isNullOrEmpty()) {
        conditions += "i.id in (${filter.ids.joinToString(",") { "?" }})"
        args.addAll(filter.ids)
    }
    if (filter.sinceId != null) {
        conditions += "i.id > ?"
        args += filter.sinceId
    }
    if (filter.maxId != null) {
        conditions += "i.id < ?"
        args += filter.maxId
    }
    if (filter.before != null) {
        conditions += "i.date < ?"
        args += sqliteTimestamp(filter.before)
    }
    return SqlPredicate(
        sql = conditions.takeIf { it.isNotEmpty() }?.joinToString(" and ") ?: "1",
        args = args,
    )
}

private fun itemRowMapper() = { rs: java.sql.ResultSet, _: Int ->
    val mediaLinksJson = rs.getString("media_links")
    Item(
        id = rs.getLong("id"),
        guid = rs.getString("guid"),
        feedId = rs.getLong("feed_id"),
        title = rs.getString("title").orEmpty(),
        link = rs.getString("link").orEmpty(),
        date = parseSqliteInstant(rs.getString("date")),
        status = itemStatusFromDb(rs.getInt("status")),
        mediaLinks = if (mediaLinksJson.isNullOrBlank()) emptyList() else JsonMapper.readValue(mediaLinksJson),
        content = rs.getString("content").orEmpty(),
    )
}

private fun itemStatusFromDb(value: Int): ItemStatus =
    ItemStatus.entries.firstOrNull { it.dbValue == value } ?: ItemStatus.UNREAD

private fun backupValue(table: String, column: String, rs: ResultSet, index: Int): Any? {
    val value = rs.getObject(index) ?: return null
    if (table == "settings" && column == "val") {
        val bytes = rs.getBytes(index)
        return runCatching { JsonMapper.readValue<Any?>(bytes) }.getOrDefault(value)
    }
    if (value is ByteArray) {
        return runCatching { value.toString(Charsets.UTF_8) }.getOrDefault(value)
    }
    return value
}

private fun generatedRSSSourceRowMapper() = { rs: java.sql.ResultSet, _: Int ->
    GeneratedRSSSource(
        id = rs.getLong("id"),
        key = rs.getString("key"),
        title = rs.getString("title"),
        link = rs.getString("link"),
        description = rs.getString("description"),
    )
}

private fun generatedRSSItemRowMapper() = { rs: java.sql.ResultSet, _: Int ->
    GeneratedRSSItem(
        id = rs.getLong("id"),
        sourceId = rs.getLong("source_id"),
        guid = rs.getString("guid"),
        title = rs.getString("title"),
        link = rs.getString("link"),
        content = rs.getString("content"),
        publishedAt = parseSqliteInstant(rs.getString("published_at")),
    )
}

private val SettingsDefaults: Map<String, Any> = linkedMapOf(
    "filter" to "",
    "feed" to "",
    "feed_list_width" to 0,
    "item_list_width" to 0,
    "sort_newest_first" to true,
    "theme_name" to "light",
    "theme_font" to "lxgw-wenkai",
    "theme_size" to 1,
    "refresh_rate" to 0,
    "rsshub_base_url" to "",
    "toolbar_display" to "text",
    "backup_enabled" to false,
)

private fun normalizeSetting(key: String, value: Any?): Any? {
    if (key != "theme_font") {
        return value
    }
    return if (value == "maple-mono-nf-cn") value else "lxgw-wenkai"
}

private fun normalizeRssHubBaseList(raw: String): String {
    val seen = mutableSetOf<String>()
    val lines = mutableListOf<String>()
    for (originalLine in raw.lines()) {
        var line = originalLine.trim()
        if (line.isEmpty()) {
            continue
        }
        var disabled = false
        if (line.startsWith("#")) {
            disabled = true
            line = line.removePrefix("#").trim()
        }
        val normalized = normalizeRssHubBase(line)
        require(normalized.isNotEmpty()) { "RSSHub base URL must not be empty" }
        if (seen.add(normalized)) {
            lines += if (disabled) "#$normalized" else normalized
        }
    }
    return lines.joinToString("\n")
}

private fun normalizeRssHubBase(raw: String): String {
    val trimmed = raw.trim()
    if (trimmed.isEmpty()) {
        return ""
    }
    val uri = java.net.URI(trimmed)
    require(uri.scheme == "http" || uri.scheme == "https") { "RSSHub base URL must use http or https" }
    require(!uri.host.isNullOrBlank()) { "RSSHub base URL must include a host" }
    val path = uri.path.orEmpty().trimEnd('/')
    return java.net.URI(uri.scheme, uri.userInfo, uri.host, uri.port, path, null, null).toString()
}

private fun parseSqliteInstant(value: String): Instant {
    val normalized = value.trim().replace(' ', 'T')
    return Instant.parse(if (normalized.endsWith("Z")) normalized else "${normalized}Z")
}

private fun sqliteTimestamp(value: Instant): String =
    DateTimeFormatter.ISO_INSTANT.format(value).removeSuffix("Z").replace('T', ' ')

private val CurrentSchemaStatements = listOf(
    """
    create table if not exists folders (
     id             integer primary key autoincrement,
     title          text not null,
     is_expanded    boolean not null default false
    )
    """,
    "create unique index if not exists idx_folder_title on folders(title)",
    """
    create table if not exists feeds (
     id               integer primary key autoincrement,
     folder_id        references folders(id) on delete set null,
     title            text not null,
     description      text,
     link             text,
     feed_link        text not null,
     content_selector text not null default '',
     icon_url         text not null default '',
     content_mode     text not null default 'normal'
    )
    """,
    "create index if not exists idx_feed_folder_id on feeds(folder_id)",
    "create unique index if not exists idx_feed_feed_link on feeds(feed_link)",
    """
    create table if not exists items (
     id             integer primary key autoincrement,
     guid           string not null,
     feed_id        references feeds(id) on delete cascade,
     title          text,
     link           text,
     description    text,
     content        text,
     author         text,
     date           datetime,
     date_updated   datetime,
     date_arrived   datetime,
     status         integer,
     search_rowid   integer,
     media_links    json
    )
    """,
    "create index if not exists idx_item_feed_id on items(feed_id)",
    "create index if not exists idx_item_search_rowid on items(search_rowid)",
    "create unique index if not exists idx_item_guid on items(feed_id, guid)",
    "create index if not exists idx_item__date_id_status on items(date,id,status)",
    """
    create table if not exists settings (
     key            string primary key,
     val            blob
    )
    """,
    "create virtual table if not exists search using fts4(title, description, content)",
    """
    create trigger if not exists del_item_search after delete on items begin
      delete from search where rowid = old.search_rowid;
    end
    """,
    """
    create table if not exists http_states (
     feed_id        references feeds(id) on delete cascade unique,
     last_refreshed datetime not null,
     last_modified  string not null,
     etag           string not null
    )
    """,
    """
    create table if not exists feed_errors (
     feed_id        references feeds(id) on delete cascade unique,
     error          string
    )
    """,
    """
    create table if not exists feed_sizes (
     feed_id        references feeds(id) on delete cascade unique,
     size           integer not null default 0
    )
    """,
    """
    create table if not exists generated_rss_sources (
     id             integer primary key autoincrement,
     key            text not null unique,
     title          text not null,
     link           text not null,
     description    text not null,
     created_at     datetime not null,
     updated_at     datetime not null
    )
    """,
    """
    create table if not exists generated_rss_items (
     id             integer primary key autoincrement,
     source_id      references generated_rss_sources(id) on delete cascade,
     guid           text not null,
     title          text not null,
     link           text not null,
     content        text not null,
     published_at   datetime not null,
     created_at     datetime not null,
     updated_at     datetime not null,
     unique(source_id, guid)
    )
    """,
    """
    create index if not exists idx_generated_rss_items_source_published
    on generated_rss_items(source_id, published_at desc, id desc)
    """,
).map { it.trimIndent() }

private val MigrationStatements: Map<Int, List<String>> = mapOf(
    1 to listOf(
        """
        create table if not exists folders (
         id             integer primary key autoincrement,
         title          text not null,
         is_expanded    boolean not null default false
        )
        """,
        "create unique index if not exists idx_folder_title on folders(title)",
        """
        create table if not exists feeds (
         id             integer primary key autoincrement,
         folder_id      references folders(id),
         title          text not null,
         description    text,
         link           text,
         feed_link      text not null,
         icon           blob
        )
        """,
        "create index if not exists idx_feed_folder_id on feeds(folder_id)",
        "create unique index if not exists idx_feed_feed_link on feeds(feed_link)",
        """
        create table if not exists items (
         id             integer primary key autoincrement,
         guid           string not null,
         feed_id        references feeds(id),
         title          text,
         link           text,
         description    text,
         content        text,
         author         text,
         date           datetime,
         date_updated   datetime,
         date_arrived   datetime,
         status         integer,
         image          text,
         search_rowid   integer
        )
        """,
        "create index if not exists idx_item_feed_id on items(feed_id)",
        "create index if not exists idx_item_status on items(status)",
        "create index if not exists idx_item_search_rowid on items(search_rowid)",
        "create unique index if not exists idx_item_guid on items(feed_id, guid)",
        """
        create table if not exists settings (
         key            string primary key,
         val            blob
        )
        """,
        "create virtual table if not exists search using fts4(title, description, content)",
        """
        create trigger if not exists del_item_search after delete on items begin
          delete from search where rowid = old.search_rowid;
        end
        """,
    ),
    2 to listOf(
        """
        create table if not exists http_states (
         feed_id        references feeds(id) unique,
         last_refreshed datetime not null,
         last_modified  string not null,
         etag           string not null
        )
        """,
        """
        create table if not exists feed_errors (
         feed_id        references feeds(id) unique,
         error          string
        )
        """,
    ),
    3 to listOf(
        """
        create table if not exists new_feeds (
         id             integer primary key autoincrement,
         folder_id      references folders(id) on delete set null,
         title          text not null,
         description    text,
         link           text,
         feed_link      text not null,
         icon           blob
        )
        """,
        """
        create table if not exists new_items (
         id             integer primary key autoincrement,
         guid           string not null,
         feed_id        references feeds(id) on delete cascade,
         title          text,
         link           text,
         description    text,
         content        text,
         author         text,
         date           datetime,
         date_updated   datetime,
         date_arrived   datetime,
         status         integer,
         image          text,
         search_rowid   integer
        )
        """,
        """
        create table if not exists new_http_states (
         feed_id        references feeds(id) on delete cascade unique,
         last_refreshed datetime not null,
         last_modified  string not null,
         etag           string not null
        )
        """,
        """
        create table if not exists new_feed_errors (
         feed_id        references feeds(id) on delete cascade unique,
         error          string
        )
        """,
        "insert into new_feeds select * from feeds",
        "insert into new_items select * from items",
        "insert into new_http_states select * from http_states",
        "insert into new_feed_errors select * from feed_errors",
        "drop table feeds",
        "drop table items",
        "drop table http_states",
        "drop table feed_errors",
        "alter table new_feeds rename to feeds",
        "alter table new_items rename to items",
        "alter table new_http_states rename to http_states",
        "alter table new_feed_errors rename to feed_errors",
        "create index if not exists idx_feed_folder_id on feeds(folder_id)",
        "create unique index if not exists idx_feed_feed_link on feeds(feed_link)",
        "create index if not exists idx_item_feed_id on items(feed_id)",
        "create index if not exists idx_item_status on items(status)",
        "create index if not exists idx_item_search_rowid on items(search_rowid)",
        "create unique index if not exists idx_item_guid on items(feed_id, guid)",
        """
        create trigger if not exists del_item_search after delete on items begin
          delete from search where rowid = old.search_rowid;
        end
        """,
        "pragma foreign_key_check",
    ),
    4 to listOf("alter table items add column podcast_url text"),
    5 to listOf("update items set content = description where length(content) = 0 or content is null"),
    6 to listOf("update items set date = 0 where date is null"),
    7 to listOf(
        """
        create table if not exists feed_sizes (
         feed_id        references feeds(id) on delete cascade unique,
         size           integer not null default 0
        )
        """,
    ),
    8 to listOf(
        "update items set date_arrived = strftime('%Y-%m-%d %H:%M:%f', date_arrived)",
        "update items set date = strftime('%Y-%m-%d %H:%M:%f', date)",
    ),
    9 to listOf(
        "drop index if exists idx_item_status",
        "create index if not exists idx_item__date_id_status on items(date,id,status)",
    ),
    10 to listOf(
        "alter table items add column media_links json",
        """
        update items set media_links = case
          when coalesce(image, '') != '' and coalesce(podcast_url, '') != ''
          then json_array(json_object('type', 'image', 'url', image), json_object('type', 'audio', 'url', podcast_url))
          when coalesce(image, '') != ''
          then json_array(json_object('type', 'image', 'url', image))
          when coalesce(podcast_url, '') != ''
          then json_array(json_object('type', 'audio', 'url', podcast_url))
          else null
        end
        """,
        "alter table items drop column image",
        "alter table items drop column podcast_url",
    ),
    11 to listOf("alter table feeds add column content_selector text not null default ''"),
    12 to listOf(
        "alter table feeds add column icon_url text not null default ''",
        "alter table feeds drop column icon",
    ),
    13 to listOf("alter table feeds add column content_mode text not null default 'normal'"),
    14 to listOf(
        """
        create table if not exists generated_rss_sources (
         id             integer primary key autoincrement,
         key            text not null unique,
         title          text not null,
         link           text not null,
         description    text not null,
         created_at     datetime not null,
         updated_at     datetime not null
        )
        """,
        """
        create table if not exists generated_rss_items (
         id             integer primary key autoincrement,
         source_id      references generated_rss_sources(id) on delete cascade,
         guid           text not null,
         title          text not null,
         link           text not null,
         content        text not null,
         published_at   datetime not null,
         created_at     datetime not null,
         updated_at     datetime not null,
         unique(source_id, guid)
        )
        """,
        "create index if not exists idx_generated_rss_items_source_published on generated_rss_items(source_id, published_at desc, id desc)",
    ),
).mapValues { (_, statements) -> statements.map { it.trimIndent() } }
