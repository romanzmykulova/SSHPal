package cz.netbite.sshpal.ssh

import cz.netbite.sshpal.data.WorkspaceEntity
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import net.schmizz.keepalive.KeepAliveProvider
import net.schmizz.keepalive.KeepAliveRunner
import net.schmizz.sshj.DefaultConfig
import net.schmizz.sshj.SSHClient
import net.schmizz.sshj.common.Buffer
import net.schmizz.sshj.common.SecurityUtils
import net.schmizz.sshj.transport.verification.HostKeyVerifier
import net.schmizz.sshj.userauth.UserAuthException
import net.schmizz.sshj.userauth.password.PasswordUtils
import java.security.MessageDigest
import java.security.PublicKey
import java.util.Base64

sealed interface ConnectOutcome {
    data class Success(val link: SshLink, val acceptedFingerprint: String?) : ConnectOutcome

    /** The server showed another identity than the trusted one. Nothing was sent to it. */
    data class HostKeyMismatch(val newFingerprint: String, val storedFingerprint: String) : ConnectOutcome
    data object HostKeyRejected : ConnectOutcome

    /** Repeating this would get the phone banned, so nobody retries it alone. */
    data object KeyRefused : ConnectOutcome
    data class BadKey(val message: String) : ConnectOutcome
    data class Failure(val message: String) : ConnectOutcome
}

class SshConnector {

    suspend fun connect(
        workspace: WorkspaceEntity,
        privateKeyPem: String,
        passphrase: String?,
        onUnknownHost: suspend (fingerprint: String) -> Boolean,
    ): ConnectOutcome {
        val first = attempt(workspace, privateKeyPem, passphrase, null, onUnknownHost)
        if (first !is ConnectOutcome.HostKeyMismatch) return first
        // A server has several identities (Ed25519, ECDSA, RSA) and which one it shows depends on
        // both sides' versions. Trust stays if it can prove the very one that was accepted.
        for (family in KEY_FAMILIES) {
            val again = attempt(workspace, privateKeyPem, passphrase, family, onUnknownHost)
            if (again is ConnectOutcome.Success || again is ConnectOutcome.KeyRefused) return again
        }
        return first
    }

    private suspend fun attempt(
        workspace: WorkspaceEntity,
        privateKeyPem: String,
        passphrase: String?,
        keyFamily: String?,
        onUnknownHost: suspend (String) -> Boolean,
    ): ConnectOutcome = withContext(Dispatchers.IO) {
        val verifier = TofuVerifier(workspace.knownHostKeyFingerprint, onUnknownHost)
        val config = DefaultConfig().apply {
            keepAliveProvider = KeepAliveProvider.KEEP_ALIVE
            if (keyFamily != null) {
                // Preferred, not exclusive: the same list also limits the phone's own key.
                keyAlgorithms = keyAlgorithms.sortedByDescending { it.name.contains(keyFamily) && !it.name.contains("cert") }
            }
        }
        val client = SSHClient(config).apply {
            connectTimeout = 10_000
            timeout = 20_000
            addHostKeyVerifier(verifier)
        }
        fun drop() = runCatching { client.socket?.close(); client.disconnect() }
        try {
            client.connect(workspace.host, workspace.port)
            client.socket?.tcpNoDelay = true
            val keys = try {
                val unlock = passphrase?.takeIf { it.isNotEmpty() }?.let { PasswordUtils.createOneOff(it.toCharArray()) }
                client.loadKeys(privateKeyPem, null, unlock).also { it.private }
            } catch (e: Exception) {
                drop()
                return@withContext ConnectOutcome.BadKey(e.message ?: e::class.java.simpleName)
            }
            client.authPublickey(workspace.username, keys)
            // Keeps the path through mobile NATs open and notices a dead one after three silent rounds.
            (client.connection.keepAlive as? KeepAliveRunner)?.maxAliveCount = 3
            client.connection.keepAlive.keepAliveInterval = 15
            // The socket timeout guarded the handshake; a quiet terminal is not an error.
            client.socket?.soTimeout = 0
            ConnectOutcome.Success(SshLink(client), verifier.accepted)
        } catch (e: CancellationException) {
            drop()
            throw e
        } catch (e: Exception) {
            drop()
            verifier.mismatch ?: when {
                verifier.rejected -> ConnectOutcome.HostKeyRejected
                e is UserAuthException -> ConnectOutcome.KeyRefused
                else -> ConnectOutcome.Failure(e.message ?: e::class.java.simpleName)
            }
        }
    }

    private class TofuVerifier(
        private val stored: String?,
        private val onUnknownHost: suspend (String) -> Boolean,
    ) : HostKeyVerifier {
        var accepted: String? = null
        var rejected = false
        var mismatch: ConnectOutcome.HostKeyMismatch? = null

        override fun verify(hostname: String?, port: Int, key: PublicKey?): Boolean {
            if (key == null) return false
            val shown = sha256(key)
            if (stored == null) {
                val trusted = runBlocking { onUnknownHost(shown) }
                if (trusted) accepted = shown else rejected = true
                return trusted
            }
            if (stored == shown) return true
            if (stored == legacyFingerprint(key)) {
                accepted = shown
                return true
            }
            mismatch = ConnectOutcome.HostKeyMismatch(shown, stored)
            return false
        }

        override fun findExistingAlgorithms(hostname: String?, port: Int): List<String> = emptyList()
    }

    private companion object {
        val KEY_FAMILIES = listOf("ed25519", "ecdsa", "rsa")

        /** As `ssh-keygen -l` prints it. */
        fun sha256(key: PublicKey): String {
            val wire = Buffer.PlainBuffer().putPublicKey(key).compactData
            return "SHA256:" + Base64.getEncoder().withoutPadding().encodeToString(MessageDigest.getInstance("SHA-256").digest(wire))
        }

        /** What versions before 1.0 stored: an MD5 fingerprint under a SHA256 label. Replaced on the next connection. */
        fun legacyFingerprint(key: PublicKey): String = "SHA256:" + SecurityUtils.getFingerprint(key)
    }
}
