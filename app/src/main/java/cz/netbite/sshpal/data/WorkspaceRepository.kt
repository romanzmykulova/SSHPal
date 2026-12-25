package cz.netbite.sshpal.data

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext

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

    /** Everything saved here, for a file that goes to another phone. */
    suspend fun parcels(): List<Parcel> = withContext(Dispatchers.IO) {
        dao.observeAll().first().map { s ->
            Parcel(
                s, keys.loadPrivateKey(s.id), keys.loadPassphrase(s.id), keys.loadPublicKey(s.id),
                dao.observeCommands(s.id).first(), dao.observeChecks(s.id).first(),
            )
        }
    }

    /** Adds servers this phone does not have yet; returns how many were new and how many it had. */
    suspend fun take(parcels: List<Parcel>): Pair<Int, Int> = withContext(Dispatchers.IO) {
        val here = dao.observeAll().first().map { it.address }.toMutableSet()
        val (new, known) = parcels.partition { here.add(it.server.address) }
        for (p in new) {
            val id = dao.insert(p.server.copy(id = 0))
            p.key?.let { keys.savePrivateKey(id, it, p.passphrase) }
            p.publicKey?.let { keys.savePublicKey(id, it) }
            p.commands.forEach { dao.saveCommand(it.copy(id = 0, workspaceId = id)) }
            dao.addChecks(p.checks.map { it.copy(id = 0, workspaceId = id) })
        }
        new.size to known.size
    }

    suspend fun delete(workspace: WorkspaceEntity) {
        dao.delete(workspace)
        keys.clear(workspace.id)
    }
}
