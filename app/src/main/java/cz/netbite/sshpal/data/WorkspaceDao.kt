package cz.netbite.sshpal.data

import androidx.room.Dao
import androidx.room.Delete
import androidx.room.Insert
import androidx.room.Query
import androidx.room.Update
import androidx.room.Upsert
import kotlinx.coroutines.flow.Flow

@Dao
interface WorkspaceDao {

    @Query("SELECT * FROM workspaces ORDER BY id ASC")
    fun observeAll(): Flow<List<WorkspaceEntity>>

    @Query("SELECT * FROM workspaces WHERE id = :id LIMIT 1")
    fun observe(id: Long): Flow<WorkspaceEntity?>

    @Query("SELECT * FROM workspaces WHERE id = :id LIMIT 1")
    suspend fun byId(id: Long): WorkspaceEntity?

    @Insert
    suspend fun insert(workspace: WorkspaceEntity): Long

    @Update
    suspend fun update(workspace: WorkspaceEntity)

    @Delete
    suspend fun delete(workspace: WorkspaceEntity)

    @Query("UPDATE workspaces SET knownHostKeyFingerprint = :fingerprint WHERE id = :id")
    suspend fun setHostKey(id: Long, fingerprint: String?)

    @Query("UPDATE workspaces SET services = :services WHERE id = :id")
    suspend fun setServices(id: Long, services: String)

    @Query("SELECT * FROM saved_commands WHERE workspaceId = :workspaceId ORDER BY label COLLATE NOCASE")
    fun observeCommands(workspaceId: Long): Flow<List<SavedCommandEntity>>

    @Upsert
    suspend fun saveCommand(command: SavedCommandEntity)

    @Delete
    suspend fun deleteCommand(command: SavedCommandEntity)

    @Query("SELECT * FROM checks WHERE workspaceId = :workspaceId ORDER BY id")
    fun observeChecks(workspaceId: Long): Flow<List<CheckEntity>>

    @Upsert
    suspend fun saveCheck(check: CheckEntity)

    @Insert
    suspend fun addChecks(checks: List<CheckEntity>)

    @Delete
    suspend fun deleteCheck(check: CheckEntity)
}
