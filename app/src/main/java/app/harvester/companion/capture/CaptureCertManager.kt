package app.harvester.companion.capture

import android.content.Context
import android.content.Intent
import android.os.Build
import android.security.KeyChain
import android.util.LruCache
import app.harvester.companion.DownloadHelper
import org.bouncycastle.asn1.x500.X500Name
import org.bouncycastle.asn1.x509.BasicConstraints
import org.bouncycastle.asn1.x509.ExtendedKeyUsage
import org.bouncycastle.asn1.x509.Extension
import org.bouncycastle.asn1.x509.GeneralName
import org.bouncycastle.asn1.x509.GeneralNames
import org.bouncycastle.asn1.x509.KeyPurposeId
import org.bouncycastle.asn1.x509.KeyUsage
import org.bouncycastle.cert.jcajce.JcaX509CertificateConverter
import org.bouncycastle.cert.jcajce.JcaX509ExtensionUtils
import org.bouncycastle.cert.jcajce.JcaX509v3CertificateBuilder
import org.bouncycastle.jce.provider.BouncyCastleProvider
import org.bouncycastle.operator.jcajce.JcaContentSignerBuilder
import java.io.ByteArrayInputStream
import java.io.File
import java.math.BigInteger
import java.net.Socket
import java.security.KeyFactory
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.PrivateKey
import java.security.SecureRandom
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import java.security.spec.PKCS8EncodedKeySpec
import java.util.Date
import javax.net.ssl.KeyManagerFactory
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocket
import javax.net.ssl.TrustManagerFactory
import javax.net.ssl.X509TrustManager

// --- Section: CaptureCertManager ---

/**
 * Generates and manages UH Browser's local Capture Root CA and ephemeral leaf TLS certificates
 * using BouncyCastle without mutating Android's global Conscrypt TLS provider ordering.
 */
internal class CaptureCertManager(context: Context) {

    companion object {
        private const val CA_DIR = "uh_mitm_ca"
        private const val CA_CERT_FILE = "uh_capture_root_ca.crt"
        private const val CA_KEY_FILE = "uh_capture_root_ca.pk8"
        private const val CA_COMMON_NAME = "UH Capture Local Root CA"
        private const val LEAF_CACHE_SIZE = 64
        private val IP_LITERAL_RE = Regex("""^(?:\d{1,3}\.){3}\d{1,3}$|^[0-9a-fA-F:]+$""")

        @Volatile
        private var instance: CaptureCertManager? = null

        fun getInstance(ctx: Context): CaptureCertManager =
            instance ?: synchronized(this) {
                instance ?: CaptureCertManager(ctx.applicationContext).also { instance = it }
            }
    }

    private val appContext = context.applicationContext
    private val bcProvider = BouncyCastleProvider()
    private val random = SecureRandom()
    private val caLock = Any()
    private val leafCache = LruCache<String, SSLContext>(LEAF_CACHE_SIZE)

    @Volatile
    private var caCert: X509Certificate? = null
    @Volatile
    private var caPrivateKey: PrivateKey? = null

    fun ensureCaReady(): Pair<X509Certificate, PrivateKey> {
        val existingCert = caCert
        val existingKey = caPrivateKey
        if (existingCert != null && existingKey != null) {
            return existingCert to existingKey
        }
        synchronized(caLock) {
            val recheckCert = caCert
            val recheckKey = caPrivateKey
            if (recheckCert != null && recheckKey != null) {
                return recheckCert to recheckKey
            }
            val dir = File(appContext.filesDir, CA_DIR).apply { mkdirs() }
            val certFile = File(dir, CA_CERT_FILE)
            val keyFile = File(dir, CA_KEY_FILE)

            if (certFile.exists() && keyFile.exists()) {
                val loaded = runCatching {
                    val cert = CertificateFactory.getInstance("X.509")
                        .generateCertificate(ByteArrayInputStream(certFile.readBytes())) as X509Certificate
                    cert.checkValidity()
                    val key = KeyFactory.getInstance("RSA")
                        .generatePrivate(PKCS8EncodedKeySpec(keyFile.readBytes()))
                    cert to key
                }.getOrNull()
                if (loaded != null) {
                    caCert = loaded.first
                    caPrivateKey = loaded.second
                    return loaded
                }
            }

            val generated = generateRootCa()
            runCatching {
                certFile.writeBytes(generated.first.encoded)
                keyFile.writeBytes(generated.second.encoded)
            }
            caCert = generated.first
            caPrivateKey = generated.second
            return generated
        }
    }

    fun isCaTrustedByDevice(): Boolean {
        val (cert, _) = runCatching { ensureCaReady() }.getOrNull() ?: return false
        val expectedBytes = cert.encoded
        return runCatching {
            val tmf = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm())
            tmf.init(null as KeyStore?)
            tmf.trustManagers.filterIsInstance<X509TrustManager>().any { tm ->
                tm.acceptedIssuers.any { issuer -> issuer.encoded.contentEquals(expectedBytes) }
            }
        }.getOrDefault(false)
    }

    fun createInstallCaIntent(): Intent? {
        val (cert, _) = runCatching { ensureCaReady() }.getOrNull() ?: return null
        return runCatching {
            KeyChain.createInstallIntent().apply {
                putExtra(KeyChain.EXTRA_CERTIFICATE, cert.encoded)
                putExtra(KeyChain.EXTRA_NAME, CA_COMMON_NAME)
            }
        }.getOrNull()
    }

    fun saveCaCertificateToDownloads(): Boolean {
        val (cert, _) = runCatching { ensureCaReady() }.getOrNull() ?: return false
        return DownloadHelper.saveBytesToDownloads(
            ctx = appContext,
            filename = "UH_Capture_Local_Root_CA.crt",
            bytes = cert.encoded,
            mime = "application/x-x509-ca-cert",
            subfolder = "UH/CaptureStudio",
        )
    }

    fun wrapClientSocketAsTlsServer(clientSocket: Socket, hostname: String): SSLSocket {
        val cleanHost = hostname.trim().lowercase().ifBlank { "localhost" }
        val sslContext = getOrBuildLeafSslContext(cleanHost)
        val sslSocket = sslContext.socketFactory.createSocket(
            clientSocket,
            clientSocket.inetAddress?.hostAddress ?: cleanHost,
            clientSocket.port,
            false,
        ) as SSLSocket
        sslSocket.useClientMode = false
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val params = sslSocket.sslParameters
            params.applicationProtocols = arrayOf("http/1.1")
            sslSocket.sslParameters = params
        }
        return sslSocket
    }

    private fun getOrBuildLeafSslContext(hostname: String): SSLContext {
        synchronized(leafCache) {
            leafCache.get(hostname)?.let { return it }
        }
        val (rootCert, rootKey) = ensureCaReady()
        val keyPair = generateRsa2048()
        val now = System.currentTimeMillis()
        val notBefore = Date(now - 86_400_000L)
        val notAfter = Date(now + 365L * 86_400_000L)
        val serial = BigInteger(64, random).abs().add(BigInteger.ONE)

        val subject = X500Name("CN=$hostname, O=UH Browser Local Capture")
        val issuer = X500Name(rootCert.subjectX500Principal.name)
        val builder = JcaX509v3CertificateBuilder(issuer, serial, notBefore, notAfter, subject, keyPair.public)
        val extUtils = JcaX509ExtensionUtils()
        builder.addExtension(Extension.basicConstraints, true, BasicConstraints(false))
        builder.addExtension(
            Extension.keyUsage,
            true,
            KeyUsage(KeyUsage.digitalSignature or KeyUsage.keyEncipherment),
        )
        builder.addExtension(
            Extension.extendedKeyUsage,
            false,
            ExtendedKeyUsage(KeyPurposeId.id_kp_serverAuth),
        )
        builder.addExtension(
            Extension.authorityKeyIdentifier,
            false,
            extUtils.createAuthorityKeyIdentifier(rootCert.publicKey),
        )
        builder.addExtension(
            Extension.subjectKeyIdentifier,
            false,
            extUtils.createSubjectKeyIdentifier(keyPair.public),
        )
        val sanType = if (IP_LITERAL_RE.matches(hostname)) GeneralName.iPAddress else GeneralName.dNSName
        builder.addExtension(
            Extension.subjectAlternativeName,
            false,
            GeneralNames(GeneralName(sanType, hostname)),
        )

        val signer = JcaContentSignerBuilder("SHA256WithRSA")
            .setProvider(bcProvider)
            .build(rootKey)
        val leafCert = JcaX509CertificateConverter()
            .setProvider(bcProvider)
            .getCertificate(builder.build(signer))

        val pass = CharArray(0)
        val keyStore = KeyStore.getInstance("PKCS12").apply {
            load(null, null)
            setKeyEntry("leaf", keyPair.private, pass, arrayOf(leafCert, rootCert))
        }
        val kmf = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm()).apply {
            init(keyStore, pass)
        }
        val sslContext = SSLContext.getInstance("TLS").apply {
            init(kmf.keyManagers, null, random)
        }
        synchronized(leafCache) {
            leafCache.put(hostname, sslContext)
        }
        return sslContext
    }

    private fun generateRootCa(): Pair<X509Certificate, PrivateKey> {
        val keyPair = generateRsa2048()
        val now = System.currentTimeMillis()
        val notBefore = Date(now - 86_400_000L)
        val notAfter = Date(now + 1825L * 86_400_000L)
        val serial = BigInteger(64, random).abs().add(BigInteger.ONE)
        val subject = X500Name("CN=$CA_COMMON_NAME, O=UH Browser, C=US")

        val builder = JcaX509v3CertificateBuilder(subject, serial, notBefore, notAfter, subject, keyPair.public)
        val extUtils = JcaX509ExtensionUtils()
        builder.addExtension(Extension.basicConstraints, true, BasicConstraints(true))
        builder.addExtension(
            Extension.keyUsage,
            true,
            KeyUsage(KeyUsage.keyCertSign or KeyUsage.cRLSign or KeyUsage.digitalSignature),
        )
        builder.addExtension(
            Extension.subjectKeyIdentifier,
            false,
            extUtils.createSubjectKeyIdentifier(keyPair.public),
        )

        val signer = JcaContentSignerBuilder("SHA256WithRSA")
            .setProvider(bcProvider)
            .build(keyPair.private)
        val rootCert = JcaX509CertificateConverter()
            .setProvider(bcProvider)
            .getCertificate(builder.build(signer))
        return rootCert to keyPair.private
    }

    private fun generateRsa2048(): KeyPair {
        val gen = KeyPairGenerator.getInstance("RSA")
        gen.initialize(2048, random)
        return gen.generateKeyPair()
    }
}
