package jarvay.workpaper.data.rule

import androidx.annotation.WorkerThread
import androidx.room.withTransaction
import jarvay.workpaper.data.AppDatabase
import kotlinx.coroutines.flow.Flow
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class RuleRepository @Inject constructor(
    private val ruleDao: RuleDao,
) {

    @Inject
    lateinit var appDatabase: AppDatabase

    @Inject
    lateinit var ruleAlbumRelationDao: RuleAlbumRelationDao

    val allRules = ruleDao.findAllFlow()

    suspend fun findRuleById(ruleId: Long): RuleWithRelation? {
        return ruleDao.findById(ruleId)
    }

    fun findRuleByIdFlow(ruleId: Long): Flow<RuleWithRelation?> {
        return ruleDao.findFlowById(ruleId)
    }

    suspend fun isAlbumUsing(albumId: Long) = ruleAlbumRelationDao.exists(albumId)

    @WorkerThread
    suspend fun insert(item: Rule) {
        appDatabase.withTransaction {
            val ruleId = ruleDao.insert(item)

            val ruleAlbumRelations = item.albumIds.map {
                RuleAlbumRelation(
                    ruleId = ruleId,
                    albumId = it
                )
            }

            ruleAlbumRelationDao.insert(ruleAlbumRelations)
        }
    }

    @WorkerThread
    suspend fun update(item: Rule) {
        appDatabase.withTransaction {
            ruleDao.update(item)
            ruleAlbumRelationDao.deleteByRuleId(item.ruleId)

            val ruleAlbumRelations = item.albumIds.map {
                RuleAlbumRelation(
                    ruleId = item.ruleId,
                    albumId = it
                )
            }

            ruleAlbumRelationDao.insert(ruleAlbumRelations)
        }
    }

    @WorkerThread
    suspend fun delete(item: Rule) {
        appDatabase.withTransaction {
            ruleDao.delete(item)

            ruleAlbumRelationDao.deleteByRuleId(item.ruleId)
        }
    }

    suspend fun exists(startHour: Int, startMinute: Int, days: List<Int>, ruleId: Long? = null): Boolean {
        return ruleDao.findAll().find {
            it.rule.days.any { d -> days.contains(d) }
                    && it.rule.startHour == startHour
                    && it.rule.startMinute == startMinute
                    && (ruleId == null || (it.rule.ruleId != ruleId))
        } != null
    }
}