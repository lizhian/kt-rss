package yarr.mapper

import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Modifying
import org.springframework.data.jpa.repository.Query
import org.springframework.data.repository.query.Param
import org.springframework.transaction.annotation.Transactional
import yarr.pojo.FeedEntity
import yarr.pojo.FolderEntity
import yarr.pojo.SettingEntity

interface FolderRepository : JpaRepository<FolderEntity, Long> {
    fun findByTitle(title: String): FolderEntity?

    @Query("select f from FolderEntity f order by lower(f.title)")
    fun findAllOrdered(): List<FolderEntity>
}

interface FeedRepository : JpaRepository<FeedEntity, Long> {
    fun findByFeedLink(feedLink: String): FeedEntity?

    @Query("select f from FeedEntity f order by lower(f.title)")
    fun findAllOrdered(): List<FeedEntity>

    fun findByIconUrl(iconUrl: String): List<FeedEntity>

    @Transactional
    @Modifying
    @Query("delete from FeedEntity f where f.id = :id")
    fun deleteByIdReturningCount(@Param("id") id: Long): Int
}

interface SettingRepository : JpaRepository<SettingEntity, String>
