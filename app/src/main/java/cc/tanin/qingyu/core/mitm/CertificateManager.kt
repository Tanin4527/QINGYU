package cc.tanin.qingyu.core.mitm

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.io.ByteArrayInputStream
import java.io.File
import java.math.BigInteger
import java.net.InetAddress
import java.security.KeyFactory
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.MessageDigest
import java.security.PrivateKey
import java.security.SecureRandom
import java.security.Signature
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import java.security.spec.ECGenParameterSpec
import java.security.spec.PKCS8EncodedKeySpec
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * 轻羽 · MITM CA 证书管理（MITM-155）
 *
 * - CA 在本机生成（ECDSA P-256，自签名，basicConstraints CA:TRUE / pathlen 0，
 *   有效期 3 年），主题名带随机短码，便于用户在系统证书列表里认领与删除。
 * - CA 私钥以 PKCS#8 形式经 [PrivateKeyVault] 包裹加密后才落盘；生产实现
 *   [AndroidKeystoreVault] 用 Android Keystore 内的 AES-256-GCM 密钥包裹，
 *   明文私钥不落盘、不进日志、不进导出与备份（见 [BACKUP_EXCLUDED_FILE_NAMES]，
 *   且应用 Manifest 已是 allowBackup=false）。导出功能只导出 CA **证书**。
 * - 叶子证书按主机名即时签发（SAN = 主机名 / IP，serverAuth，90 天），
 *   只驻留内存缓存，进程重启重签，不落盘。
 *
 * X.509 证书用本文件内的最小 DER 编码器生成，不引入 BouncyCastle 等新依赖；
 * 签名走 JCA `SHA256withECDSA`。除 [AndroidKeystoreVault] 外均为纯 JVM 代码，
 * 可在 JVM 单测里真实生成 / 校验整条证书链。
 */

/** 私钥包裹加密接口：明文只在内存中短暂存在，落盘的永远是密文。 */
interface PrivateKeyVault {
    /** 加密私钥明文（PKCS#8），返回可落盘的密文字节。 */
    fun encrypt(plain: ByteArray): ByteArray

    /** 解密 [encrypt] 产出的密文。 */
    fun decrypt(cipherText: ByteArray): ByteArray
}

/**
 * 生产用包裹实现：AES-256-GCM 密钥生成并保存在 Android Keystore 内
 * （不可导出），CA 私钥 PKCS#8 用它加密后存应用私有目录。
 * 密文格式：12 字节随机 IV || GCM 密文（含认证标签）。
 */
class AndroidKeystoreVault(
    private val alias: String = DEFAULT_ALIAS,
) : PrivateKeyVault {

    override fun encrypt(plain: ByteArray): ByteArray {
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, wrapKey())
        val iv = cipher.iv
        require(iv.size == IV_BYTES) { "unexpected GCM IV length ${iv.size}" }
        return iv + cipher.doFinal(plain)
    }

    override fun decrypt(cipherText: ByteArray): ByteArray {
        require(cipherText.size > IV_BYTES) { "cipher text too short" }
        val iv = cipherText.copyOfRange(0, IV_BYTES)
        val body = cipherText.copyOfRange(IV_BYTES, cipherText.size)
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.DECRYPT_MODE, wrapKey(), GCMParameterSpec(GCM_TAG_BITS, iv))
        return cipher.doFinal(body)
    }

    private fun wrapKey(): SecretKey {
        val keyStore = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
        (keyStore.getEntry(alias, null) as? KeyStore.SecretKeyEntry)?.let { return it.secretKey }
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE)
        generator.init(
            KeyGenParameterSpec.Builder(
                alias,
                KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
            )
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .setRandomizedEncryptionRequired(true)
                .build(),
        )
        return generator.generateKey()
    }

    companion object {
        const val DEFAULT_ALIAS = "qingyu_mitm_ca_wrap"
        private const val ANDROID_KEYSTORE = "AndroidKeyStore"
        private const val TRANSFORMATION = "AES/GCM/NoPadding"
        private const val IV_BYTES = 12
        private const val GCM_TAG_BITS = 128
    }
}

/** CA 材料。toString 只暴露指纹，绝不包含私钥。 */
class CaMaterial(
    val certificate: X509Certificate,
    val privateKey: PrivateKey,
) {
    override fun toString(): String =
        "CaMaterial(subject=${certificate.subjectX500Principal.name}, " +
            "sha256=${CertificateManager.fingerprintSha256(certificate)}, privateKey=<redacted>)"
}

/** 叶子证书材料（内存驻留）。toString 不包含私钥。 */
class LeafMaterial(
    val host: String,
    val certificate: X509Certificate,
    val privateKey: PrivateKey,
    val chain: List<X509Certificate>,
) {
    override fun toString(): String =
        "LeafMaterial(host=$host, sha256=${CertificateManager.fingerprintSha256(certificate)}, " +
            "privateKey=<redacted>)"
}

/**
 * CA 的生成 / 持久化 / 叶子签发。
 *
 * @param storageDir CA 证书与加密私钥的存放目录（应用私有目录下的子目录）；
 *   为 null 时只驻留内存（单测 / 预览）。
 * @param vault 私钥包裹加密；[storageDir] 非 null 时必须提供，否则拒绝落盘明文私钥。
 */
class CertificateManager(
    private val storageDir: File? = null,
    private val vault: PrivateKeyVault? = null,
) {
    @Volatile
    private var cachedCa: CaMaterial? = null

    init {
        require(storageDir == null || vault != null) {
            "storageDir requires a PrivateKeyVault: CA private key must never be stored in plaintext"
        }
    }

    /** 取现有 CA（内存缓存 → 落盘恢复 → 首次生成并持久化）。 */
    @Synchronized
    fun ensureCa(): CaMaterial {
        cachedCa?.let { return it }
        val loaded = loadPersistedCa()
        if (loaded != null) {
            cachedCa = loaded
            return loaded
        }
        val generated = generateCaMaterial()
        persistCa(generated)
        cachedCa = generated
        return generated
    }

    /** CA 证书（公开信息，可导出安装）。 */
    fun caCertificate(): X509Certificate = ensureCa().certificate

    /**
     * 重置 CA：删掉落盘材料并生成新 CA。旧 CA 签发的叶子立即失效；
     * 调用方须提示用户删除系统里安装的旧证书并重装新证书。
     */
    @Synchronized
    fun resetCa(): CaMaterial {
        cachedCa = null
        storageDir?.let { dir ->
            File(dir, CA_CERT_FILE).delete()
            File(dir, CA_KEY_FILE).delete()
        }
        return ensureCa()
    }

    /** 为 [host] 签发叶子证书（SAN 精确匹配该主机名 / IP）。 */
    fun issueLeaf(host: String): LeafMaterial {
        val normalized = host.trim().trimEnd('.').lowercase()
        require(normalized.isNotEmpty() && normalized.none { it.isWhitespace() || it == '/' || it == ':' && !isIpLiteral(normalized) }) {
            "invalid host for leaf certificate: $host"
        }
        val ca = ensureCa()
        val keyPair = generateEcKeyPair()
        val now = Instant.now()
        val cert = buildCertificate(
            subjectCn = if (normalized.length <= 64) normalized else "Qingyu MITM",
            issuerNameDer = ca.certificate.subjectX500Principal.encoded,
            subjectPublicKey = keyPair.public.encoded,
            signingKey = ca.privateKey,
            notBefore = now.minusSeconds(DAY_SECONDS),
            notAfter = now.plusSeconds(LEAF_VALIDITY_SECONDS),
            isCa = false,
            sanHost = normalized,
            authorityKeyId = subjectKeyId(ca.certificate.publicKey.encoded),
        )
        return LeafMaterial(normalized, cert, keyPair.private, listOf(cert, ca.certificate))
    }

    /** 导出 CA 证书 PEM（只有 CERTIFICATE 块，永不包含私钥）。 */
    fun exportCaPem(): String = pemEncode(caCertificate())

    /** CA 证书 DER（供写入系统证书目录，文件名见 [subjectHashOld]）。 */
    fun exportCaDer(): ByteArray = caCertificate().encoded

    /** 系统证书目录文件名，如 `a1b2c3d4.0`。 */
    fun systemCaFileName(): String = subjectHashOld(caCertificate()) + ".0"

    private fun loadPersistedCa(): CaMaterial? {
        val dir = storageDir ?: return null
        val certFile = File(dir, CA_CERT_FILE)
        val keyFile = File(dir, CA_KEY_FILE)
        if (!certFile.isFile || !keyFile.isFile) return null
        return runCatching {
            val cert = CertificateFactory.getInstance("X.509")
                .generateCertificate(ByteArrayInputStream(certFile.readBytes())) as X509Certificate
            val plain = vault!!.decrypt(keyFile.readBytes())
            try {
                val key = KeyFactory.getInstance("EC")
                    .generatePrivate(PKCS8EncodedKeySpec(plain))
                CaMaterial(cert, key)
            } finally {
                plain.fill(0)
            }
        }.getOrNull()
    }

    private fun persistCa(ca: CaMaterial) {
        val dir = storageDir ?: return
        dir.mkdirs()
        File(dir, CA_CERT_FILE).writeBytes(ca.certificate.encoded)
        val plain = ca.privateKey.encoded
            ?: error("CA private key is not extractable for wrapped storage")
        try {
            val keyFile = File(dir, CA_KEY_FILE)
            keyFile.writeBytes(vault!!.encrypt(plain))
            // 私有目录之外再收紧一层：仅属主可读写（不支持的平台静默忽略）。
            runCatching {
                keyFile.setReadable(false, false)
                keyFile.setReadable(true, true)
                keyFile.setWritable(false, false)
                keyFile.setWritable(true, true)
            }
        } finally {
            plain.fill(0)
        }
    }

    companion object {
        const val CA_CERT_FILE = "ca-cert.der"
        const val CA_KEY_FILE = "ca-key.enc"

        /**
         * 绝不进入备份 / 导出 / 诊断包的文件名。应用 Manifest 已是
         * allowBackup=false，这里再把清单写死，供导出与脱敏层断言引用。
         */
        val BACKUP_EXCLUDED_FILE_NAMES: List<String> = listOf(CA_CERT_FILE, CA_KEY_FILE)

        /** 非 Root 引导文案：用户证书的覆盖边界必须明说，不夸大。 */
        val NON_ROOT_GUIDANCE: List<String> = listOf(
            "非 Root 设备：把导出的 CA 证书安装为「用户证书」" +
                "（设置 → 安全 → 加密与凭据 → 安装证书 → CA 证书）。",
            "Android 7.0 起，应用默认不信任用户证书；只有显式信任用户证书的应用" +
                "（如部分浏览器）才会被解密，其余应用的 HTTPS 不受影响、也不会被解密。",
            "解密只对白名单内的主机名生效，默认关闭；不在白名单内的主机一律直通不解密。",
            "CA 私钥只保存在本机并加密存储，不会随配置导出或备份离开设备；" +
                "换机需重新生成 CA 并重新安装证书。",
            "不再使用时：关闭解密开关，并在系统设置的受信任凭据中删除该用户证书。",
        )

        /** Root 引导文案：系统证书覆盖面与卸载路径。 */
        val ROOT_GUIDANCE: List<String> = listOf(
            "Root 设备：一键把 CA 安装为系统证书后，信任系统证书的应用均可被解密" +
                "（仍只限白名单主机名，证书固定的应用会握手失败并自动改为直通）。",
            "系统证书通过临时挂载生效，不修改系统分区；卸载即恢复，重启后挂载自动清除。",
            "安装 / 卸载后建议重启目标应用（必要时重启设备）再验证是否生效。",
        )

        private const val DAY_SECONDS = 24L * 60 * 60
        private const val CA_VALIDITY_SECONDS = 3L * 365 * DAY_SECONDS
        private const val LEAF_VALIDITY_SECONDS = 90L * DAY_SECONDS

        /** 生成全新 CA（不落盘）。主题名带随机短码便于认领。 */
        fun generateCaMaterial(random: SecureRandom = SecureRandom()): CaMaterial {
            val keyPair = generateEcKeyPair(random)
            val suffix = ByteArray(2).also { random.nextBytes(it) }
                .joinToString("") { "%02x".format(it) }
            val now = Instant.now()
            val cert = buildCertificate(
                subjectCn = "Qingyu MITM CA ($suffix)",
                issuerNameDer = null,
                subjectPublicKey = keyPair.public.encoded,
                signingKey = keyPair.private,
                notBefore = now.minusSeconds(DAY_SECONDS),
                notAfter = now.plusSeconds(CA_VALIDITY_SECONDS),
                isCa = true,
                sanHost = null,
                authorityKeyId = null,
            )
            return CaMaterial(cert, keyPair.private)
        }

        /** 证书 SHA-256 指纹（冒号分隔大写十六进制，公开信息）。 */
        fun fingerprintSha256(cert: X509Certificate): String =
            MessageDigest.getInstance("SHA-256").digest(cert.encoded)
                .joinToString(":") { "%02X".format(it) }

        /** PEM 编码（仅证书）。 */
        fun pemEncode(cert: X509Certificate): String {
            val body = Base64.getMimeEncoder(64, "\n".toByteArray(Charsets.US_ASCII))
                .encodeToString(cert.encoded)
            return "-----BEGIN CERTIFICATE-----\n$body\n-----END CERTIFICATE-----\n"
        }

        /**
         * Android 系统证书目录的 `<subject_hash_old>.0` 命名哈希：
         * MD5(主体名 DER 编码) 前 4 字节小端十六进制（与 OpenSSL
         * `subject_hash_old` 及 Android TrustedCertificateStore 一致，
         * 已用 openssl 实测比对）。只用于文件命名兼容，不作安全用途。
         */
        fun subjectHashOld(cert: X509Certificate): String {
            val digest = MessageDigest.getInstance("MD5")
                .digest(cert.subjectX500Principal.encoded)
            val value = (digest[0].toInt() and 0xff) or
                ((digest[1].toInt() and 0xff) shl 8) or
                ((digest[2].toInt() and 0xff) shl 16) or
                ((digest[3].toInt() and 0xff) shl 24)
            return "%08x".format(value)
        }

        internal fun isIpLiteral(host: String): Boolean =
            IPV4_LITERAL.matches(host) || (':' in host && host.all { it in "0123456789abcdefABCDEF:." })

        private val IPV4_LITERAL = Regex("""\d{1,3}(\.\d{1,3}){3}""")

        private fun generateEcKeyPair(random: SecureRandom = SecureRandom()): KeyPair {
            val generator = KeyPairGenerator.getInstance("EC")
            generator.initialize(ECGenParameterSpec("secp256r1"), random)
            return generator.generateKeyPair()
        }

        private fun subjectKeyId(spkiDer: ByteArray): ByteArray =
            MessageDigest.getInstance("SHA-1").digest(spkiDer)

        /**
         * 组装并签发一张 X.509 v3 证书。[issuerNameDer] 为 null 时自签名
         * （issuer = subject）。返回经 CertificateFactory 解析校验的证书。
         */
        private fun buildCertificate(
            subjectCn: String,
            issuerNameDer: ByteArray?,
            subjectPublicKey: ByteArray,
            signingKey: PrivateKey,
            notBefore: Instant,
            notAfter: Instant,
            isCa: Boolean,
            sanHost: String?,
            authorityKeyId: ByteArray?,
        ): X509Certificate {
            val subjectName = Der.name(subjectCn)
            val issuerName = issuerNameDer ?: subjectName
            val extensions = ArrayList<ByteArray>()
            // basicConstraints（critical）：CA 为 CA:TRUE pathlen 0，叶子为空序列。
            extensions += Der.extension(
                oid = "2.5.29.19",
                critical = true,
                value = if (isCa) {
                    Der.sequence(Der.boolean(true), Der.integer(BigInteger.ZERO))
                } else {
                    Der.sequence()
                },
            )
            // keyUsage（critical）：CA = keyCertSign|cRLSign，叶子 = digitalSignature。
            extensions += Der.extension(
                oid = "2.5.29.15",
                critical = true,
                value = if (isCa) Der.bitString(byteArrayOf(0x06), unusedBits = 1)
                else Der.bitString(byteArrayOf(0x80.toByte()), unusedBits = 7),
            )
            // subjectKeyIdentifier
            extensions += Der.extension(
                oid = "2.5.29.14",
                critical = false,
                value = Der.octetString(subjectKeyId(subjectPublicKey)),
            )
            if (authorityKeyId != null) {
                // authorityKeyIdentifier：[0] IMPLICIT keyIdentifier
                extensions += Der.extension(
                    oid = "2.5.29.35",
                    critical = false,
                    value = Der.sequence(Der.tlv(0x80, authorityKeyId)),
                )
            }
            if (sanHost != null) {
                val generalName = if (isIpLiteral(sanHost)) {
                    Der.tlv(0x87, InetAddress.getByName(sanHost).address)
                } else {
                    Der.tlv(0x82, sanHost.toByteArray(Charsets.US_ASCII))
                }
                extensions += Der.extension(
                    oid = "2.5.29.17",
                    critical = false,
                    value = Der.sequence(generalName),
                )
                // extKeyUsage = serverAuth
                extensions += Der.extension(
                    oid = "2.5.29.37",
                    critical = false,
                    value = Der.sequence(Der.oid("1.3.6.1.5.5.7.3.1")),
                )
            }

            val serialBytes = ByteArray(16).also { SecureRandom().nextBytes(it) }
            serialBytes[0] = (serialBytes[0].toInt() and 0x7f).toByte()
            if (serialBytes.all { it == 0.toByte() }) serialBytes[15] = 1
            val signatureAlgorithm = Der.sequence(Der.oid("1.2.840.10045.4.3.2")) // ecdsa-with-SHA256
            val tbs = Der.sequence(
                Der.tlv(0xa0, Der.integer(BigInteger.valueOf(2))), // [0] EXPLICIT v3
                Der.integer(BigInteger(1, serialBytes)),
                signatureAlgorithm,
                issuerName,
                Der.sequence(Der.time(notBefore), Der.time(notAfter)),
                subjectName,
                subjectPublicKey,
                Der.tlv(0xa3, Der.sequence(*extensions.toTypedArray())),
            )
            val signature = Signature.getInstance("SHA256withECDSA").run {
                initSign(signingKey)
                update(tbs)
                sign()
            }
            val certDer = Der.sequence(
                tbs,
                signatureAlgorithm,
                Der.bitString(signature, unusedBits = 0),
            )
            return CertificateFactory.getInstance("X.509")
                .generateCertificate(ByteArrayInputStream(certDer)) as X509Certificate
        }

    }
}

/** 最小 DER 编码器（只覆盖本文件签发证书所需的类型）。 */
internal object Der {

    fun tlv(tag: Int, content: ByteArray): ByteArray {
        val length = encodeLength(content.size)
        return byteArrayOf(tag.toByte()) + length + content
    }

    private fun encodeLength(length: Int): ByteArray = when {
        length < 0x80 -> byteArrayOf(length.toByte())
        length <= 0xff -> byteArrayOf(0x81.toByte(), length.toByte())
        length <= 0xffff -> byteArrayOf(
            0x82.toByte(),
            (length shr 8).toByte(),
            length.toByte(),
        )
        else -> byteArrayOf(
            0x83.toByte(),
            (length shr 16).toByte(),
            (length shr 8).toByte(),
            length.toByte(),
        )
    }

    fun sequence(vararg parts: ByteArray): ByteArray =
        tlv(0x30, parts.fold(ByteArray(0)) { acc, b -> acc + b })

    fun setOf(vararg parts: ByteArray): ByteArray =
        tlv(0x31, parts.fold(ByteArray(0)) { acc, b -> acc + b })

    fun integer(value: BigInteger): ByteArray = tlv(0x02, value.toByteArray())

    fun boolean(value: Boolean): ByteArray =
        tlv(0x01, byteArrayOf(if (value) 0xff.toByte() else 0))

    fun octetString(bytes: ByteArray): ByteArray = tlv(0x04, bytes)

    fun bitString(bytes: ByteArray, unusedBits: Int): ByteArray =
        tlv(0x03, byteArrayOf(unusedBits.toByte()) + bytes)

    fun utf8String(text: String): ByteArray = tlv(0x0c, text.toByteArray(Charsets.UTF_8))

    fun oid(dotted: String): ByteArray {
        val arcs = dotted.split('.').map { it.toInt() }
        require(arcs.size >= 2)
        val out = ArrayList<Byte>()
        out += (arcs[0] * 40 + arcs[1]).toByte()
        for (arc in arcs.drop(2)) {
            if (arc == 0) {
                out += 0
                continue
            }
            val stack = ArrayList<Byte>()
            var rest = arc
            while (rest > 0) {
                stack += (rest and 0x7f).toByte()
                rest = rest ushr 7
            }
            for (i in stack.indices.reversed()) {
                var b = stack[i].toInt()
                if (i != 0) b = b or 0x80
                out += b.toByte()
            }
        }
        return tlv(0x06, out.toByteArray())
    }

    /** RDNSequence：CN + O=Qingyu，均为单值 RDN 的 UTF8String。 */
    fun name(commonName: String): ByteArray = sequence(
        setOf(sequence(oid("2.5.4.3"), utf8String(commonName))),
        setOf(sequence(oid("2.5.4.10"), utf8String("Qingyu"))),
    )

    fun extension(oid: String, critical: Boolean, value: ByteArray): ByteArray =
        if (critical) {
            sequence(oid(oid), boolean(true), octetString(value))
        } else {
            sequence(oid(oid), octetString(value))
        }

    /** UTCTime（1950–2049）/ GeneralizedTime（其余年份），均为 UTC。 */
    fun time(instant: Instant): ByteArray {
        val zoned = instant.atZone(ZoneOffset.UTC)
        return if (zoned.year in 1950..2049) {
            val text = DateTimeFormatter.ofPattern("yyMMddHHmmss'Z'").format(zoned)
            tlv(0x17, text.toByteArray(Charsets.US_ASCII))
        } else {
            val text = DateTimeFormatter.ofPattern("yyyyMMddHHmmss'Z'").format(zoned)
            tlv(0x18, text.toByteArray(Charsets.US_ASCII))
        }
    }
}
