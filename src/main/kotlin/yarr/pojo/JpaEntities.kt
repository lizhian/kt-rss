package yarr.pojo

import jakarta.persistence.Column
import jakarta.persistence.Entity
import jakarta.persistence.GeneratedValue
import jakarta.persistence.GenerationType
import jakarta.persistence.Id
import jakarta.persistence.Lob
import jakarta.persistence.Table

@Entity
@Table(name = "folders")
class FolderEntity(
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    var id: Long? = null,

    @Column(nullable = false, unique = true)
    var title: String = "",

    @Column(name = "is_expanded", nullable = false)
    var isExpanded: Boolean = false,
)

@Entity
@Table(name = "feeds")
class FeedEntity(
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    var id: Long? = null,

    @Column(name = "folder_id")
    var folderId: Long? = null,

    @Column(nullable = false)
    var title: String = "",

    @Column
    var description: String? = "",

    @Column
    var link: String? = "",

    @Column(name = "feed_link", nullable = false, unique = true)
    var feedLink: String = "",

    @Column(name = "content_selector", nullable = false)
    var contentSelector: String = "",

    @Column(name = "content_mode", nullable = false)
    var contentMode: String = FeedContentModeNormal,

    @Column(name = "icon_url", nullable = false)
    var iconUrl: String = "",
)

@Entity
@Table(name = "settings")
class SettingEntity(
    @Id
    @Column(name = "key")
    var key: String = "",

    @Lob
    @Column(name = "val")
    var value: ByteArray = byteArrayOf(),
)
