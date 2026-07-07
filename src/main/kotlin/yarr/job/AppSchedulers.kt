package yarr.job

import org.springframework.boot.context.event.ApplicationReadyEvent
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty
import org.springframework.context.event.EventListener
import org.springframework.stereotype.Component
import yarr.service.BackupService
import yarr.service.BilibiliTopService
import yarr.service.FeedRefreshService
import yarr.mapper.Storage
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit

interface RuntimeScheduler {
    fun setRefreshRate(minutes: Long)
    fun startBackupScheduler()
}

@Component
@ConditionalOnProperty(name = ["yarr.schedulers.enabled"], havingValue = "true", matchIfMissing = true)
class AppSchedulers(
    private val storage: Storage,
    private val feedRefreshService: FeedRefreshService,
    private val backupService: BackupService,
    private val bilibiliTopService: BilibiliTopService,
) : RuntimeScheduler, AutoCloseable {
    private val executor: ScheduledExecutorService = Executors.newScheduledThreadPool(3)
    private var refreshFuture: ScheduledFuture<*>? = null
    private var backupFuture: ScheduledFuture<*>? = null

    @EventListener(ApplicationReadyEvent::class)
    fun start() {
        // 启动后按用户设置恢复后台任务；设置为 0 的刷新频率表示关闭定时拉取。
        val backupEnabled = storage.getSettingsValueBool("backup_enabled")
        val refreshRate = storage.getSettingsValueInt64("refresh_rate")
        if (backupEnabled) {
            startBackupScheduler()
        }
        setRefreshRate(refreshRate)
        feedRefreshService.refreshFeedIconUrls()
        executor.scheduleAtFixedRate({ storage.deleteOldItems() }, 1, 24, TimeUnit.HOURS)
        executor.scheduleAtFixedRate({ bilibiliTopService.refreshAll() }, 1, 1, TimeUnit.HOURS)
    }

    override fun setRefreshRate(minutes: Long) {
        refreshFuture?.cancel(false)
        refreshFuture = null
        feedRefreshService.checkRSSHubAvailability()
        if (minutes <= 0) {
            return
        }
        feedRefreshService.refreshFeeds()
        refreshFuture = executor.scheduleAtFixedRate(
            { feedRefreshService.refreshFeeds() },
            minutes,
            minutes,
            TimeUnit.MINUTES,
        )
    }

    override fun startBackupScheduler() {
        if (backupFuture != null) {
            return
        }
        backupFuture = executor.scheduleAtFixedRate({ runCatching { backupService.run() } }, 24, 24, TimeUnit.HOURS)
    }

    override fun close() {
        executor.shutdownNow()
    }
}
