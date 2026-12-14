package app.panda.tv.kids

import java.net.ConnectException
import java.net.SocketTimeoutException
import javax.net.ssl.SSLHandshakeException
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class KidsApiTest {
    @Test fun hidesTransportDetails() {
        val message = KidsApi.userMessage(ConnectException("Failed to connect to /127.0.0.1:18125"))
        assertFalse(message.contains("127.0.0.1"))
        assertTrue(message.contains("网络"))
    }

    @Test fun distinguishesTimeoutFromCertificateFailure() {
        assertTrue(KidsApi.userMessage(SocketTimeoutException()).contains("超时"))
        assertTrue(KidsApi.userMessage(SSLHandshakeException("handshake")).contains("证书"))
    }
}
