package io.github.gprot42.trupost.core.crypto

import org.bouncycastle.asn1.ASN1ObjectIdentifier
import org.bouncycastle.asn1.ASN1OctetString
import org.bouncycastle.asn1.nist.NISTObjectIdentifiers
import org.bouncycastle.asn1.pkcs.PBES2Parameters
import org.bouncycastle.asn1.pkcs.PBKDF2Params
import org.bouncycastle.asn1.pkcs.PKCS12PBEParams
import org.bouncycastle.asn1.pkcs.PKCSObjectIdentifiers
import org.bouncycastle.asn1.pkcs.PrivateKeyInfo
import org.bouncycastle.asn1.x509.AlgorithmIdentifier
import org.bouncycastle.cert.X509CertificateHolder
import org.bouncycastle.crypto.BlockCipher
import org.bouncycastle.crypto.Digest
import org.bouncycastle.crypto.PBEParametersGenerator
import org.bouncycastle.crypto.digests.SHA1Digest
import org.bouncycastle.crypto.digests.SHA224Digest
import org.bouncycastle.crypto.digests.SHA256Digest
import org.bouncycastle.crypto.digests.SHA384Digest
import org.bouncycastle.crypto.digests.SHA512Digest
import org.bouncycastle.crypto.engines.AESEngine
import org.bouncycastle.crypto.engines.DESedeEngine
import org.bouncycastle.crypto.engines.RC2Engine
import org.bouncycastle.crypto.generators.PKCS12ParametersGenerator
import org.bouncycastle.crypto.generators.PKCS5S2ParametersGenerator
import org.bouncycastle.crypto.io.CipherInputStream
import org.bouncycastle.crypto.macs.HMac
import org.bouncycastle.crypto.modes.CBCBlockCipher
import org.bouncycastle.crypto.paddings.PKCS7Padding
import org.bouncycastle.crypto.paddings.PaddedBufferedBlockCipher
import org.bouncycastle.crypto.params.AsymmetricKeyParameter
import org.bouncycastle.crypto.params.ECPrivateKeyParameters
import org.bouncycastle.crypto.params.ECPublicKeyParameters
import org.bouncycastle.crypto.params.KeyParameter
import org.bouncycastle.crypto.params.ParametersWithIV
import org.bouncycastle.crypto.params.RSAKeyParameters
import org.bouncycastle.crypto.util.PrivateKeyFactory
import org.bouncycastle.crypto.util.PublicKeyFactory
import org.bouncycastle.math.ec.FixedPointCombMultiplier
import org.bouncycastle.operator.InputDecryptor
import org.bouncycastle.operator.InputDecryptorProvider
import org.bouncycastle.operator.OperatorCreationException
import org.bouncycastle.operator.bc.BcDefaultDigestProvider
import org.bouncycastle.pkcs.PKCS12PfxPdu
import org.bouncycastle.pkcs.PKCS12SafeBagFactory
import org.bouncycastle.pkcs.PKCS8EncryptedPrivateKeyInfo
import org.bouncycastle.pkcs.bc.BcPKCS12PBMac1CalculatorBuilderProvider
import org.bouncycastle.util.Arrays
import java.io.InputStream

/** A certificate, its private key, and the other certificates that came in the same PKCS#12 file. */
internal class SmimeIdentity(
    val certificate: X509CertificateHolder,
    val key: AsymmetricKeyParameter,
    val privateKeyInfo: PrivateKeyInfo,
    /** The issuers leading up from [certificate] as far as the file has them, then anything unrelated. */
    val chain: List<X509CertificateHolder>,
)

/**
 * Reads PKCS#12 files with Bouncy Castle's lightweight classes only. The platform keystore on older Android can't
 * open the files OpenSSL 3 writes (PBES2 with AES, SHA-256 MAC). Bouncy Castle parses the structure; the password-based
 * decryption is done here, because its lightweight operators stop at the legacy 3DES/RC2 schemes.
 */
internal object SmimeIdentities {
    fun read(pkcs12: ByteArray, password: CharArray): SmimeIdentity {
        val pfx = SmimeCerts.orNull { PKCS12PfxPdu(pkcs12) } ?: throw SmimeException.Malformed("Not a PKCS#12 file")
        val passwords = passwordForms(password).filter { !pfx.hasMac() || macValid(pfx, password, it) }
        var failure: Exception? = null
        for (pkcs12Password in passwords) {
            val contents = try {
                contents(pfx, Pkcs12Decryptors(password, pkcs12Password))
            } catch (@Suppress("TooGenericExceptionCaught") e: Exception) {
                failure = e
                null
            }
            if (contents != null) return identity(contents)
        }
        // The MAC, when there is one, vouches for the password; without one a wrong password only shows as unreadable contents.
        throw if (failure != null && pfx.hasMac()) SmimeException.Malformed("Unreadable PKCS#12 file", failure) else SmimeException.WrongPassword()
    }

    /**
     * The password as PKCS#12's own key derivation takes it (UTF-16 with a terminator), in each spelling found in
     * the wild. An empty password is no bytes at all or the bare terminator (OpenSSL). Beyond ASCII, OpenSSL before
     * 1.1 and LibreSSL widen each UTF-8 byte to a character of its own.
     */
    private fun passwordForms(password: CharArray): List<ByteArray> {
        val forms = mutableListOf(PBEParametersGenerator.PKCS12PasswordToBytes(password))
        if (password.isEmpty()) forms += ByteArray(2)
        if (password.any { it.code > 0x7F }) {
            val bytewise = String(password).toByteArray(Charsets.UTF_8).map { (it.toInt() and 0xFF).toChar() }.toCharArray()
            forms += PBEParametersGenerator.PKCS12PasswordToBytes(bytewise)
        }
        return forms
    }

    private fun identity(contents: Pair<List<PrivateKeyInfo>, List<X509CertificateHolder>>): SmimeIdentity {
        val (keys, certificates) = contents
        return keys.firstNotNullOfOrNull { info ->
            val key = SmimeCerts.orNull { PrivateKeyFactory.createKey(info) }
            val own = key?.let { certificates.firstOrNull { certificate -> belongs(certificate, key) } }
            if (key != null && own != null) SmimeIdentity(own, key, info, chain(own, certificates.filter { it != own }.distinct())) else null
        } ?: throw SmimeException.Malformed("The PKCS#12 file has no certificate with a matching RSA or EC private key")
    }

    private fun macValid(pfx: PKCS12PfxPdu, password: CharArray, pkcs12Password: ByteArray): Boolean = SmimeCerts.orNull {
        if (pfx.macAlgorithmID.algorithm == PKCSObjectIdentifiers.id_PBMAC1) {
            pfx.isMacValid(BcPKCS12PBMac1CalculatorBuilderProvider(), password)
        } else {
            val structure = pfx.toASN1Structure()
            val mac = structure.macData
            val digest = BcDefaultDigestProvider.INSTANCE.get(mac.mac.algorithmId)
            val generator = PKCS12ParametersGenerator(digest)
            generator.init(pkcs12Password, mac.salt, mac.iterationCount.intValueExact())
            val hmac = HMac(digest)
            hmac.init(generator.generateDerivedMacParameters(digest.digestSize * 8))
            val signed = ASN1OctetString.getInstance(structure.authSafe.content).octets
            hmac.update(signed, 0, signed.size)
            Arrays.constantTimeAreEqual(ByteArray(hmac.macSize).also { hmac.doFinal(it, 0) }, mac.mac.digest)
        }
    } == true

    private fun contents(pfx: PKCS12PfxPdu, decryptors: InputDecryptorProvider): Pair<List<PrivateKeyInfo>, List<X509CertificateHolder>> {
        val keys = mutableListOf<PrivateKeyInfo>()
        val certificates = mutableListOf<X509CertificateHolder>()
        for (info in pfx.contentInfos) {
            val bags = when (info.contentType) {
                PKCSObjectIdentifiers.encryptedData -> PKCS12SafeBagFactory(info, decryptors)
                PKCSObjectIdentifiers.data -> PKCS12SafeBagFactory(info)
                else -> continue
            }
            for (bag in bags.safeBags) {
                when (val value = bag.bagValue) {
                    is X509CertificateHolder -> certificates += value
                    is PrivateKeyInfo -> keys += value
                    is PKCS8EncryptedPrivateKeyInfo -> keys += value.decryptPrivateKeyInfo(decryptors)
                }
            }
        }
        return keys to certificates
    }

    /** Whether [key] is the private half of the certificate's public key. Friendly names and key ids in the file are only hints. */
    private fun belongs(certificate: X509CertificateHolder, key: AsymmetricKeyParameter): Boolean {
        val public = SmimeCerts.orNull { PublicKeyFactory.createKey(certificate.subjectPublicKeyInfo) }
        return when {
            key is RSAKeyParameters && public is RSAKeyParameters -> key.modulus == public.modulus
            key is ECPrivateKeyParameters && public is ECPublicKeyParameters ->
                key.parameters.curve == public.parameters.curve && FixedPointCombMultiplier().multiply(key.parameters.g, key.d) == public.q
            else -> false
        }
    }

    private fun chain(own: X509CertificateHolder, others: List<X509CertificateHolder>): List<X509CertificateHolder> {
        val ordered = mutableListOf<X509CertificateHolder>()
        var current = own
        while (current.subject != current.issuer) {
            current = others.firstOrNull { it.subject == current.issuer && it !in ordered } ?: break
            ordered += current
        }
        return ordered + others.filter { it !in ordered }
    }
}

/**
 * Opens what a PKCS#12 file encrypts: the old "PBE with SHA-1 and 3DES/RC2" schemes, which derive the key from
 * [pkcs12Password], and PBES2 (PBKDF2 with AES or 3DES), which takes the password as UTF-8.
 */
private class Pkcs12Decryptors(private val password: CharArray, private val pkcs12Password: ByteArray) : InputDecryptorProvider {
    override fun get(algorithm: AlgorithmIdentifier): InputDecryptor = when (algorithm.algorithm) {
        PKCSObjectIdentifiers.id_PBES2 -> pbes2(algorithm)
        PKCSObjectIdentifiers.pbeWithSHAAnd3_KeyTripleDES_CBC -> legacy(algorithm, DESedeEngine(), 192)
        PKCSObjectIdentifiers.pbeWithSHAAnd2_KeyTripleDES_CBC -> legacy(algorithm, DESedeEngine(), 128)
        PKCSObjectIdentifiers.pbeWithSHAAnd128BitRC2_CBC -> legacy(algorithm, RC2Engine(), 128)
        PKCSObjectIdentifiers.pbeWithSHAAnd40BitRC2_CBC -> legacy(algorithm, RC2Engine(), 40)
        else -> throw unsupported(algorithm.algorithm)
    }

    private fun legacy(algorithm: AlgorithmIdentifier, engine: BlockCipher, keyBits: Int): InputDecryptor {
        val parameters = PKCS12PBEParams.getInstance(algorithm.parameters)
        val generator = PKCS12ParametersGenerator(SHA1Digest())
        generator.init(pkcs12Password, parameters.iv, parameters.iterations.intValueExact())
        return CbcDecryptor(algorithm, engine, generator.generateDerivedParameters(keyBits, 64) as ParametersWithIV)
    }

    private fun pbes2(algorithm: AlgorithmIdentifier): InputDecryptor {
        val parameters = PBES2Parameters.getInstance(algorithm.parameters)
        val derivation = parameters.keyDerivationFunc
        if (derivation.algorithm != PKCSObjectIdentifiers.id_PBKDF2) throw unsupported(derivation.algorithm)
        val pbkdf2 = PBKDF2Params.getInstance(derivation.parameters)
        val scheme = parameters.encryptionScheme
        val (engine, keyBits) = when (scheme.algorithm) {
            NISTObjectIdentifiers.id_aes128_CBC -> AESEngine.newInstance() to 128
            NISTObjectIdentifiers.id_aes192_CBC -> AESEngine.newInstance() to 192
            NISTObjectIdentifiers.id_aes256_CBC -> AESEngine.newInstance() to 256
            PKCSObjectIdentifiers.des_EDE3_CBC -> DESedeEngine() to 192
            else -> throw unsupported(scheme.algorithm)
        }
        val generator = PKCS5S2ParametersGenerator(prfDigest(pbkdf2.prf))
        generator.init(PBEParametersGenerator.PKCS5PasswordToUTF8Bytes(password), pbkdf2.salt, pbkdf2.iterationCount.intValueExact())
        val key = generator.generateDerivedParameters(pbkdf2.keyLength?.let { it.intValueExact() * 8 } ?: keyBits) as KeyParameter
        return CbcDecryptor(algorithm, engine, ParametersWithIV(key, ASN1OctetString.getInstance(scheme.parameters).octets))
    }

    private fun prfDigest(prf: AlgorithmIdentifier?): Digest = when (prf?.algorithm) {
        null, PKCSObjectIdentifiers.id_hmacWithSHA1 -> SHA1Digest()
        PKCSObjectIdentifiers.id_hmacWithSHA224 -> SHA224Digest()
        PKCSObjectIdentifiers.id_hmacWithSHA256 -> SHA256Digest()
        PKCSObjectIdentifiers.id_hmacWithSHA384 -> SHA384Digest()
        PKCSObjectIdentifiers.id_hmacWithSHA512 -> SHA512Digest()
        else -> throw unsupported(prf.algorithm)
    }

    private fun unsupported(algorithm: ASN1ObjectIdentifier) = OperatorCreationException("Unsupported PKCS#12 protection: $algorithm")

    private class CbcDecryptor(private val algorithm: AlgorithmIdentifier, engine: BlockCipher, key: ParametersWithIV) : InputDecryptor {
        private val cipher = PaddedBufferedBlockCipher(CBCBlockCipher.newInstance(engine), PKCS7Padding()).also { it.init(false, key) }

        override fun getAlgorithmIdentifier(): AlgorithmIdentifier = algorithm

        override fun getInputStream(input: InputStream): InputStream = CipherInputStream(input, cipher)
    }
}
