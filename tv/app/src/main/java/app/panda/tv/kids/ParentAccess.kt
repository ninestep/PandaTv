package app.panda.tv.kids

import app.panda.tv.storage.writeAtomic
import java.io.File
import java.security.KeyPairGenerator
import java.security.MessageDigest
import java.security.SecureRandom
import java.security.spec.MGF1ParameterSpec
import java.util.UUID
import java.util.concurrent.TimeUnit
import javax.crypto.Cipher
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.OAEPParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.PSource

/** 手机配对只授予进入密码页的权限，管理会话只保留在内存。 */
class ParentAccess(
    private val file: File,
    private val manage: (String, Map<String, Any?>, String) -> Map<String, Any?>,
    private val close: (String) -> Unit,
    private val now: () -> Long = { TimeUnit.NANOSECONDS.toMillis(System.nanoTime()) },
) {
    class Locked : Exception("请重新输入家长密码")

    private val key by lazy { KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }.generateKeyPair() }
    private val challenges = linkedMapOf<String, Long>()
    private val sessions = linkedMapOf<String, Long>()
    private var failures = 0
    private var retryAt = 0L

    @Synchronized fun reset() {
        sessions.keys.forEach(close)
        sessions.clear()
        challenges.clear()
    }

    private fun expire() {
        val at = now()
        challenges.entries.removeAll { it.value <= at }
        sessions.filterValues { it <= at }.keys.forEach { sessions.remove(it); close(it) }
    }

    fun request(action: String, body: Map<String, Any?>): Map<String, Any?> {
        val token = synchronized(this) {
            expire()
            if (action == "status") {
                val nonce = UUID.randomUUID().toString()
                if (challenges.size >= 32) challenges.remove(challenges.keys.first())
                challenges[nonce] = now() + 60_000L
                return mapOf("configured" to file.exists(), "publicKey" to (nonce + "." + key.public.encoded.hex()))
            }
            if (action == "setup" || action == "unlock") {
                require((action == "unlock") == file.exists()) { "设置状态已变化，请重新进入儿童管理" }
                require(now() >= retryAt) { "密码错误次数过多，请稍后再试" }
                val pin = decrypt(body)
                if (action == "setup") save(pin)
                else if (!matches(pin)) {
                    if (++failures >= 5) {
                        retryAt = now() + 60_000L
                        failures = 0
                        throw IllegalArgumentException("已连续输错 5 次，请 1 分钟后重试")
                    }
                    throw IllegalArgumentException("家长密码错误")
                }
                failures = 0
                val id = UUID.randomUUID().toString()
                if (sessions.size >= 8) sessions.keys.first().let { sessions.remove(it); close(it) }
                sessions[id] = now() + SESSION_MS
                return manage("config", emptyMap(), id) + ("session" to id)
            }
            val id = body["session"] as? String ?: throw Locked()
            if (id !in sessions) throw Locked()
            if (action == "logout") {
                sessions.remove(id)
                close(id)
                return emptyMap()
            }
            if (action == "password") {
                save(decrypt(body))
                sessions.keys.filter { it != id }.forEach { sessions.remove(it); close(it) }
                challenges.clear()
            } else require(action in setOf("save", "pair", "poll", "cancel")) { "不支持的管理操作" }
            sessions[id] = now() + SESSION_MS
            if (action == "password") return emptyMap()
            id
        }
        return manage(action, body, token)
    }

    private fun decrypt(body: Map<String, Any?>): String {
        val encrypted = body["password"] as? String
        require(encrypted != null && encrypted.length == 512) { "请重新输入家长密码" }
        val plain = try {
            val cipher = Cipher.getInstance("RSA/ECB/OAEPPadding")
            cipher.init(Cipher.DECRYPT_MODE, key.private,
                OAEPParameterSpec("SHA-256", "MGF1", MGF1ParameterSpec.SHA256, PSource.PSpecified.DEFAULT))
            String(cipher.doFinal(encrypted.bytes()), Charsets.US_ASCII)
        } catch (e: java.security.GeneralSecurityException) {
            throw IllegalArgumentException("验证失败，请重新进入儿童管理", e)
        }
        require(challenges.remove(plain.substringBefore(':')) != null) { "验证已过期，请重试" }
        return plain.substringAfter(':').also { require(it.matches(Regex("[0-9]{6}"))) { "请输入 6 位数字密码" } }
    }

    private fun save(pin: String) {
        val salt = ByteArray(16).also { SecureRandom().nextBytes(it) }
        val algorithm = if (runCatching { SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256") }.isSuccess)
            "PBKDF2WithHmacSHA256" else "PBKDF2WithHmacSHA1"
        val record = listOf(algorithm, salt.hex(), derive(pin, salt, algorithm).hex()).joinToString(":")
        writeAtomic(file, record.toByteArray(Charsets.US_ASCII))
        failures = 0
        retryAt = 0L
    }

    private fun matches(pin: String): Boolean {
        val parts = file.readText(Charsets.US_ASCII).split(':')
        check(parts.size == 3) { "家长密码记录异常" }
        return MessageDigest.isEqual(derive(pin, parts[1].bytes(), parts[0]), parts[2].bytes())
    }

    private fun derive(pin: String, salt: ByteArray, algorithm: String): ByteArray {
        val spec = PBEKeySpec(pin.toCharArray(), salt, 600_000, 256)
        return try { SecretKeyFactory.getInstance(algorithm).generateSecret(spec).encoded }
        finally { spec.clearPassword() }
    }

    private fun String.bytes() = chunked(2).map { it.toIntOrNull(16)?.toByte() ?: error("验证数据无效") }.toByteArray()
    private fun ByteArray.hex() = joinToString("") { (it.toInt() and 255).toString(16).padStart(2, '0') }

    private companion object { const val SESSION_MS = 15 * 60_000L }
}
