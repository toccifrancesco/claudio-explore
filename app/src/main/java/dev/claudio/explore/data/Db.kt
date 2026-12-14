package dev.claudio.explore.data

import android.content.Context
import androidx.room.AutoMigration
import androidx.room.ColumnInfo
import androidx.room.Dao
import androidx.room.Database
import androidx.room.Entity
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.Transaction
import androidx.room.Update
import kotlinx.coroutines.flow.Flow

@Entity(tableName = "ops")
data class OpEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val kind: String,
    val mode: String?,
    val state: String,
    val part: String?,
    val startedAt: Long,
    val label: String,
)

@Entity(tableName = "op_entries", primaryKeys = ["opId", "idx"])
data class OpEntryEntity(val opId: Long, val idx: Int, val src: String, val dstDir: String)

@Entity(tableName = "op_choices", primaryKeys = ["opId", "src"])
data class OpChoiceEntity(val opId: Long, val src: String, val choice: String)

@Entity(tableName = "steps")
data class StepEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val opId: Long,
    val kind: String,
    val fromPath: String,
    val toPath: String,
    val extra: String,
)

@Entity(tableName = "trash")
data class TrashEntity(
    @PrimaryKey val id: String,
    val volumeId: String,
    val originalPath: String,
    val trashPath: String,
    val trashedAt: Long,
    val isDir: Boolean,
    val size: Long,
)

/** A pinned folder: [scope] is "merged" or a USB volume id; [rel] the folder inside it. */
@Entity(tableName = "pins", primaryKeys = ["scope", "rel"])
data class PinEntity(val scope: String, val rel: String, val position: Int)

/** A folder's own view options (sort, grid, hidden files), until the next global change. */
@Entity(tableName = "folder_views", primaryKeys = ["scope", "rel"])
data class FolderViewEntity(val scope: String, val rel: String, val options: String)

/** An item waiting in the move batch, or on the copy clipboard. */
@Entity(tableName = "basket", primaryKeys = ["list", "path"])
data class BasketEntity(val list: String, val path: String, val addedAt: Long)

/** A saved macro: its script is the source of truth; the graphical editor reads and writes it. */
@Entity(tableName = "macros")
data class MacroEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val name: String,
    val icon: String,
    val script: String,
    val position: Int,
    val updatedAt: Long,
    /** The user's own words for what it does; empty means "describe it from the script". */
    @ColumnInfo(defaultValue = "") val description: String = "",
    /** When it runs on its own, one trigger per line ([dev.claudio.explore.macro.Triggers]); empty = only by hand. */
    @ColumnInfo(defaultValue = "") val triggers: String = "",
)

/** One run of a macro; RUNNING after a crash means "put back or keep?". */
@Entity(tableName = "macro_runs")
data class MacroRunEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val macroId: Long,
    val name: String,
    val state: String,
    val startedAt: Long,
)

/** The engine operations a run started, in order. */
@Entity(tableName = "macro_run_ops", primaryKeys = ["runId", "opId"])
data class MacroRunOpEntity(val runId: Long, val opId: Long)

@Dao
interface MacroDao {
    @Query("SELECT * FROM macros ORDER BY position, id") fun observe(): Flow<List<MacroEntity>>
    @Query("SELECT * FROM macros WHERE id = :id") suspend fun get(id: Long): MacroEntity?
    @Query("SELECT * FROM macros WHERE triggers != '' ORDER BY position, id") suspend fun triggered(): List<MacroEntity>
    @Query("SELECT COALESCE(MAX(position), -1) + 1 FROM macros") suspend fun nextPosition(): Int
    @Insert suspend fun insert(m: MacroEntity): Long
    @Update suspend fun update(m: MacroEntity)
    @Query("DELETE FROM macros WHERE id = :id") suspend fun delete(id: Long)

    @Insert fun insertRun(r: MacroRunEntity): Long
    @Query("UPDATE macro_runs SET state = :state WHERE id = :id") fun setRunState(id: Long, state: String)
    @Query("SELECT * FROM macro_runs WHERE id = :id") fun run(id: Long): MacroRunEntity?
    @Query("SELECT * FROM macro_runs WHERE state = 'RUNNING' ORDER BY id") fun unfinishedRuns(): List<MacroRunEntity>
    @Query("SELECT * FROM macro_runs WHERE state = 'RUNNING' ORDER BY id") fun observeUnfinished(): Flow<List<MacroRunEntity>>
    @Insert(onConflict = OnConflictStrategy.IGNORE) fun insertRunOp(o: MacroRunOpEntity)
    @Query("SELECT opId FROM macro_run_ops WHERE runId = :runId ORDER BY opId") fun runOps(runId: Long): List<Long>
    @Query("DELETE FROM macro_run_ops WHERE runId IN (SELECT id FROM macro_runs WHERE state != 'RUNNING' AND startedAt < :before)")
    fun pruneRunOps(before: Long)
    @Query("DELETE FROM macro_runs WHERE state != 'RUNNING' AND startedAt < :before") fun pruneRuns(before: Long)
}

@Dao
interface OpDao {
    @Insert fun insertOp(op: OpEntity): Long
    @Insert fun insertEntries(entries: List<OpEntryEntity>)
    @Insert fun insertChoices(choices: List<OpChoiceEntity>)
    @Insert fun insertStep(step: StepEntity)
    @Query("UPDATE ops SET part = :part WHERE id = :id") fun setPart(id: Long, part: String?)
    @Query("UPDATE ops SET state = :state, part = NULL WHERE id = :id") fun setState(id: Long, state: String)
    @Query("UPDATE ops SET state = :state WHERE id = :id") fun reopen(id: Long, state: String)
    @Query("SELECT * FROM ops WHERE id = :id") fun op(id: Long): OpEntity?
    @Query("SELECT * FROM op_entries WHERE opId = :id ORDER BY idx") fun entries(id: Long): List<OpEntryEntity>
    @Query("SELECT * FROM op_choices WHERE opId = :id") fun choices(id: Long): List<OpChoiceEntity>
    @Query("SELECT * FROM steps WHERE opId = :id ORDER BY id") fun steps(id: Long): List<StepEntity>
    @Query("SELECT * FROM ops WHERE state = 'RUNNING' ORDER BY id") fun running(): List<OpEntity>
    @Query("SELECT * FROM ops WHERE state = 'INTERRUPTED' ORDER BY id") fun interrupted(): List<OpEntity>
    @Query(
        "SELECT * FROM ops WHERE kind != 'UNDO' AND state IN ('DONE','CANCELED','FAILED') " +
            "AND EXISTS (SELECT 1 FROM steps WHERE steps.opId = ops.id) ORDER BY id DESC LIMIT 1",
    )
    fun lastUndoable(): OpEntity?

    /** Forget old finished operations (their steps go too). */
    @Query("DELETE FROM steps WHERE opId IN (SELECT id FROM ops WHERE state NOT IN ('RUNNING','INTERRUPTED') AND startedAt < :before)")
    fun pruneSteps(before: Long)

    @Query("DELETE FROM ops WHERE state NOT IN ('RUNNING','INTERRUPTED') AND startedAt < :before")
    fun pruneOps(before: Long)
}

@Dao
interface TrashDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE) fun insert(t: TrashEntity)
    @Query("DELETE FROM trash WHERE id = :id") fun delete(id: String)
    @Query("SELECT * FROM trash WHERE id = :id") fun get(id: String): TrashEntity?
    @Query("SELECT * FROM trash ORDER BY trashedAt DESC") fun all(): List<TrashEntity>
    @Query("SELECT * FROM trash ORDER BY trashedAt DESC") fun observe(): Flow<List<TrashEntity>>
}

@Dao
interface PinDao {
    @Query("SELECT * FROM pins ORDER BY position") fun observe(): Flow<List<PinEntity>>
    @Query("SELECT * FROM pins ORDER BY position") suspend fun all(): List<PinEntity>
    @Insert(onConflict = OnConflictStrategy.IGNORE) suspend fun insert(p: PinEntity)
    @Query("DELETE FROM pins WHERE scope = :scope AND rel = :rel") suspend fun delete(scope: String, rel: String)
    @Query("DELETE FROM pins") suspend fun clear()
    @Insert suspend fun insertAll(p: List<PinEntity>)

    @Transaction
    suspend fun replaceAll(p: List<PinEntity>) {
        clear()
        insertAll(p)
    }
}

@Dao
interface ViewDao {
    @Query("SELECT * FROM folder_views") fun observe(): Flow<List<FolderViewEntity>>
    @Insert(onConflict = OnConflictStrategy.REPLACE) suspend fun put(v: FolderViewEntity)
    @Query("DELETE FROM folder_views") suspend fun clear()
}

@Dao
interface BasketDao {
    @Query("SELECT * FROM basket WHERE list = :list ORDER BY addedAt") fun observe(list: String): Flow<List<BasketEntity>>
    @Insert(onConflict = OnConflictStrategy.IGNORE) suspend fun add(items: List<BasketEntity>)
    @Query("DELETE FROM basket WHERE list = :list AND path = :path") suspend fun remove(list: String, path: String)
    @Query("DELETE FROM basket WHERE list = :list") suspend fun clear(list: String)
}

@Database(
    entities = [
        OpEntity::class, OpEntryEntity::class, OpChoiceEntity::class, StepEntity::class,
        TrashEntity::class, PinEntity::class, FolderViewEntity::class, BasketEntity::class,
        MacroEntity::class, MacroRunEntity::class, MacroRunOpEntity::class,
    ],
    version = 4,
    exportSchema = true,
    autoMigrations = [AutoMigration(from = 1, to = 2), AutoMigration(from = 2, to = 3), AutoMigration(from = 3, to = 4)],
)
abstract class ExploreDb : RoomDatabase() {
    abstract fun ops(): OpDao
    abstract fun trash(): TrashDao
    abstract fun pins(): PinDao
    abstract fun views(): ViewDao
    abstract fun basket(): BasketDao
    abstract fun macros(): MacroDao

    companion object {
        fun create(context: Context): ExploreDb =
            Room.databaseBuilder(context, ExploreDb::class.java, "explore.db").build()
    }
}
