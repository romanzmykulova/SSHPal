package cz.netbite.sshpal.data

import kotlinx.coroutines.flow.Flow

class WorkspaceRepository(val dao: WorkspaceDao, keyVault: () -> KeyVault) {

    /** Opening the vault asks the Android keystore, which is slow: never touch it on the main thread at start. */
    val keys: KeyVault by lazy(keyVault)

    fun observeAll(): Flow<List<WorkspaceEntity>> = dao.observeAll()

    suspend fun byId(id: Long): WorkspaceEntity? = dao.byId(id)

    /** Saves the server and returns its id. A new address forgets the trusted host key. */
    suspend fun save(workspace: WorkspaceEntity): Long {
        if (workspace.id == 0L) return dao.insert(workspace)
        val old = dao.byId(workspace.id)
        val moved = old != null && (old.host != workspace.host || old.port != workspace.port)
        dao.update(if (moved) workspace.copy(knownHostKeyFingerprint = null) else workspace)
        return workspace.id
    }

    suspend fun delete(workspace: WorkspaceEntity) {
        dao.delete(workspace)
        keys.clear(workspace.id)
    }
}
