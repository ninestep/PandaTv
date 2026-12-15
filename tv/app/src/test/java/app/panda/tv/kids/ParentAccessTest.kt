package app.panda.tv.kids

import app.panda.tv.model.Json
import app.panda.tv.tvbox.CloudDriveStore
import app.panda.tv.tvbox.TvBoxLanServer
import app.panda.tv.tvbox.TvBoxPhoneFixture
import app.panda.tv.tvbox.TvBoxStore
import java.io.File
import java.security.KeyFactory
import java.security.spec.MGF1ParameterSpec
import java.security.spec.X509EncodedKeySpec
import javax.crypto.Cipher
import javax.crypto.spec.OAEPParameterSpec
import javax.crypto.spec.PSource
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ParentAccessTest {
    @get:Rule val folder = TemporaryFolder()

    private fun encrypted(phone: TvBoxPhoneFixture, pin: String): String {
        val status = Json.parseObject(phone.post("/api/kids/status", "{}"))
        assertFalse(status.containsKey("intervalSeconds"))
        val (nonce, hex) = status.getValue("publicKey").toString().split('.')
        val key = KeyFactory.getInstance("RSA").generatePublic(
            X509EncodedKeySpec(hex.chunked(2).map { it.toInt(16).toByte() }.toByteArray()))
        val cipher = Cipher.getInstance("RSA/ECB/OAEPPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key,
            OAEPParameterSpec("SHA-256", "MGF1", MGF1ParameterSpec.SHA256, PSource.PSpecified.DEFAULT))
        return cipher.doFinal("$nonce:$pin".toByteArray()).joinToString("") { "%02x".format(it) }
    }

    @Test fun phonePairingDoesNotGrantParentAccess() {
        var now = 0L
        var saves = 0
        val file = File(folder.root, "parent")
        val access = ParentAccess(file, { action, _, _ ->
            if (action == "save") saves++
            mapOf("intervalSeconds" to 60)
        }, {}, { now })
        val server = TvBoxLanServer(TvBoxStore(File(folder.root, "routes")), CloudDriveStore(File(folder.root, "cloud")),
            onPushRoute = { _, _, _ -> error("Unexpected import") }, lanAddress = { "127.0.0.1" },
            managementKeyFile = File(folder.root, "phone"), managementPort = 0, parentAccess = access)
        try {
            val phone = TvBoxPhoneFixture(server.startManagement()!!.pairingUrl)
            val temporary = TvBoxPhoneFixture(server.startPairing().url)
            assertEquals(403, temporary.request("/api/kids/status", "{}").first)
            fun post(action: String, vararg data: Pair<String, String>) =
                phone.request("/api/kids/$action", Json.stringify(mapOf(*data)))
            fun login(action: String, pin: String): String {
                val result = post(action, "password" to encrypted(phone, pin))
                assertEquals(200, result.first)
                return Json.parseObject(result.second).getValue("session") as String
            }
            assertEquals(403, post("save").first)
            val session = login("setup", "135790")
            assertEquals(400, post("setup", "password" to encrypted(phone, "246801")).first)
            repeat(2) { assertEquals(200, post("save", "session" to session).first) }
            assertEquals(200, post("logout", "session" to session).first)
            assertEquals(403, post("save", "session" to session).first)
            assertEquals(400, post("unlock", "password" to encrypted(phone, "246801")).first)
            val second = login("unlock", "135790")
            val other = login("unlock", "135790")
            assertEquals(200, post("password", "session" to second, "password" to encrypted(phone, "246801")).first)
            assertEquals(403, post("save", "session" to other).first)
            now += 900_001L
            assertEquals(403, post("save", "session" to second).first)
            val third = login("unlock", "246801")
            val renewed = TvBoxPhoneFixture(server.resetManagementPairing()!!.pairingUrl)
            assertEquals(403, renewed.request("/api/kids/save", Json.stringify(mapOf("session" to third))).first)
            assertEquals(true, Json.parseObject(renewed.post("/api/kids/status", "{}"))["configured"])
            assertEquals(2, saves)
        } finally {
            server.stop()
        }
    }
}
