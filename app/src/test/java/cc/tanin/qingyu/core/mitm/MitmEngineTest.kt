package cc.tanin.qingyu.core.mitm

import cc.tanin.qingyu.core.rewrite.CompiledRewriteRule
import cc.tanin.qingyu.core.rewrite.HeaderOp
import cc.tanin.qingyu.core.rewrite.RewriteAction
import cc.tanin.qingyu.core.rewrite.RewriteEngine
import cc.tanin.qingyu.core.rewrite.RewriteSource
import cc.tanin.qingyu.core.root.RootManager
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.nio.file.Files
import java.security.KeyStore
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocket
import javax.net.ssl.TrustManagerFactory

/**
 * MITM-155 测试：默认关闭、白名单外不解密、CA 私钥不外泄、Root 系统证书
 * 装 / 卸脚本、解密后重写规则对 HTTPS 生效的端到端。样例一律 example.com。
 */
class MitmEngineTest {

    // ------------------------------------------------------------ 默认关闭与白名单

    @Test
    fun defaultConfigIsDisabledAndNeverDecrypts() {
        val config = MitmConfig()
        assertFalse(config.enabled)
        val engine = MitmEngine(config = config.copy(whitelist = listOf("api.example.com")))
        assertEquals(MitmDecision.PASS_THROUGH, engine.decide("api.example.com"))
        assertFalse(engine.start())
        assertFalse(engine.isRunning)
        engine.close()
    }

    @Test
    fun emptyWhitelistDecryptsNothing() {
        val engine = MitmEngine(config = MitmConfig(enabled = true, whitelist = emptyList()))
        assertEquals(MitmDecision.PASS_THROUGH, engine.decide("api.example.com"))
        engine.close()
    }

    @Test
    fun whitelistExactWildcardAndExclusion() {
        val patterns = listOf("api.example.com", "*.cdn.example.com", "-secret.cdn.example.com")
        assertTrue(HostWhitelist.shouldDecrypt("api.example.com", patterns))
        assertTrue(HostWhitelist.shouldDecrypt("API.Example.COM.", patterns))
        assertTrue(HostWhitelist.shouldDecrypt("img.cdn.example.com", patterns))
        assertTrue(HostWhitelist.shouldDecrypt("a.b.cdn.example.com", patterns))
        // 通配不匹配裸域名；白名单外不解密；排除项优先。
        assertFalse(HostWhitelist.shouldDecrypt("cdn.example.com", patterns))
        assertFalse(HostWhitelist.shouldDecrypt("other.example.com", patterns))
        assertFalse(HostWhitelist.shouldDecrypt("secret.cdn.example.com", patterns))
        assertFalse(HostWhitelist.shouldDecrypt("", patterns))
    }

    @Test
    fun bareWildcardAndMalformedPatternsRejected() {
        assertEquals(null, HostWhitelist.normalizePattern("*"))
        assertEquals(null, HostWhitelist.normalizePattern("*.*"))
        assertEquals(null, HostWhitelist.normalizePattern("*.com"))
        assertEquals(null, HostWhitelist.normalizePattern("https://api.example.com"))
        assertEquals(null, HostWhitelist.normalizePattern("api.example.com:443"))
        assertEquals(null, HostWhitelist.normalizePattern("a..example.com"))
        assertEquals("*.example.com", HostWhitelist.normalizePattern(" *.Example.com. "))
        assertEquals("-api.example.com", HostWhitelist.normalizePattern("-api.example.com"))
    }

    @Test
    fun failureCacheSuppressesDecryptUntilTtl() {
        var now = 1_000L
        val cache = DecryptFailureCache(ttlMs = 60_000, clockMs = { now })
        val engine = MitmEngine(
            config = MitmConfig(enabled = true, whitelist = listOf("api.example.com")),
            failureCache = cache,
        )
        assertEquals(MitmDecision.DECRYPT, engine.decide("api.example.com"))
        cache.recordFailure("api.example.com")
        assertEquals(MitmDecision.PASS_THROUGH, engine.decide("api.example.com"))
        now += 61_000
        assertEquals(MitmDecision.DECRYPT, engine.decide("api.example.com"))
        engine.close()
    }

    // ------------------------------------------------------------ CA 与叶子证书

    @Test
    fun caIsSelfSignedCaCertAndLeafVerifiesAgainstIt() {
        val manager = CertificateManager()
        val ca = manager.caCertificate()
        assertEquals(ca.subjectX500Principal, ca.issuerX500Principal)
        ca.verify(ca.publicKey)
        // basicConstraints CA:TRUE, pathlen 0
        assertEquals(0, ca.basicConstraints)
        assertTrue(ca.keyUsage[5]) // keyCertSign

        val leaf = manager.issueLeaf("api.example.com")
        leaf.certificate.verify(ca.publicKey)
        assertEquals(ca.subjectX500Principal, leaf.certificate.issuerX500Principal)
        assertEquals(-1, leaf.certificate.basicConstraints)
        val sans = leaf.certificate.subjectAlternativeNames.map { it[1].toString() }
        assertEquals(listOf("api.example.com"), sans)
        assertEquals(listOf("1.3.6.1.5.5.7.3.1"), leaf.certificate.extendedKeyUsage)
        assertEquals(2, leaf.chain.size)
    }

    @Test
    fun privateKeyNeverAppearsInExportOrToString() {
        val manager = CertificateManager()
        val pem = manager.exportCaPem()
        assertTrue(pem.contains("BEGIN CERTIFICATE"))
        assertFalse(pem.contains("PRIVATE KEY"))
        val ca = manager.ensureCa()
        assertFalse(ca.toString().contains("PRIVATE"))
        assertTrue(ca.toString().contains("<redacted>"))
        val leaf = manager.issueLeaf("api.example.com")
        assertTrue(leaf.toString().contains("<redacted>"))
        assertTrue(CertificateManager.BACKUP_EXCLUDED_FILE_NAMES.contains(CertificateManager.CA_KEY_FILE))
    }

    @Test
    fun persistedCaKeyIsEncryptedAndReloadable() {
        val dir = Files.createTempDirectory("qingyu-mitm-test").toFile()
        try {
            val vault = AesGcmTestVault()
            val first = CertificateManager(storageDir = dir, vault = vault)
            val ca = first.ensureCa()
            val keyFile = File(dir, CertificateManager.CA_KEY_FILE)
            assertTrue(keyFile.isFile)
            val stored = keyFile.readBytes()
            // 落盘的是密文：不等于 PKCS#8 明文，也不包含明文片段。
            val plain = ca.privateKey.encoded
            assertFalse(stored.contentEquals(plain))
            assertFalse(containsSubarray(stored, plain.copyOfRange(0, 32)))

            val second = CertificateManager(storageDir = dir, vault = vault)
            assertEquals(
                CertificateManager.fingerprintSha256(ca.certificate),
                CertificateManager.fingerprintSha256(second.caCertificate()),
            )
            // 重置后换新 CA。
            val reset = second.resetCa()
            assertNotEquals(
                CertificateManager.fingerprintSha256(ca.certificate),
                CertificateManager.fingerprintSha256(reset.certificate),
            )
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun storageWithoutVaultIsRefused() {
        try {
            CertificateManager(storageDir = File("/tmp/qingyu-mitm-no-vault"))
            fail("plaintext private key storage must be refused")
        } catch (expected: IllegalArgumentException) {
            // expected
        }
    }

    @Test
    fun subjectHashOldFormatAndSystemFileName() {
        val manager = CertificateManager()
        val hash = CertificateManager.subjectHashOld(manager.caCertificate())
        assertTrue(Regex("[0-9a-f]{8}").matches(hash))
        assertEquals("$hash.0", manager.systemCaFileName())
        assertTrue(RootManager.isValidCertHash(hash))
    }

    @Test
    fun nonRootGuidanceExplainsUserCertLimits() {
        val text = CertificateManager.NON_ROOT_GUIDANCE.joinToString("\n")
        assertTrue(text.contains("用户证书"))
        assertTrue(text.contains("默认不信任用户证书"))
        assertTrue(text.contains("白名单"))
        assertTrue(text.contains("默认关闭"))
        val rootText = CertificateManager.ROOT_GUIDANCE.joinToString("\n")
        assertTrue(rootText.contains("系统证书"))
        assertTrue(rootText.contains("卸载"))
    }

    // ------------------------------------------------------------ Root 系统证书脚本

    @Test
    fun rootInstallAndUninstallScriptsCoverBothCaDirs() {
        val install = RootManager.buildSystemCaInstallScript(
            "/data/user/0/cc.tanin.qingyu/files/mitm/ca-cert.der",
            "a1b2c3d4",
        )
        assertTrue(install.contains("/system/etc/security/cacerts"))
        assertTrue(install.contains("/apex/com.android.conscrypt/cacerts"))
        assertTrue(install.contains("mount --bind"))
        assertTrue(install.contains("a1b2c3d4.0"))
        assertTrue(install.contains("QINGYU_CA_INSTALLED"))

        val uninstall = RootManager.buildSystemCaUninstallScript("a1b2c3d4")
        assertTrue(uninstall.contains("umount /system/etc/security/cacerts"))
        assertTrue(uninstall.contains("umount /apex/com.android.conscrypt/cacerts"))
        assertTrue(uninstall.contains("rm -f /data/adb/qingyu/ca/a1b2c3d4.0"))
        assertTrue(uninstall.contains("QINGYU_CA_REMOVED"))
    }

    @Test
    fun rootScriptsRejectInjectionAttempts() {
        assertFalse(RootManager.isValidCertHash("a1b2c3d4; rm -rf /"))
        assertFalse(RootManager.isValidCertHash("../../etc"))
        try {
            RootManager.buildSystemCaInstallScript("/tmp/ca.der; rm -rf /", "a1b2c3d4")
            fail("shell metacharacters in path must be rejected")
        } catch (expected: IllegalArgumentException) {
            // expected
        }
        try {
            RootManager.buildSystemCaUninstallScript("not-a-hash")
            fail("invalid hash must be rejected")
        } catch (expected: IllegalArgumentException) {
            // expected
        }
    }

    // ------------------------------------------------------------ 端到端

    @Test
    fun nonWhitelistedConnectIsTunneledWithoutDecrypt() {
        assumeLoopbackTcpWorks()
        val echo = ServerSocket(0, 1, InetAddress.getLoopbackAddress())
        val echoThread = Thread {
            echo.accept().use { socket ->
                val buffer = ByteArray(4)
                var read = 0
                while (read < 4) {
                    val n = socket.getInputStream().read(buffer, read, 4 - read)
                    if (n < 0) break
                    read += n
                }
                socket.getOutputStream().write(buffer)
                socket.getOutputStream().flush()
            }
        }.apply { isDaemon = true; start() }

        val engine = MitmEngine(
            config = MitmConfig(enabled = true, whitelist = listOf("api.example.com"), listenPort = 0),
            upstream = UpstreamConnector { _, _ ->
                Socket(InetAddress.getLoopbackAddress(), echo.localPort)
            },
        )
        try {
            assertTrue(engine.start())
            Socket(InetAddress.getLoopbackAddress(), engine.boundPort).use { client ->
                client.soTimeout = 10_000
                val out = client.getOutputStream()
                out.write(
                    "CONNECT other.example.com:443 HTTP/1.1\r\nHost: other.example.com:443\r\n\r\n"
                        .toByteArray(Charsets.US_ASCII),
                )
                out.flush()
                val head = readHead(client.getInputStream())
                assertTrue(head.contains("200"))
                out.write("ping".toByteArray(Charsets.US_ASCII))
                out.flush()
                val reply = ByteArray(4)
                var read = 0
                while (read < 4) {
                    val n = client.getInputStream().read(reply, read, 4 - read)
                    if (n < 0) break
                    read += n
                }
                assertEquals("ping", String(reply, Charsets.US_ASCII))
            }
            assertEquals(1L, engine.passthroughCount.get())
            assertEquals(0L, engine.decryptedCount.get())
        } finally {
            engine.close()
            echo.close()
            echoThread.join(2_000)
        }
    }

    @Test
    fun whitelistedHttpsIsDecryptedAndRewriteRuleApplies() {
        assumeLoopbackTcpWorks()
        val certificateManager = CertificateManager()
        val rewrite = RewriteEngine(
            rules = listOf(
                CompiledRewriteRule(
                    source = RewriteSource.MANUAL,
                    rawLine = "^https://api\\.example\\.com/ reject-200",
                    urlPattern = Regex("""^https://api\.example\.com/"""),
                    action = RewriteAction.Reject(cc.tanin.qingyu.core.rewrite.RejectKind.OK_EMPTY),
                ),
            ),
            enabled = true,
        )
        val engine = MitmEngine(
            config = MitmConfig(enabled = true, whitelist = listOf("api.example.com"), listenPort = 0),
            certificateManager = certificateManager,
            rewriteEngine = rewrite,
            upstream = UpstreamConnector { _, _ -> throw AssertionError("reject must not go upstream") },
        )
        try {
            assertTrue(engine.start())
            val response = httpsGetThroughProxy(
                engine.boundPort,
                "api.example.com",
                "/v1/items",
                certificateManager.caCertificate(),
            )
            assertTrue(response.startsWith("HTTP/1.1 200"))
            assertEquals(1L, engine.decryptedCount.get())
            assertEquals(0L, engine.passthroughCount.get())
        } finally {
            engine.close()
        }
    }

    @Test
    fun decryptedRequestForwardsUpstreamWithHeaderRewrite() {
        assumeLoopbackTcpWorks()
        val certificateManager = CertificateManager()
        // 上游源站：用同一 CA 签发的叶子证书起 TLS 服务，引擎上游工厂信任该 CA。
        val originLeaf = certificateManager.issueLeaf("api.example.com")
        val origin = ServerSocket(0, 1, InetAddress.getLoopbackAddress())
        val seenRequest = StringBuilder()
        val originThread = Thread {
            origin.accept().use { raw ->
                val context = SSLContext.getInstance("TLS")
                context.init(arrayOf(leafKeyManager(originLeaf)), null, null)
                val tls = context.socketFactory.createSocket(
                    raw,
                    raw.inetAddress.hostAddress,
                    raw.port,
                    true,
                ) as SSLSocket
                tls.useClientMode = false
                tls.soTimeout = 10_000
                tls.startHandshake()
                val head = readHead(tls.getInputStream())
                synchronized(seenRequest) { seenRequest.append(head) }
                val body = "hello-https".toByteArray(Charsets.US_ASCII)
                tls.getOutputStream().write(
                    ("HTTP/1.1 200 OK\r\nContent-Length: ${body.size}\r\n" +
                        "Connection: close\r\n\r\n").toByteArray(Charsets.US_ASCII) + body,
                )
                tls.getOutputStream().flush()
            }
        }.apply { isDaemon = true; start() }

        val rewrite = RewriteEngine(
            rules = listOf(
                CompiledRewriteRule(
                    source = RewriteSource.MANUAL,
                    rawLine = "^https://api\\.example\\.com/ request-header X-Rewrite on",
                    urlPattern = Regex("""^https://api\.example\.com/"""),
                    action = RewriteAction.RequestHeader(HeaderOp.SET, "X-Rewrite", "on"),
                ),
            ),
            enabled = true,
        )
        val engine = MitmEngine(
            config = MitmConfig(enabled = true, whitelist = listOf("api.example.com"), listenPort = 0),
            certificateManager = certificateManager,
            rewriteEngine = rewrite,
            upstream = UpstreamConnector { _, _ ->
                Socket(InetAddress.getLoopbackAddress(), origin.localPort)
            },
            upstreamSocketFactory = trustingFactory(certificateManager.caCertificate()),
        )
        try {
            assertTrue(engine.start())
            val response = httpsGetThroughProxy(
                engine.boundPort,
                "api.example.com",
                "/hello",
                certificateManager.caCertificate(),
            )
            assertTrue(response.contains("hello-https"))
            originThread.join(5_000)
            val head = synchronized(seenRequest) { seenRequest.toString() }
            assertTrue(head.contains("GET /hello"))
            assertTrue(head.contains("X-Rewrite: on"))
        } finally {
            engine.close()
            origin.close()
        }
    }

    // ------------------------------------------------------------ 辅助

    /** 经 MITM 代理发一个 HTTPS GET，返回完整响应文本。 */
    private fun httpsGetThroughProxy(
        proxyPort: Int,
        host: String,
        path: String,
        ca: java.security.cert.X509Certificate,
    ): String {
        val plain = Socket(InetAddress.getLoopbackAddress(), proxyPort)
        plain.soTimeout = 10_000
        val out = plain.getOutputStream()
        out.write(
            "CONNECT $host:443 HTTP/1.1\r\nHost: $host:443\r\n\r\n".toByteArray(Charsets.US_ASCII),
        )
        out.flush()
        val head = readHead(plain.getInputStream())
        assertTrue(head.contains("200"))
        val context = SSLContext.getInstance("TLS")
        context.init(null, trustManagers(ca), null)
        val tls = context.socketFactory.createSocket(plain, host, 443, true) as SSLSocket
        tls.soTimeout = 10_000
        tls.startHandshake()
        tls.getOutputStream().write(
            "GET $path HTTP/1.1\r\nHost: $host\r\nConnection: close\r\n\r\n"
                .toByteArray(Charsets.US_ASCII),
        )
        tls.getOutputStream().flush()
        val response = tls.getInputStream().readBytes().toString(Charsets.US_ASCII)
        tls.close()
        return response
    }

    private fun trustManagers(ca: java.security.cert.X509Certificate): Array<javax.net.ssl.TrustManager> {
        val keyStore = KeyStore.getInstance(KeyStore.getDefaultType())
        keyStore.load(null, null)
        keyStore.setCertificateEntry("qingyu-test-ca", ca)
        val factory = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm())
        factory.init(keyStore)
        return factory.trustManagers
    }

    private fun trustingFactory(ca: java.security.cert.X509Certificate): javax.net.ssl.SSLSocketFactory {
        val context = SSLContext.getInstance("TLS")
        context.init(null, trustManagers(ca), null)
        return context.socketFactory
    }

    private fun leafKeyManager(leaf: LeafMaterial): javax.net.ssl.X509ExtendedKeyManager =
        object : javax.net.ssl.X509ExtendedKeyManager() {
            override fun getClientAliases(
                keyType: String?,
                issuers: Array<java.security.Principal>?,
            ): Array<String> = arrayOf("leaf")

            override fun chooseClientAlias(
                keyType: Array<String>?,
                issuers: Array<java.security.Principal>?,
                socket: Socket?,
            ): String = "leaf"

            override fun getServerAliases(
                keyType: String?,
                issuers: Array<java.security.Principal>?,
            ): Array<String> = arrayOf("leaf")

            override fun chooseServerAlias(
                keyType: String?,
                issuers: Array<java.security.Principal>?,
                socket: Socket?,
            ): String = "leaf"

            override fun chooseEngineClientAlias(
                keyType: Array<String>?,
                issuers: Array<java.security.Principal>?,
                engine: javax.net.ssl.SSLEngine?,
            ): String = "leaf"

            override fun chooseEngineServerAlias(
                keyType: String?,
                issuers: Array<java.security.Principal>?,
                engine: javax.net.ssl.SSLEngine?,
            ): String = "leaf"

            override fun getCertificateChain(alias: String?): Array<java.security.cert.X509Certificate> =
                leaf.chain.toTypedArray()

            override fun getPrivateKey(alias: String?): java.security.PrivateKey = leaf.privateKey
        }

    private fun containsSubarray(haystack: ByteArray, needle: ByteArray): Boolean {
        if (needle.isEmpty() || needle.size > haystack.size) return false
        outer@ for (i in 0..haystack.size - needle.size) {
            for (j in needle.indices) {
                if (haystack[i + j] != needle[j]) continue@outer
            }
            return true
        }
        return false
    }


    /**
     * 回环 TCP 可用性探测：个别沙箱环境拦截一切 TCP 连接（含 127.0.0.1），
     * 此时 socket 端到端测试无意义，跳过而非误报失败；CI 环境正常执行。
     */
    private fun assumeLoopbackTcpWorks() {
        val ok = runCatching {
            ServerSocket(0, 1, InetAddress.getLoopbackAddress()).use { server ->
                val thread = Thread {
                    runCatching {
                        server.accept().use { socket ->
                            socket.getOutputStream().write("ok".toByteArray(Charsets.US_ASCII))
                            socket.getOutputStream().flush()
                        }
                    }
                }.apply { isDaemon = true; start() }
                Socket(InetAddress.getLoopbackAddress(), server.localPort).use { client ->
                    client.soTimeout = 3_000
                    val reply = client.getInputStream().readBytes().toString(Charsets.US_ASCII)
                    thread.join(2_000)
                    reply == "ok"
                }
            }
        }.getOrDefault(false)
        assumeTrue("loopback TCP is blocked in this environment", ok)
    }

    /**
     * 内存 SSLEngine 握手：不依赖 socket，验证叶子证书链能被只信任本机 CA
     * 的客户端接受（TLS 终止的证书核心），沙箱环境也可跑。
     */
    @Test
    fun leafCertificatePassesTlsHandshakeInMemory() {
        val manager = CertificateManager()
        val leaf = manager.issueLeaf("api.example.com")
        val serverContext = SSLContext.getInstance("TLS")
        serverContext.init(arrayOf(leafKeyManager(leaf)), null, null)
        val server = serverContext.createSSLEngine().apply { useClientMode = false }
        val clientContext = SSLContext.getInstance("TLS")
        clientContext.init(null, trustManagers(manager.caCertificate()), null)
        val client = clientContext.createSSLEngine("api.example.com", 443).apply {
            useClientMode = true
        }
        client.beginHandshake()
        server.beginHandshake()
        // 队列式网络缓冲：wrap 产出字节追加到对端收件箱，unwrap 消费后保留余量。
        var clientInbox = ByteArray(0)
        var serverInbox = ByteArray(0)
        val appBuffer = java.nio.ByteBuffer.allocate(16 * 1024)
        val empty = java.nio.ByteBuffer.allocate(0)
        fun wrapFrom(engine: javax.net.ssl.SSLEngine): ByteArray {
            val net = java.nio.ByteBuffer.allocate(64 * 1024)
            engine.wrap(empty, net)
            net.flip()
            return ByteArray(net.remaining()).also { net.get(it) }
        }
        var rounds = 0
        while (rounds++ < 200) {
            val clientStatus = client.handshakeStatus
            val serverStatus = server.handshakeStatus
            if (clientStatus == javax.net.ssl.SSLEngineResult.HandshakeStatus.NOT_HANDSHAKING &&
                serverStatus == javax.net.ssl.SSLEngineResult.HandshakeStatus.NOT_HANDSHAKING
            ) {
                break
            }
            var progressed = false
            if (clientStatus == javax.net.ssl.SSLEngineResult.HandshakeStatus.NEED_TASK) {
                while (true) {
                    val task = client.delegatedTask ?: break
                    task.run()
                }
                progressed = true
            }
            if (serverStatus == javax.net.ssl.SSLEngineResult.HandshakeStatus.NEED_TASK) {
                while (true) {
                    val task = server.delegatedTask ?: break
                    task.run()
                }
                progressed = true
            }
            if (clientStatus == javax.net.ssl.SSLEngineResult.HandshakeStatus.NEED_WRAP) {
                serverInbox += wrapFrom(client)
                progressed = true
            }
            if (serverStatus == javax.net.ssl.SSLEngineResult.HandshakeStatus.NEED_WRAP) {
                clientInbox += wrapFrom(server)
                progressed = true
            }
            if (clientStatus == javax.net.ssl.SSLEngineResult.HandshakeStatus.NEED_UNWRAP &&
                clientInbox.isNotEmpty()
            ) {
                val net = java.nio.ByteBuffer.wrap(clientInbox)
                appBuffer.clear()
                client.unwrap(net, appBuffer)
                clientInbox = ByteArray(net.remaining()).also { net.get(it) }
                progressed = true
            }
            if (serverStatus == javax.net.ssl.SSLEngineResult.HandshakeStatus.NEED_UNWRAP &&
                serverInbox.isNotEmpty()
            ) {
                val net = java.nio.ByteBuffer.wrap(serverInbox)
                appBuffer.clear()
                server.unwrap(net, appBuffer)
                serverInbox = ByteArray(net.remaining()).also { net.get(it) }
                progressed = true
            }
            if (!progressed) {
                // TLS 1.3 会话票据等握手后消息：对端状态已是 NOT_HANDSHAKING
                // 时仍需主动 wrap 一次把票据发出来。
                val fromServer = runCatching { wrapFrom(server) }.getOrDefault(ByteArray(0))
                val fromClient = runCatching { wrapFrom(client) }.getOrDefault(ByteArray(0))
                if (fromServer.isEmpty() && fromClient.isEmpty()) break
                clientInbox += fromServer
                serverInbox += fromClient
            }
        }
        assertEquals(
            javax.net.ssl.SSLEngineResult.HandshakeStatus.NOT_HANDSHAKING,
            client.handshakeStatus,
        )
        val peer = client.session.peerCertificates[0] as java.security.cert.X509Certificate
        val sans = peer.subjectAlternativeNames.map { it[1].toString() }
        assertEquals(listOf("api.example.com"), sans)
    }

    /** 与生产 AndroidKeystoreVault 同格式的 JVM 测试包裹实现。 */
    private class AesGcmTestVault : PrivateKeyVault {
        private val key: SecretKey = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()

        override fun encrypt(plain: ByteArray): ByteArray {
            val iv = ByteArray(12).also { SecureRandom().nextBytes(it) }
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.ENCRYPT_MODE, key, GCMParameterSpec(128, iv))
            return iv + cipher.doFinal(plain)
        }

        override fun decrypt(cipherText: ByteArray): ByteArray {
            val iv = cipherText.copyOfRange(0, 12)
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, iv))
            return cipher.doFinal(cipherText.copyOfRange(12, cipherText.size))
        }
    }
}
