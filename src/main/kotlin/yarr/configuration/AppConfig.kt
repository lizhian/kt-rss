package yarr.configuration

import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.core.env.Environment
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean
import org.springframework.jdbc.datasource.SingleConnectionDataSource
import yarr.service.BackupService
import yarr.service.BilibiliTopService
import yarr.service.FeedRefreshService
import yarr.controller.HttpPageFetcher
import yarr.controller.PageFetcher
import yarr.job.RuntimeScheduler
import yarr.mapper.FeedRepository
import yarr.mapper.FolderRepository
import yarr.mapper.SettingRepository
import yarr.mapper.Storage
import java.sql.DriverManager

@Configuration
class AppConfig(
    private val environment: Environment,
) {
    @Bean(destroyMethod = "destroy")
    fun dataSource(): SingleConnectionDataSource {
        val path = dbPath()
        val url = if (path == ":memory:") "jdbc:sqlite::memory:" else "jdbc:sqlite:$path"
        return SingleConnectionDataSource(DriverManager.getConnection(url), true)
    }

    @Bean(destroyMethod = "close")
    fun storage(
        dataSource: SingleConnectionDataSource,
        folderRepository: FolderRepository,
        feedRepository: FeedRepository,
        settingRepository: SettingRepository,
    ): Storage =
        Storage(
            dataSource = dataSource,
            folderRepository = folderRepository,
            feedRepository = feedRepository,
            settingRepository = settingRepository,
            ownsDataSource = false,
        )

    @Bean
    fun backupService(storage: Storage): BackupService = BackupService(storage, dbPath())

    @Bean(destroyMethod = "close")
    fun feedRefreshService(storage: Storage): FeedRefreshService = FeedRefreshService(storage)

    @Bean
    fun bilibiliTopService(storage: Storage): BilibiliTopService = BilibiliTopService(storage)

    @Bean
    fun pageFetcher(): PageFetcher = HttpPageFetcher()

    @Bean
    @ConditionalOnMissingBean(RuntimeScheduler::class)
    fun runtimeScheduler(): RuntimeScheduler = object : RuntimeScheduler {
        override fun setRefreshRate(minutes: Long) = Unit
        override fun startBackupScheduler() = Unit
    }

    private fun dbPath(): String =
        environment.getProperty("yarr.db")
            ?: System.getenv("YARR_DB")?.takeIf { it.isNotBlank() }
            ?: "storage.db"
}
