package cz.netbite.sshpal.data

import android.content.Context
import android.content.SharedPreferences
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import cz.netbite.sshpal.ssh.KeyPairGenerator

/** Private keys, encrypted with a key held by the Android keystore. Nothing here may reach a log or a backup. */
class KeyVault(private val prefs: SharedPreferences) {

    constructor(context: Context) : this(open(context))

    fun savePrivateKey(workspaceId: Long, pem: String, passphrase: String?) {
        prefs.edit()
            .putString(keyOf(workspaceId), pem)
            .apply {
                if (passphrase.isNullOrEmpty()) remove(passphraseOf(workspaceId))
                else putString(passphraseOf(workspaceId), passphrase)
            }
            .apply()
    }

    fun savePublicKey(workspaceId: Long, publicSshLine: String) {
        prefs.edit().putString(pubOf(workspaceId), publicSshLine).apply()
    }

    fun loadPrivateKey(workspaceId: Long): String? = prefs.getString(keyOf(workspaceId), null)

    fun loadPassphrase(workspaceId: Long): String? = prefs.getString(passphraseOf(workspaceId), null)

    fun loadPublicKey(workspaceId: Long): String? = prefs.getString(pubOf(workspaceId), null)

    fun hasKey(workspaceId: Long): Boolean = prefs.contains(keyOf(workspaceId))

    /** The public half of the key in a [slot] that belongs to no server yet; made and safely written if there is none. */
    @Synchronized fun keep(slot: Long): String {
        loadPublicKey(slot)?.takeIf { hasKey(slot) }?.let { return it }
        val made = KeyPairGenerator.generateEd25519("vpsbuddy-" + android.os.Build.MODEL)
        check(prefs.edit().putString(keyOf(slot), made.privatePem).putString(pubOf(slot), made.publicSshLine).commit()) { "the key was not saved" }
        return made.publicSshLine
    }

    /** In one write: a key somebody gave to a provider is never without a place. */
    @Synchronized fun move(slot: Long, workspaceId: Long) {
        val pem = checkNotNull(loadPrivateKey(slot)) { "no key there" }
        val line = loadPublicKey(slot)
        check(prefs.edit().putString(keyOf(workspaceId), pem).putString(pubOf(workspaceId), line).remove(keyOf(slot)).remove(pubOf(slot)).commit()) { "the key was not saved" }
    }

    /** The same key opens another account of the same server. */
    fun copy(from: Long, to: Long) {
        loadPrivateKey(from)?.let { savePrivateKey(to, it, loadPassphrase(from)) }
        loadPublicKey(from)?.let { savePublicKey(to, it) }
    }

    fun clear(workspaceId: Long) {
        prefs.edit()
            .remove(keyOf(workspaceId))
            .remove(passphraseOf(workspaceId))
            .remove(pubOf(workspaceId))
            .apply()
    }

    private fun keyOf(id: Long) = "key:$id"
    private fun passphraseOf(id: Long) = "pass:$id"
    private fun pubOf(id: Long) = "pub:$id"

    companion object {
        /** The database numbers servers from 1. */
        const val WAITING = 0L
        const val SPARE = -1L

        /** For the agent's user of a server that is entered with a password; each server its own, setups can overlap. */
        fun spareOf(workspaceId: Long) = -workspaceId - 1

        private fun open(context: Context): SharedPreferences {
            val masterKey = MasterKey.Builder(context.applicationContext)
                .setKeyScheme(MasterKey.KeyScheme.AES256_GCM)
                .build()
            return EncryptedSharedPreferences.create(
                context.applicationContext,
                "sshpal-keys",
                masterKey,
                EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
                EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM,
            )
        }
    }
}
