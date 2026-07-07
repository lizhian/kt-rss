package yarr.pojo

data class GeneratedRSSSourceConfig(
    val key: String,
    val title: String,
    val link: String,
    val description: String,
)

val BilibiliTopSource = GeneratedRSSSourceConfig(
    key = "bilibili_top",
    title = "B站全站热榜",
    link = "rsshub://bilibili/ranking/0",
    description = "B站全站热榜小时快照",
)

val BilibiliZhishiSource = GeneratedRSSSourceConfig(
    key = "bilibili_zhishi",
    title = "B站知识榜",
    link = "rsshub://bilibili/ranking/knowledge",
    description = "B站知识榜小时快照",
)

val BilibiliHotSource = GeneratedRSSSourceConfig(
    key = "bilibili_hot",
    title = "B站热门榜",
    link = "rsshub://bilibili/popular/all",
    description = "B站热门榜小时快照",
)
