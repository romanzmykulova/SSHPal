package cz.netbite.sshpal.data

import cz.netbite.sshpal.monitor.Checks
import org.json.JSONArray
import org.json.JSONObject
import java.security.SecureRandom
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

/** A server with everything that belongs to it, on its way to another phone. */
data class Parcel(
    val server: WorkspaceEntity,
    val key: String?,
    val passphrase: String?,
    val publicKey: String?,
    val commands: List<SavedCommandEntity>,
    val checks: List<CheckEntity>,
)

/**
 * All servers and their keys in one file that only its password opens: AES-256-GCM under a key made from
 * the password by PBKDF2. The file says how it was made, so that later versions may use more rounds.
 */
object Transfer {
    const val SHORTEST_PASSWORD = 10
    private const val ROUNDS = 600_000

    sealed interface Opened {
        data class Servers(val parcels: List<Parcel>) : Opened
        data object WrongPassword : Opened
        data object NotOurs : Opened
    }

    fun seal(parcels: List<Parcel>, password: String, rounds: Int = ROUNDS): ByteArray {
        val random = SecureRandom()
        val salt = ByteArray(16).also(random::nextBytes)
        val iv = ByteArray(12).also(random::nextBytes)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key(password, salt, rounds), GCMParameterSpec(128, iv))
        cipher.updateAAD(header(rounds))
        val data = cipher.doFinal(write(parcels).toByteArray())
        return JSONObject().put("sshpal", 1).put("kdf", "PBKDF2WithHmacSHA256").put("rounds", rounds)
            .put("salt", text(salt)).put("iv", text(iv)).put("data", text(data)).toString().toByteArray()
    }

    fun open(file: ByteArray, password: String): Opened {
        val outer = runCatching { JSONObject(String(file)) }.getOrNull()?.takeIf { it.optInt("sshpal") == 1 } ?: return Opened.NotOurs
        return try {
            // A file made to waste hours of processor time is refused.
            val rounds = outer.getInt("rounds").also { require(it in 1_000..5_000_000) }
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, key(password, bytes(outer, "salt"), rounds), GCMParameterSpec(128, bytes(outer, "iv")))
            cipher.updateAAD(header(rounds))
            val plain = try {
                cipher.doFinal(bytes(outer, "data"))
            } catch (_: javax.crypto.BadPaddingException) {
                return Opened.WrongPassword
            }
            Opened.Servers(read(String(plain)))
        } catch (_: Exception) {
            Opened.NotOurs
        }
    }

    private fun header(rounds: Int) = "sshpal:1:$rounds".toByteArray()
    private fun text(b: ByteArray) = Base64.getEncoder().encodeToString(b)
    private fun bytes(o: JSONObject, name: String) = Base64.getDecoder().decode(o.getString(name))
    private fun key(password: String, salt: ByteArray, rounds: Int) =
        SecretKeySpec(SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(PBEKeySpec(password.toCharArray(), salt, rounds, 256)).encoded, "AES")

    private fun write(parcels: List<Parcel>): String {
        val all = JSONArray()
        for (p in parcels) {
            val s = p.server
            val commands = JSONArray()
            p.commands.forEach { commands.put(JSONObject().put("label", it.label).put("command", it.command)) }
            all.put(
                JSONObject().put("name", s.name).put("host", s.host).put("port", s.port).put("user", s.username).put("folder", s.defaultCwd)
                    .putOpt("hostKey", s.knownHostKeyFingerprint).put("start", s.startCommand).put("services", s.services)
                    .putOpt("key", p.key).putOpt("passphrase", p.passphrase).putOpt("publicKey", p.publicKey)
                    .put("commands", commands).put("checks", JSONObject(Checks.export(p.checks))),
            )
        }
        return JSONObject().put("servers", all).toString()
    }

    private fun read(text: String): List<Parcel> {
        val all = JSONObject(text).getJSONArray("servers")
        fun JSONObject.maybe(name: String) = if (has(name)) getString(name) else null
        return (0 until all.length()).map { i ->
            val o = all.getJSONObject(i)
            val commands = o.getJSONArray("commands")
            Parcel(
                WorkspaceEntity(
                    name = o.getString("name"), host = o.getString("host"), port = o.getInt("port").coerceIn(1, 65535), username = o.getString("user"),
                    defaultCwd = o.getString("folder"), knownHostKeyFingerprint = o.maybe("hostKey"), startCommand = o.getString("start"), services = o.getString("services"),
                ),
                o.maybe("key"), o.maybe("passphrase"), o.maybe("publicKey"),
                (0 until commands.length()).map { c -> commands.getJSONObject(c).let { SavedCommandEntity(workspaceId = 0, label = it.getString("label"), command = it.getString("command")) } },
                Checks.import(o.getJSONObject("checks").toString(), 0).orEmpty(),
            )
        }
    }
}
