package com.noel.ocamino

import java.io.File
import java.security.MessageDigest
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import javax.xml.parsers.DocumentBuilderFactory
import javax.xml.xpath.XPathFactory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class StelaTlsTest {
    private val main = File("src/main")
    private val root = "digicert_tls_rsa4096_root_g5"

    @Test fun theOnlyAdditionalTrustAnchorIsThePublishedDigiCertRoot() {
        val ca = main.resolve("res/raw/$root.pem").inputStream().use {
            CertificateFactory.getInstance("X.509").generateCertificates(it).single() as X509Certificate
        }
        assertTrue(ca.basicConstraints >= 0)
        ca.verify(ca.publicKey)
        val sha256 = MessageDigest.getInstance("SHA-256").digest(ca.encoded)
        assertEquals(
            "371a00dc0533b3721a7eeb40e8419e70799d2b0a0f2c1d80693165f7cec4ad75",
            sha256.joinToString("") { "%02x".format(it) },
        )
    }

    @Test fun onlyTheExactStelaHostGetsTheExtraRootOnOlderAndroid() {
        val xml = DocumentBuilderFactory.newInstance().newDocumentBuilder()
        val manifest = xml.parse(main.resolve("AndroidManifest.xml"))
        val app = manifest.getElementsByTagName("application").item(0)
        assertEquals("@xml/network_security_config", app.attributes.getNamedItem("android:networkSecurityConfig").nodeValue)

        val old = xml.parse(main.resolve("res/xml/network_security_config.xml"))
        val path = XPathFactory.newInstance().newXPath()
        fun read(expr: String) = path.evaluate(expr, old)
        assertEquals("1", read("count(//domain-config)"))
        assertEquals("1", read("count(//domain)"))
        assertEquals("bus.stela.gal", read("//domain-config/domain[@includeSubdomains='false']"))
        assertEquals("false", read("//domain-config/@cleartextTrafficPermitted"))
        assertEquals("2", read("count(//certificates)"))
        assertEquals("1", read("count(//domain-config/trust-anchors/certificates[@src='system'])"))
        assertEquals("1", read("count(//domain-config/trust-anchors/certificates[@src='@raw/$root'])"))
        val modern = xml.parse(main.resolve("res/xml-v34/network_security_config.xml"))
        assertEquals("0", path.evaluate("count(//certificates)", modern))
    }
}
