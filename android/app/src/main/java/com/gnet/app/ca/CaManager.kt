package com.gnet.app.ca

import android.content.Context
import android.util.Base64
import com.gnet.app.data.LogStore
import org.bouncycastle.asn1.x500.X500Name
import org.bouncycastle.asn1.x509.AuthorityKeyIdentifier
import org.bouncycastle.asn1.x509.BasicConstraints
import org.bouncycastle.asn1.x509.ExtendedKeyUsage
import org.bouncycastle.asn1.x509.Extension
import org.bouncycastle.asn1.x509.KeyPurposeId
import org.bouncycastle.asn1.x509.SubjectKeyIdentifier
import org.bouncycastle.asn1.x509.SubjectPublicKeyInfo
import org.bouncycastle.asn1.x509.GeneralName
import org.bouncycastle.asn1.x509.GeneralNames
import org.bouncycastle.asn1.x509.KeyUsage
import org.bouncycastle.cert.X509CertificateHolder
import org.bouncycastle.cert.jcajce.JcaX509CertificateConverter
import org.bouncycastle.cert.jcajce.JcaX509v3CertificateBuilder
import org.bouncycastle.jce.provider.BouncyCastleProvider
import org.bouncycastle.operator.ContentSigner
import org.bouncycastle.operator.jcajce.JcaContentSignerBuilder
import java.io.File
import java.math.BigInteger
import java.security.KeyFactory
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.PrivateKey
import java.security.SecureRandom
import java.security.Security
import java.security.cert.CertificateFactory
import java.security.cert.CertPathValidator
import java.security.cert.PKIXParameters
import java.security.cert.TrustAnchor
import java.security.cert.X509Certificate
import java.security.spec.ECGenParameterSpec
import java.security.spec.PKCS8EncodedKeySpec
import java.util.Date
import java.util.concurrent.ConcurrentHashMap
import javax.net.ssl.KeyManagerFactory
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocketFactory

/**
 * Per-user random CA.
 *
 * On first run a fresh EC P-256 keypair + self-signed root CA certificate
 * are generated on-device and stored ONLY in app-private storage
 * (filesDir/ca). Nothing is shipped with the app, nothing is shared between
 * users, and the private key never leaves the device. The user installs
 * ca.crt as a trusted root (guided from Settings); after that, G-net mints
 * short-lived per-domain leaf certificates on the fly for MITM.
 */
class CaManager(private val context: Context) {

    private val caDir = File(context.filesDir, "ca")
    private val certFile = File(caDir, "ca.crt")
    private val keyFile = File(caDir, "ca.key")

    @Volatile private var caCert: X509Certificate? = null
    @Volatile private var caKey: PrivateKey? = null

    private val leafCache = ConcurrentHashMap<String, SSLSocketFactory>()
    private val random = SecureRandom()

    init {
        installBundledBouncyCastle()
    }

    companion object {
        /**
         * Android ships its own stripped-down provider also named "BC"
         * (com.android.org.bouncycastle.*). It does NOT offer
         * SHA256withECDSA, so merely checking `getProvider("BC") == null`
         * left the bundled BouncyCastle uninstalled and every
         * setProvider("BC") call hit the stripped provider — crashing on
         * first launch with:
         *   NoSuchAlgorithmException: no such algorithm:
         *   SHA256WITHECDSA for provider BC
         *
         * Replace it with the bundled provider. It is appended (lowest
         * priority) rather than inserted first, so default algorithm
         * lookups still prefer Conscrypt; only explicit "BC" requests —
         * the certificate signer/converter below — use it.
         */
        fun installBundledBouncyCastle() {
            val existing = Security.getProvider(BouncyCastleProvider.PROVIDER_NAME)
            if (existing is BouncyCastleProvider) return
            if (existing != null) {
                Security.removeProvider(BouncyCastleProvider.PROVIDER_NAME)
            }
            Security.addProvider(BouncyCastleProvider())
        }
    }

    /**
     * Signer via the bundled BC provider, falling back to the platform
     * default provider (Conscrypt also offers SHA256withECDSA) so CA
     * generation can never take the app down over a provider quirk.
     */
    private fun contentSigner(key: PrivateKey?): ContentSigner =
        runCatching {
            JcaContentSignerBuilder("SHA256withECDSA")
                .setProvider(BouncyCastleProvider.PROVIDER_NAME)
                .build(key)
        }.getOrElse { e ->
            LogStore.log("ca", "BC signer unavailable (${e.message}), using platform provider")
            JcaContentSignerBuilder("SHA256withECDSA").build(key)
        }

    private fun convertCertificate(holder: X509CertificateHolder): X509Certificate =
        runCatching {
            JcaX509CertificateConverter()
                .setProvider(BouncyCastleProvider.PROVIDER_NAME)
                .getCertificate(holder)
        }.getOrElse { e ->
            LogStore.log("ca", "BC converter unavailable (${e.message}), using platform provider")
            JcaX509CertificateConverter().getCertificate(holder)
        }

    val exists: Boolean get() = certFile.exists() && keyFile.exists()

    /** Load existing CA, or generate a brand-new random one. */
    @Synchronized
    fun ensureCa(): X509Certificate {
        caCert?.let { return it }
        if (exists) {
            runCatching {
                val cert = CertificateFactory.getInstance("X.509")
                    .generateCertificate(certFile.inputStream()) as X509Certificate
                val key = KeyFactory.getInstance("EC")
                    .generatePrivate(PKCS8EncodedKeySpec(keyFile.readBytes()))
                caCert = cert; caKey = key
                LogStore.log("ca", "Loaded existing per-user CA")
                return cert
            }.onFailure { LogStore.log("ca", "Stored CA unreadable, regenerating: ${it.message}") }
        }
        return generate()
    }

    /** Force a new random CA (old one is destroyed). User must re-install. */
    @Synchronized
    fun regenerate(): X509Certificate {
        caCert = null; caKey = null
        leafCache.clear()
        certFile.delete(); keyFile.delete()
        return generate()
    }

    private fun generate(): X509Certificate {
        caDir.mkdirs()
        val keyPair = ecKeyPair()
        val now = System.currentTimeMillis()
        val subject = X500Name("CN=G-net CA, O=G-net")
        val builder = JcaX509v3CertificateBuilder(
            subject,
            BigInteger(64, random).or(BigInteger.ONE),
            Date(now - 60_000),
            Date(now + 10L * 365 * 24 * 3600 * 1000), // 10 years
            subject,
            keyPair.public,
        )
        builder.addExtension(Extension.basicConstraints, true, BasicConstraints(true))
        builder.addExtension(
            Extension.keyUsage, true,
            KeyUsage(KeyUsage.keyCertSign or KeyUsage.cRLSign),
        )
        val caSpki = SubjectPublicKeyInfo.getInstance(keyPair.public.encoded)
        // SKI = SHA-1 of the subjectPublicKey BIT STRING contents.
        val skiDigest = java.security.MessageDigest.getInstance("SHA-1")
            .digest(caSpki.publicKeyData.bytes)
        builder.addExtension(
            Extension.subjectKeyIdentifier, false,
            SubjectKeyIdentifier(skiDigest),
        )
        builder.addExtension(
            Extension.authorityKeyIdentifier, false,
            AuthorityKeyIdentifier(caSpki),
        )
        val cert = convertCertificate(builder.build(contentSigner(keyPair.private)))

        certFile.writeText(pem("CERTIFICATE", cert.encoded))
        keyFile.writeBytes(keyPair.private.encoded) // PKCS#8, app-private
        caCert = cert; caKey = keyPair.private
        LogStore.log("ca", "Generated new random per-user CA")
        return cert
    }

    fun caCertPem(): String {
        ensureCa()
        return certFile.readText()
    }

    /**
     * Is our CA in Android's user trust store? Compares encoded certs
     * against every alias in AndroidCAStore. Tells the user whether an
     * HTTPS failure is a trust problem (not installed) or a MITM problem.
     */
    fun isCaInstalled(): Boolean = runCatching {
        val ours = ensureCa().encoded
        val store = KeyStore.getInstance("AndroidCAStore")
        store.load(null, null)
        store.aliases().toList().any { alias ->
            runCatching {
                store.getCertificate(alias)?.encoded?.contentEquals(ours)
            }.getOrNull() == true
        }
    }.onFailure {
        LogStore.log("ca", "CA install check failed: ${it.message}")
    }.getOrDefault(false)

    fun caFingerprintSha256(): String {
        val cert = ensureCa()
        val digest = java.security.MessageDigest.getInstance("SHA-256")
            .digest(cert.encoded)
        return digest.joinToString(":") { "%02X".format(it) }
    }

    /** SSLContext factory that presents a leaf cert for [host], signed by
     *  the per-user CA. Cached per host (bounded). */
    fun serverSocketFactoryFor(host: String): SSLSocketFactory {
        ensureCa()
        leafCache[host]?.let { return it }
        if (leafCache.size > 256) leafCache.clear()

        val (leaf, leafKey) = mintLeaf(host)
        val ks = KeyStore.getInstance(KeyStore.getDefaultType())
        ks.load(null, null)
        ks.setKeyEntry(
            "leaf", leafKey, charArrayOf(),
            arrayOf<java.security.cert.Certificate>(leaf, caCert!!),
        )
        val kmf = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm())
        kmf.init(ks, charArrayOf())
        val ctx = SSLContext.getInstance("TLS")
        ctx.init(kmf.keyManagers, null, random)
        val factory = ctx.socketFactory
        leafCache[host] = factory
        return factory
    }

    /** Mint a leaf cert + key for [host], signed by the per-user CA. */
    private fun mintLeaf(host: String): Pair<X509Certificate, PrivateKey> {
        ensureCa()
        val leafKeys = ecKeyPair()
        val now = System.currentTimeMillis()
        // Issuer MUST be the CA subject DN byte-for-byte. Do NOT round-trip
        // through subjectX500Principal.name: Java renders it
        // "O=G-net,CN=G-net CA" and BouncyCastle's X500Name(String) then
        // encodes the RDNs in that order — reversed vs the CA subject
        // ("CN=G-net CA, O=G-net" as built in generate()). The leaf
        // signature was valid but the issuer DN never matched the CA
        // subject, so chain building failed for EVERY site and clients
        // sent CERTIFICATE_UNKNOWN (verified: openssl error 20 /
        // CertPathValidator "does not chain" old way, OK new way).
        // Parse the encoded DN instead — exact bytes, no reordering.
        val issuer = X500Name.getInstance(
            caCert!!.subjectX500Principal.encoded,
        )
        val builder = JcaX509v3CertificateBuilder(
            issuer,
            BigInteger(64, random).or(BigInteger.ONE),
            Date(now - 60_000),
            Date(now + 397L * 24 * 3600 * 1000),
            X500Name("CN=$host"),
            leafKeys.public,
        )
        builder.addExtension(Extension.basicConstraints, true, BasicConstraints(false))
        builder.addExtension(
            Extension.keyUsage, true,
            KeyUsage(KeyUsage.digitalSignature or KeyUsage.keyEncipherment),
        )
        val san = if (isIpLiteral(host)) GeneralName(GeneralName.iPAddress, host)
                  else GeneralName(GeneralName.dNSName, host)
        builder.addExtension(
            Extension.subjectAlternativeName, false, GeneralNames(san),
        )
        // Chrome requires EKU serverAuth on leaf certs; without it the
        // MITM cert is rejected even when the CA is trusted.
        builder.addExtension(
            Extension.extendedKeyUsage, false,
            ExtendedKeyUsage(KeyPurposeId.id_kp_serverAuth),
        )
        builder.addExtension(
            Extension.authorityKeyIdentifier, false,
            AuthorityKeyIdentifier(
                SubjectPublicKeyInfo.getInstance(caCert!!.publicKey.encoded),
            ),
        )
        val leaf = convertCertificate(builder.build(contentSigner(caKey)))
        return leaf to leafKeys.private
    }

    /**
     * Local MITM self-test (no network): mint a leaf for a test host
     * through the exact production path and validate the chain against
     * our CA with PKIX, like a TLS client would. Returns a human
     * result for Settings. Catches issuer-DN/extension regressions
     * on-device without needing Chrome.
     */
    fun selfTestMitm(): String {
        val ca = ensureCa()
        // Force a fresh leaf (bypass cache) via a unique test host.
        val leaf = mintLeaf("mitm-self-test.invalid").first
        val path = CertificateFactory.getInstance("X.509")
            .generateCertPath(listOf(leaf))
        val params = PKIXParameters(setOf(TrustAnchor(ca, null)))
        params.isRevocationEnabled = false
        CertPathValidator.getInstance("PKIX").validate(path, params)
        val installed = isCaInstalled()
        return "Leaf chain OK (issuer matches CA, PKIX validates). " +
            if (installed) {
                "CA is installed — HTTPS interception should work " +
                    "in Chrome."
            } else {
                "But the CA is NOT installed yet — install it as " +
                    "\"CA certificate\" or Chrome will still reject HTTPS."
            }
    }

    private fun ecKeyPair(): KeyPair {
        val gen = KeyPairGenerator.getInstance("EC")
        gen.initialize(ECGenParameterSpec("secp256r1"), random)
        return gen.generateKeyPair()
    }

    private fun isIpLiteral(host: String): Boolean =
        host.matches(Regex("""\d+\.\d+\.\d+\.\d+""")) || host.contains(':')

    private fun pem(type: String, der: ByteArray): String {
        val b64 = Base64.encodeToString(der, Base64.NO_WRAP)
        val lines = b64.chunked(64).joinToString("\n")
        return "-----BEGIN $type-----\n$lines\n-----END $type-----\n"
    }
}
