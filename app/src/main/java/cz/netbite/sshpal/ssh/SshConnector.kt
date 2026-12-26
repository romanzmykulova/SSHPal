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
import net.schmizz.sshj.common.SSHPacket
import net.schmizz.sshj.common.SecurityUtils
import net.schmizz.sshj.transport.compression.DelayedZlibCompression
import net.schmizz.sshj.transport.compression.NoneCompression
import net.schmizz.sshj.transport.verification.HostKeyVerifier
import net.schmizz.sshj.userauth.UserAuthException
import net.schmizz.sshj.userauth.keyprovider.KeyProvider
import net.schmizz.sshj.userauth.method.AuthKeyboardInteractive
import net.schmizz.sshj.userauth.method.AuthNone
import net.schmizz.sshj.userauth.method.ChallengeResponseProvider
import net.schmizz.sshj.userauth.method.KeyedAuthMethod
import net.schmizz.sshj.userauth.password.PasswordUtils
import net.schmizz.sshj.userauth.password.Resource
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

    /** The server wants a password: there was none yet, or the one given was [wrong]. [keyRefused]: a key was tried first. */
    data class PasswordWanted(val wrong: Boolean, val keyRefused: Boolean) : ConnectOutcome
    data class BadKey(val message: String) : ConnectOutcome
    data class Failure(val message: String, val cause: Reach = Reach.Other) : ConnectOutcome
}

/** Why a server could not be reached, as far as the phone can tell. */
enum class Reach { NoSuchName, PortClosed, Silent, NotSsh, Other }

class SshConnector(private val keepAliveSeconds: Int = 60) {

    suspend fun connect(
        workspace: WorkspaceEntity,
        privateKeyPem: String?,
        passphrase: String?,
        onUnknownHost: suspend (fingerprint: String) -> Boolean,
        password: String? = null,
        /** Answers what a server asks beside the password, such as a one-time code; null gives up. */
        onQuestion: suspend (question: String, visible: Boolean) -> String? = { _, _ -> null },
    ): ConnectOutcome {
        val access = Access(privateKeyPem, passphrase, password, onQuestion)
        val first = attempt(workspace, access, null, onUnknownHost)
        if (first !is ConnectOutcome.HostKeyMismatch) return first
        // A server has several identities (Ed25519, ECDSA, RSA) and which one it shows depends on
        // both sides' versions. Trust stays if it can prove the very one that was accepted.
        for (family in KEY_FAMILIES) {
            val again = attempt(workspace, access, family, onUnknownHost)
            if (again is ConnectOutcome.Success || again is ConnectOutcome.KeyRefused || again is ConnectOutcome.PasswordWanted) return again
        }
        return first
    }

    private class Access(val pem: String?, val passphrase: String?, val password: String?, val onQuestion: suspend (String, Boolean) -> String?)

    private suspend fun attempt(
        workspace: WorkspaceEntity,
        access: Access,
        keyFamily: String?,
        onUnknownHost: suspend (String) -> Boolean,
    ): ConnectOutcome = withContext(Dispatchers.IO) {
        val verifier = TofuVerifier(workspace.knownHostKeyFingerprint, onUnknownHost)
        val config = DefaultConfig().apply {
            keepAliveProvider = KeepAliveProvider.KEEP_ALIVE
            // Screens and questions repeat themselves. Only the kind that begins after the sign-in.
            setCompressionFactories(DelayedZlibCompression.Factory(), NoneCompression.Factory())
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
            // Keeps the path through mobile NATs open and notices a dead one after three silent rounds, also while
            // nobody looks. The library starts it while connecting, or never.
            (client.connection.keepAlive as? KeepAliveRunner)?.maxAliveCount = 3
            client.connection.keepAlive.keepAliveInterval = keepAliveSeconds
            client.connect(workspace.host, workspace.port)
            client.socket?.tcpNoDelay = true
            val keys = access.pem?.let { pem ->
                try {
                    val unlock = access.passphrase?.takeIf { it.isNotEmpty() }?.let { PasswordUtils.createOneOff(it.toCharArray()) }
                    client.loadKeys(pem, null, unlock).also { it.private }
                } catch (e: Exception) {
                    drop()
                    return@withContext ConnectOutcome.BadKey(e.message ?: e::class.java.simpleName)
                }
            }
            // The host key was proven above, so a password never travels to a stranger.
            refusal(client, workspace.username, keys, access)?.let {
                drop()
                return@withContext it
            }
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
                else -> ConnectOutcome.Failure(e.message ?: e::class.java.simpleName, reach(e))
            }
        }
    }

    /** Null when the server let us in. */
    private fun refusal(client: SSHClient, user: String, keys: KeyProvider?, access: Access): ConnectOutcome? {
        // Without a key an empty attempt still makes the server say what it accepts.
        val opening = if (keys != null) KeyAtOnce(keys) else AuthNone()
        if (runCatchingAuth { client.auth(user, opening) }) return null
        val allowed = client.userAuth.allowedMethods.toList()
        // A server that took the key and wants more has not refused it.
        val keyRefused = keys != null && !client.userAuth.hadPartialSuccess()
        val byPassword = "password" in allowed
        val byQuestions = "keyboard-interactive" in allowed
        if (!byPassword && !byQuestions) return ConnectOutcome.KeyRefused
        if (access.password == null && (byPassword || keys == null || keyRefused)) return ConnectOutcome.PasswordWanted(wrong = false, keyRefused)
        if (byPassword && runCatchingAuth { client.authPassword(user, access.password) }) return null
        if (byQuestions && runCatchingAuth { client.auth(user, AuthKeyboardInteractive(Answers(access))) }) return null
        return ConnectOutcome.PasswordWanted(wrong = true, keyRefused)
    }

    /** Signs at once. The library first asks whether the key would do, which is one more answer to wait for. */
    private class KeyAtOnce(keys: KeyProvider) : KeyedAuthMethod("publickey", keys) {
        override fun buildReq(): SSHPacket = putSig(putPubKey(super.buildReq().putBoolean(true)))
    }

    private inline fun runCatchingAuth(attempt: () -> Unit): Boolean = try {
        attempt()
        true
    } catch (_: UserAuthException) {
        false
    }

    /** Gives the password once to the question for it, and passes every other question on to the person. */
    private class Answers(private val access: Access) : ChallengeResponseProvider {
        private var given = false
        override fun getSubmethods(): List<String> = emptyList()
        override fun init(resource: Resource<*>?, name: String?, instruction: String?) = Unit
        override fun shouldRetry() = false
        override fun getResponse(prompt: String?, echo: Boolean): CharArray {
            if (access.password != null && !given && !echo) {
                given = true
                return access.password.toCharArray()
            }
            return runBlocking { access.onQuestion(prompt.orEmpty().trim(), echo) }.orEmpty().toCharArray()
        }
    }

    private fun reach(e: Throwable): Reach {
        val chain = generateSequence(e) { it.cause }.take(6).toList()
        val text = chain.joinToString(" ") { it.message.orEmpty() }.lowercase()
        return when {
            chain.any { it is java.net.UnknownHostException } -> Reach.NoSuchName
            "refused" in text -> Reach.PortClosed
            chain.any { it is java.net.SocketTimeoutException || it is java.net.NoRouteToHostException } || "timed out" in text || "unreachable" in text -> Reach.Silent
            "identification" in text || "protocol" in text -> Reach.NotSsh
            else -> Reach.Other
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
