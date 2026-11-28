package io.github.gprot42.trupost.core.crypto

import org.bouncycastle.asn1.pkcs.PKCSObjectIdentifiers
import org.bouncycastle.asn1.sec.SECObjectIdentifiers
import org.bouncycastle.asn1.x500.X500Name
import org.bouncycastle.asn1.x509.BasicConstraints
import org.bouncycastle.asn1.x509.ExtendedKeyUsage
import org.bouncycastle.asn1.x509.Extension
import org.bouncycastle.asn1.x509.GeneralName
import org.bouncycastle.asn1.x509.GeneralNames
import org.bouncycastle.asn1.x509.KeyPurposeId
import org.bouncycastle.asn1.x509.KeyUsage
import org.bouncycastle.cert.X509CertificateHolder
import org.bouncycastle.cert.X509v3CertificateBuilder
import org.bouncycastle.crypto.AsymmetricCipherKeyPair
import org.bouncycastle.crypto.ec.CustomNamedCurves
import org.bouncycastle.crypto.engines.DESedeEngine
import org.bouncycastle.crypto.engines.RC2Engine
import org.bouncycastle.crypto.generators.ECKeyPairGenerator
import org.bouncycastle.crypto.generators.RSAKeyPairGenerator
import org.bouncycastle.crypto.modes.CBCBlockCipher
import org.bouncycastle.crypto.params.ECKeyGenerationParameters
import org.bouncycastle.crypto.params.ECNamedDomainParameters
import org.bouncycastle.crypto.params.RSAKeyGenerationParameters
import org.bouncycastle.crypto.util.PrivateKeyInfoFactory
import org.bouncycastle.crypto.util.SubjectPublicKeyInfoFactory
import org.bouncycastle.operator.ContentSigner
import org.bouncycastle.operator.DefaultDigestAlgorithmIdentifierFinder
import org.bouncycastle.operator.DefaultSignatureAlgorithmIdentifierFinder
import org.bouncycastle.operator.bc.BcRSAContentSignerBuilder
import org.bouncycastle.pkcs.PKCS12PfxPduBuilder
import org.bouncycastle.pkcs.PKCS12SafeBagBuilder
import org.bouncycastle.pkcs.bc.BcPKCS12MacCalculatorBuilder
import org.bouncycastle.pkcs.bc.BcPKCS12PBEOutputEncryptorBuilder
import java.io.File
import java.io.IOException
import java.math.BigInteger
import java.nio.file.Files
import java.security.SecureRandom
import java.util.Date
import java.util.concurrent.TimeUnit

/** The openssl program on this machine. Set SMIME_TEST_OPENSSL to another executable, or to "none" to test without one. */
internal class SmimeOpenSsl private constructor(private val executable: String, val version: String) {
    class Result(val exit: Int, val output: String)

    val isLibreSsl get() = version.startsWith("LibreSSL")

    fun run(directory: File, vararg args: String): Result {
        val process = ProcessBuilder(listOf(executable) + args).directory(directory).redirectErrorStream(true).start()
        process.outputStream.close()
        val output = String(process.inputStream.readBytes())
        if (!process.waitFor(120, TimeUnit.SECONDS)) process.destroyForcibly().waitFor()
        return Result(process.exitValue(), output)
    }

    companion object {
        fun find(): SmimeOpenSsl? {
            val executable = System.getenv("SMIME_TEST_OPENSSL") ?: "openssl"
            return try {
                val process = ProcessBuilder(executable, "version").redirectErrorStream(true).start()
                val version = String(process.inputStream.readBytes()).trim()
                if (process.waitFor(20, TimeUnit.SECONDS) && process.exitValue() == 0) SmimeOpenSsl(executable, version) else null
            } catch (ignored: IOException) {
                null
            }
        }
    }
}

/**
 * A small certificate authority and four people with mail certificates, made once per test run: by openssl where
 * there is one (so the files are what real tools write), otherwise by Bouncy Castle.
 */
internal object SmimeFixtures {
    const val PASSWORD = "p12 secret"

    /** [certFile] and [keyFile] (PEM, key unencrypted) exist only when openssl made the identity. */
    class Identity(val name: String, val email: String, val p12: ByteArray, val certDer: ByteArray, val certFile: File?, val keyFile: File?) {
        val password: CharArray get() = PASSWORD.toCharArray()
    }

    class All(val caDer: ByteArray, val caFile: File?, val alice: Identity, val bob: Identity, val carol: Identity, val ec: Identity)

    val openSsl: SmimeOpenSsl? by lazy { SmimeOpenSsl.find() }

    /** Where the openssl-made files live, and scratch space for tests that run openssl. */
    val directory: File by lazy {
        Files.createTempDirectory("smime").toFile().also { made -> Runtime.getRuntime().addShutdownHook(Thread { made.deleteRecursively() }) }
    }

    val all: All by lazy { openSsl?.let(::withOpenSsl) ?: withBouncyCastle() }

    // ---- openssl ----

    private fun must(openSsl: SmimeOpenSsl, vararg args: String) {
        val result = openSsl.run(directory, *args)
        check(result.exit == 0) { "openssl ${args.joinToString(" ")} failed:\n${result.output}" }
    }

    private fun withOpenSsl(openSsl: SmimeOpenSsl): All {
        // Config files rather than -addext, which older LibreSSL lacks.
        File(directory, "ca.cnf").writeText(
            """
            [req]
            distinguished_name = dn
            x509_extensions = ext
            prompt = no
            [dn]
            C = DE
            O = Smime Test
            CN = Smime Test CA
            [ext]
            basicConstraints = critical,CA:TRUE
            keyUsage = critical,keyCertSign,cRLSign
            subjectKeyIdentifier = hash
            """.trimIndent(),
        )
        must(openSsl, "req", "-x509", "-newkey", "rsa:2048", "-nodes", "-sha256", "-days", "30", "-config", "ca.cnf", "-keyout", "ca.key", "-out", "ca.pem")
        must(openSsl, "x509", "-in", "ca.pem", "-outform", "DER", "-out", "ca.der")
        return All(
            caDer = File(directory, "ca.der").readBytes(),
            caFile = File(directory, "ca.pem"),
            alice = openSslIdentity(openSsl, "alice", "Alice@Example.test", "keyEncipherment", "genrsa", "-out", "alice.key", "2048"),
            bob = openSslIdentity(openSsl, "bob", "bob@example.test", "keyEncipherment", "genrsa", "-out", "bob.key", "3072"),
            carol = openSslIdentity(openSsl, "carol", "carol@example.test", "keyEncipherment", "genrsa", "-out", "carol.key", "4096"),
            ec = openSslIdentity(openSsl, "ec", "ec@example.test", "keyAgreement", "ecparam", "-name", "prime256v1", "-genkey", "-noout", "-out", "ec.key"),
        )
    }

    private fun openSslIdentity(openSsl: SmimeOpenSsl, name: String, email: String, usage: String, vararg makeKey: String): Identity {
        must(openSsl, *makeKey)
        File(directory, "$name.ext").writeText(
            """
            basicConstraints = CA:FALSE
            keyUsage = critical,digitalSignature,$usage
            extendedKeyUsage = emailProtection
            subjectAltName = email:$email
            subjectKeyIdentifier = hash
            authorityKeyIdentifier = keyid
            """.trimIndent(),
        )
        val subject = "/C=DE/O=Smime Test/CN=${name.replaceFirstChar(Char::uppercase)}"
        must(openSsl, "req", "-new", "-sha256", "-key", "$name.key", "-subj", subject, "-out", "$name.csr")
        must(
            openSsl, "x509", "-req", "-sha256", "-days", "30", "-in", "$name.csr", "-CA", "ca.pem", "-CAkey", "ca.key", "-CAcreateserial",
            "-extfile", "$name.ext", "-out", "$name.pem",
        )
        must(openSsl, "x509", "-in", "$name.pem", "-outform", "DER", "-out", "$name.der")
        // Whatever this openssl writes by default: PBES2 with AES-256 from OpenSSL 3 on, 3DES and RC2 before and in LibreSSL.
        must(
            openSsl, "pkcs12", "-export", "-inkey", "$name.key", "-in", "$name.pem", "-certfile", "ca.pem", "-name", name,
            "-passout", "pass:$PASSWORD", "-out", "$name.p12",
        )
        fun made(extension: String) = File(directory, "$name.$extension")
        return Identity(name, email, made("p12").readBytes(), made("der").readBytes(), made("pem"), made("key"))
    }

    // ---- Bouncy Castle ----

    private val random = SecureRandom()
    private val caName = X500Name("C=DE,O=Smime Test,CN=Smime Test CA")
    private val notBefore get() = Date(System.currentTimeMillis() - 3_600_000)
    private val notAfter get() = Date(System.currentTimeMillis() + 30L * 24 * 3_600_000)

    private fun rsaKey(bits: Int): AsymmetricCipherKeyPair =
        RSAKeyPairGenerator().apply { init(RSAKeyGenerationParameters(BigInteger.valueOf(65_537), random, bits, 100)) }.generateKeyPair()

    private fun ecKey(): AsymmetricCipherKeyPair {
        val curve = ECNamedDomainParameters(SECObjectIdentifiers.secp256r1, CustomNamedCurves.getByName("secp256r1"))
        return ECKeyPairGenerator().apply { init(ECKeyGenerationParameters(curve, random)) }.generateKeyPair()
    }

    private fun withBouncyCastle(): All {
        val caKey = rsaKey(2048)
        val signatureAlgorithm = DefaultSignatureAlgorithmIdentifierFinder().find("SHA256withRSA")
        val digestAlgorithm = DefaultDigestAlgorithmIdentifierFinder().find(signatureAlgorithm)
        val signer = BcRSAContentSignerBuilder(signatureAlgorithm, digestAlgorithm).build(caKey.private)
        val caPublic = SubjectPublicKeyInfoFactory.createSubjectPublicKeyInfo(caKey.public)
        val ca = X509v3CertificateBuilder(caName, BigInteger.ONE, notBefore, notAfter, caName, caPublic)
            .addExtension(Extension.basicConstraints, true, BasicConstraints(true))
            .addExtension(Extension.keyUsage, true, KeyUsage(KeyUsage.keyCertSign or KeyUsage.cRLSign))
            .build(signer)
        return All(
            caDer = ca.encoded,
            caFile = null,
            alice = bouncyCastleIdentity("alice", "Alice@Example.test", rsaKey(2048), KeyUsage.keyEncipherment, ca, signer),
            bob = bouncyCastleIdentity("bob", "bob@example.test", rsaKey(2048), KeyUsage.keyEncipherment, ca, signer),
            carol = bouncyCastleIdentity("carol", "carol@example.test", rsaKey(2048), KeyUsage.keyEncipherment, ca, signer),
            ec = bouncyCastleIdentity("ec", "ec@example.test", ecKey(), KeyUsage.keyAgreement, ca, signer),
        )
    }

    private fun bouncyCastleIdentity(
        name: String,
        email: String,
        key: AsymmetricCipherKeyPair,
        usage: Int,
        ca: X509CertificateHolder,
        signer: ContentSigner,
    ): Identity {
        val subject = X500Name("C=DE,O=Smime Test,CN=${name.replaceFirstChar(Char::uppercase)}")
        val public = SubjectPublicKeyInfoFactory.createSubjectPublicKeyInfo(key.public)
        val certificate = X509v3CertificateBuilder(caName, BigInteger(64, random), notBefore, notAfter, subject, public)
            .addExtension(Extension.basicConstraints, false, BasicConstraints(false))
            .addExtension(Extension.keyUsage, true, KeyUsage(KeyUsage.digitalSignature or usage))
            .addExtension(Extension.extendedKeyUsage, false, ExtendedKeyUsage(KeyPurposeId.id_kp_emailProtection))
            .addExtension(Extension.subjectAlternativeName, false, GeneralNames(GeneralName(GeneralName.rfc822Name, email)))
            .build(signer)
        val password = PASSWORD.toCharArray()
        val tripleDes = CBCBlockCipher.newInstance(DESedeEngine())
        val keyProtection =
            BcPKCS12PBEOutputEncryptorBuilder(PKCSObjectIdentifiers.pbeWithSHAAnd3_KeyTripleDES_CBC, tripleDes)
        val rc2 = CBCBlockCipher.newInstance(RC2Engine())
        val certificateProtection =
            BcPKCS12PBEOutputEncryptorBuilder(PKCSObjectIdentifiers.pbeWithSHAAnd40BitRC2_CBC, rc2)
        val p12 = PKCS12PfxPduBuilder()
            .addData(PKCS12SafeBagBuilder(PrivateKeyInfoFactory.createPrivateKeyInfo(key.private), keyProtection.build(password)).build())
            .addEncryptedData(certificateProtection.build(password), arrayOf(PKCS12SafeBagBuilder(certificate).build(), PKCS12SafeBagBuilder(ca).build()))
            .build(BcPKCS12MacCalculatorBuilder(), password)
        return Identity(name, email, p12.encoded, certificate.encoded, null, null)
    }
}
