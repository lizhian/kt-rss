package yarr.parser

import java.time.Instant

data class Feed(
    var title: String = "",
    var siteUrl: String = "",
    var imageUrl: String = "",
    val items: MutableList<Item> = mutableListOf(),
)

data class Item(
    var guid: String = "",
    var date: Instant? = null,
    var url: String = "",
    var title: String = "",
    var author: String = "",
    var content: String = "",
    var mediaLinks: MutableList<MediaLink> = mutableListOf(),
)

data class MediaLink(
    val url: String,
    val type: String,
    val description: String = "",
)
