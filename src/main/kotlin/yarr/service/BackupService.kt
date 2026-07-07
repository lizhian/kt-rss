package yarr.service

import com.fasterxml.jackson.databind.ObjectMapper
import com.fasterxml.jackson.databind.SerializationFeature
import com.fasterxml.jackson.module.kotlin.jacksonObjectMapper
import yarr.opml.OpmlFeed
import yarr.opml.OpmlFolder
import yarr.mapper.Storage
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.time.OffsetDateTime
import java.time.format.DateTimeFormatter
import kotlin.io.path.createDirectories
import kotlin.io.path.name
import kotlin.io.path.writeBytes

const val BackupOPMLFile = "subscriptions.opml"
const val BackupJSONFile = "tables.json"

data class BackupResult(
    val path: String,
    val feed_count: Int,
    val table_counts: Map<String, Int>,
)

data class BackupPayload(
    val version: Int,
    val created_at: String,
    val tables: Map<String, List<Map<String, Any?>>>,
)

class BackupService(
    private val storage: Storage,
    private val dbPath: String,
    private val now: () -> OffsetDateTime = OffsetDateTime::now,
    private val objectMapper: ObjectMapper = jacksonObjectMapper().enable(SerializationFeature.INDENT_OUTPUT),
) {
    fun run(): BackupResult {
        val current = now()
        val dir = backupDir(dbPath, current).also { it.createDirectories() }
        val tables = storage.backupTables()
        val payload = BackupPayload(
            version = 1,
            created_at = current.format(DateTimeFormatter.ISO_OFFSET_DATE_TIME),
            tables = tables,
        )

        writeFileAtomic(dir.resolve(BackupOPMLFile), buildOpml(storage).toOpml().toByteArray(Charsets.UTF_8))
        writeFileAtomic(dir.resolve(BackupJSONFile), objectMapper.writeValueAsBytes(payload) + byteArrayOf('\n'.code.toByte()))

        val tableCounts = tables.mapValues { it.value.size }
        return BackupResult(
            path = dir.toString(),
            feed_count = tableCounts["feeds"] ?: 0,
            table_counts = tableCounts,
        )
    }
}

fun buildOpml(storage: Storage): OpmlFolder {
    val feedsByFolder = storage.listFeeds().filter { it.folderId != null }.groupBy { it.folderId }
    val rootFeeds = storage.listFeeds().filter { it.folderId == null }.map {
        OpmlFeed(title = it.title, feedUrl = it.feedLink, siteUrl = it.link, contentSelector = it.contentSelector, iconUrl = it.iconUrl)
    }
    val folders = storage.listFolders().mapNotNull { folder ->
        val feeds = feedsByFolder[folder.id].orEmpty()
        if (feeds.isEmpty()) {
            null
        } else {
            OpmlFolder(
                title = folder.title,
                feeds = feeds.map {
                    OpmlFeed(title = it.title, feedUrl = it.feedLink, siteUrl = it.link, contentSelector = it.contentSelector, iconUrl = it.iconUrl)
                },
            )
        }
    }
    return OpmlFolder(folders = folders, feeds = rootFeeds)
}

fun backupDBPath(dbPath: String): Path {
    val original = dbPath
    var path = dbPath.substringBefore('?')
    require(path.isNotBlank() && path != ":memory:" && !path.startsWith("file::memory:")) {
        "cannot back up database path $original"
    }
    if (path.startsWith("file:")) {
        path = path.removePrefix("file:")
    }
    require(path.isNotBlank() && path != ":memory:") { "cannot back up database path $path" }
    return Path.of(path).normalize()
}

fun backupDir(dbPath: String, now: OffsetDateTime): Path {
    val path = backupDBPath(dbPath)
    val parent = path.parent ?: Path.of("").toAbsolutePath()
    return parent.resolve("backups").resolve(now.toLocalDate().toString())
}

private fun writeFileAtomic(path: Path, data: ByteArray) {
    val tmp = Files.createTempFile(path.parent, ".${path.name}.tmp-", "")
    try {
        tmp.writeBytes(data)
        Files.move(tmp, path, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
    } finally {
        Files.deleteIfExists(tmp)
    }
}
