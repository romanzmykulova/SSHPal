package cz.netbite.sshpal.guide

import cz.netbite.sshpal.data.WorkspaceEntity
import cz.netbite.sshpal.ssh.ConnectOutcome
import cz.netbite.sshpal.ssh.ExecResult
import cz.netbite.sshpal.ssh.Reach
import cz.netbite.sshpal.ssh.SshLink
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

enum class VisitStep { Reaching, NewPassword, PuttingKey, Checking }

sealed interface VisitResult {
    /** The key alone opens [server], which now carries the identity the person trusted. */
    data class Done(val server: WorkspaceEntity) : VisitResult

    /** @param keyOpened the key is known there, and still the server wants its first password changed */
    data class PasswordWanted(val wrong: Boolean, val keyOpened: Boolean = false) : VisitResult

    /** The server demands a new password before anything else; [refused] holds its words about the last one. */
    data class NewPasswordWanted(val refused: String?) : VisitResult

    /** The key lies there and does not open: this server takes no keys, or looks for them elsewhere. */
    data object KeyIgnored : VisitResult
    data class CannotPut(val words: String) : VisitResult
    data class Unreachable(val why: Reach, val words: String) : VisitResult
    data object OtherIdentity : VisitResult

    /** This phone does not give the key out. */
    data object NoKey : VisitResult
    data object NotTrusted : VisitResult
}

/** The first way into a server: with the key when it is there already, else once with a password that brings it there. */
class FirstVisit(
    private val connect: suspend (server: WorkspaceEntity, pem: String?, password: String?, onTrust: suspend (String) -> Boolean, onQuestion: suspend (String, Boolean) -> String?) -> ConnectOutcome,
    private val onTrust: suspend (String) -> Boolean,
    private val onQuestion: suspend (String, Boolean) -> String?,
    private val onStep: (VisitStep) -> Unit = {},
) {
    /** What the person accepted, kept over the attempts of this visit: address to fingerprint. */
    private var trusted: Pair<String, String>? = null

    /** The key gets as far as the question for a new password. Some servers take no password at the door, only there. */
    private var keyOpens = false

    suspend fun go(server: WorkspaceEntity, pem: String, publicLine: String, password: String?, newPassword: String? = null): VisitResult {
        onStep(VisitStep.Reaching)
        if (password == null) return withKey(server, pem, newPassword = null, ignored = false)

        val key = pem.takeIf { keyOpens }
        var words: String? = null
        var link = when (val out = reach(server, key, password)) {
            is ConnectOutcome.Success -> out.link
            else -> return told(out)
        }
        try {
            val put = AuthorizedKeys.script(publicLine)
            var said = AuthorizedKeys.read(link.exec(put).said())
            if (said == AuthorizedKeys.Said.PasswordExpired) {
                if (newPassword == null) return VisitResult.NewPasswordWanted(null)
                onStep(VisitStep.NewPassword)
                words = changePassword(link, password, newPassword)
                link.close()
                // Only signing in with it proves that the new one counts.
                link = when (val out = reach(server, key, newPassword)) {
                    is ConnectOutcome.Success -> out.link
                    is ConnectOutcome.PasswordWanted -> return VisitResult.NewPasswordWanted(words)
                    else -> return told(out)
                }
                said = AuthorizedKeys.read(link.exec(put).said())
            }
            onStep(VisitStep.PuttingKey)
            when (said) {
                AuthorizedKeys.Said.PasswordExpired -> return VisitResult.NewPasswordWanted(words)
                is AuthorizedKeys.Said.Failed -> return VisitResult.CannotPut(said.words)
                else -> Unit
            }
        } catch (e: java.io.IOException) {
            return VisitResult.Unreachable(Reach.Other, e.message.orEmpty())
        } finally {
            link.close()
        }
        onStep(VisitStep.Checking)
        return withKey(server, pem, newPassword, ignored = true)
    }

    private suspend fun withKey(server: WorkspaceEntity, pem: String, newPassword: String?, ignored: Boolean): VisitResult {
        val out = reach(server, pem, null)
        if (out !is ConnectOutcome.Success) {
            return if (ignored && (out is ConnectOutcome.PasswordWanted || out == ConnectOutcome.KeyRefused)) VisitResult.KeyIgnored else told(out)
        }
        val said = try {
            out.link.exec("echo $READY").said()
        } catch (e: java.io.IOException) {
            return VisitResult.Unreachable(Reach.Other, e.message.orEmpty())
        } finally {
            out.link.close()
        }
        return when {
            said.lines().any { it == READY } -> VisitResult.Done(here(server))
            // The key opened, but the old password is needed to replace it.
            AuthorizedKeys.expired(said) -> VisitResult.PasswordWanted(wrong = false, keyOpened = true).also { keyOpens = true }
            else -> VisitResult.CannotPut(AuthorizedKeys.words(said))
        }
    }

    private fun ExecResult.said() = output.ifBlank { instead }

    private fun here(server: WorkspaceEntity) = trusted?.takeIf { it.first == place(server) }?.let { server.copy(knownHostKeyFingerprint = it.second) } ?: server
    private fun place(server: WorkspaceEntity) = "${server.host}:${server.port}"

    private suspend fun reach(server: WorkspaceEntity, pem: String?, password: String?): ConnectOutcome =
        connect(here(server), pem, password, { shown -> onTrust(shown).also { if (it) trusted = place(server) to shown } }, onQuestion)

    private fun told(out: ConnectOutcome): VisitResult = when (out) {
        is ConnectOutcome.HostKeyMismatch -> VisitResult.OtherIdentity
        ConnectOutcome.HostKeyRejected -> VisitResult.NotTrusted
        is ConnectOutcome.PasswordWanted -> VisitResult.PasswordWanted(out.wrong)
        ConnectOutcome.KeyRefused -> VisitResult.PasswordWanted(wrong = false)
        is ConnectOutcome.BadKey -> VisitResult.CannotPut(out.message)
        is ConnectOutcome.Failure -> VisitResult.Unreachable(out.cause, out.message)
        is ConnectOutcome.Success -> error("handled before")
    }

    companion object {
        private const val READY = "vpsbuddy:ready"
        private const val CHANGE_TIMEOUT = 20_000L

        /** Answers the questions sshd asks on a terminal when a password has run out; returns what the server said. */
        private suspend fun changePassword(link: SshLink, old: String, new: String): String {
            val channel = link.openTerminal(":", 120, 30)
            return withContext(Dispatchers.IO) {
                val watchdog = launch { delay(CHANGE_TIMEOUT); channel.close() }
                val said = StringBuilder()
                try {
                    val dialog = PasswordDialog(old, new)
                    val buffer = ByteArray(4096)
                    while (true) {
                        val n = channel.read(buffer)
                        if (n < 0) break
                        val text = String(buffer, 0, n, Charsets.UTF_8)
                        said.append(text)
                        when (val answer = dialog.hear(text)) {
                            null -> Unit
                            "" -> break
                            else -> channel.write("$answer\n".toByteArray())
                        }
                    }
                } catch (_: java.io.IOException) {
                    // Closed by the server or the watchdog: the next sign-in tells whether it worked.
                } finally {
                    watchdog.cancel()
                    channel.close()
                }
                AuthorizedKeys.words(said.toString())
            }
        }
    }
}

/** What to answer to `passwd`: the old password once, the new one twice, and nothing after that. */
class PasswordDialog(private val old: String, private val new: String) {
    private var line = ""
    private var oldLeft = 1
    private var newLeft = 2

    /** Null: nothing was asked. Empty: it asks again, so it did not like the answer. */
    fun hear(text: String): String? {
        line = (line + text).substringAfterLast('\n').takeLast(200)
        val asked = line.trim().lowercase()
        if (!asked.endsWith(":")) return null
        line = ""
        val wantsOld = "current" in asked || "old" in asked
        return when {
            wantsOld && oldLeft-- > 0 -> old
            !wantsOld && newLeft-- > 0 -> new
            else -> ""
        }
    }
}
