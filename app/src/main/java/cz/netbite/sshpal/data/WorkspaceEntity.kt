package cz.netbite.sshpal.data

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey

/** A saved server. Its private key lives in [KeyVault] under the same id. */
@Entity(tableName = "workspaces")
data class WorkspaceEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val name: String,
    val host: String,
    val port: Int = 22,
    val username: String,
    /** Folder for new windows; empty = the home folder. */
    val defaultCwd: String,
    val knownHostKeyFingerprint: String? = null,
    /** Typed into a fresh window by "Start …". */
    @ColumnInfo(defaultValue = "claude") val startCommand: String = "claude",
    /** systemd units watched by the monitor, separated by spaces. */
    @ColumnInfo(defaultValue = "") val services: String = "",
) {
    val address: String get() = if (port == 22) "$username@$host" else "$username@$host:$port"
    val serviceList: List<String> get() = services.split(Regex("[\\s,]+")).filter { it.isNotBlank() }
}

/** A command that is typed into the terminal and left there for the person to run. */
@Entity(
    tableName = "saved_commands",
    foreignKeys = [
        ForeignKey(
            entity = WorkspaceEntity::class,
            parentColumns = ["id"],
            childColumns = ["workspaceId"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [Index("workspaceId")],
)
data class SavedCommandEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val workspaceId: Long,
    val label: String,
    val command: String,
)

/** A read-only command and how to read its answer ([reader] is a `Reader` name). */
@Entity(
    tableName = "checks",
    foreignKeys = [
        ForeignKey(
            entity = WorkspaceEntity::class,
            parentColumns = ["id"],
            childColumns = ["workspaceId"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [Index("workspaceId")],
)
data class CheckEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val workspaceId: Long,
    val name: String,
    val command: String,
    val reader: String,
    val warnAt: Double? = null,
    val badAt: Double? = null,
    val unit: String = "",
    val expect: String = "",
    val everySeconds: Int = 60,
)
