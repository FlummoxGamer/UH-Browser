package app.harvester.companion.capture

import android.net.VpnService
import android.os.Build
import android.os.SystemClock
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.EOFException
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.io.PushbackInputStream
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.util.Locale
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import java.util.zip.GZIPInputStream
import javax.net.ssl.SSLParameters
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory

// --- Section: CaptureMitmDetector ---

internal object CaptureMitmDetector {

    fun evaluateRecommendation(
        url: String,
        statusCode: Int,
        reqHeaders: Map<String, String>,
        resHeaders: Map<String, String>,
        antiBotSignals: List<String>,
        bodyPreview: String,
    ): String? {
        val host = CaptureAnalyzer.extractHost(url)
        if (host.isBlank()) return null
        val lowerRes = resHeaders.entries.associate { it.key.lowercase(Locale.ROOT) to it.value.lowercase(Locale.ROOT) }
        val lowerReq = reqHeaders.entries.associate { it.key.lowercase(Locale.ROOT) to it.value }

        val cfMitigated = lowerRes["cf-mitigated"].orEmpty()
        if (cfMitigated.contains("challenge") || antiBotSignals.any { it.contains("Cloudflare", true) || it.contains("Turnstile", true) }) {
            return "WAF/JS challenge on $host — switch to VPN MITM for raw TLS JA3 & stripped headers"
        }
        if (statusCode in setOf(403, 429, 503) && antiBotSignals.isNotEmpty()) {
            return "HTTP $statusCode protection on $host — switch to VPN MITM to inspect full handshake"
        }
        val altSvc = lowerRes["alt-svc"].orEmpty()
        if (altSvc.contains("h3=") && lowerReq["cookie"].isNullOrBlank() && lowerRes["set-cookie"] != null) {
            return "HTTP/3 or masked auth header on $host — VPN MITM captures hidden wire headers"
        }
        if (statusCode in setOf(401, 403) && bodyPreview.contains("__cf_chl", true)) {
            return "Challenge cookie gate on $host — VPN MITM captures exact TLS & header order"
        }
        return null
    }
}

// --- Section: ClientHelloJa3Parser ---

internal data class TlsClientHelloInfo(
    val sniHost: String = "",
    val ja3Fingerprint: String = "",
    val alpnProtocols: List<String> = emptyList(),
)

internal object ClientHelloJa3Parser {

    fun parse(buf: ByteArray, length: Int): TlsClientHelloInfo {
        if (length < 44 || (buf[0].toInt() and 0xFF) != 0x16) return TlsClientHelloInfo()
        val recLen = u16(buf, 3)
        val end = (5 + recLen).coerceAtMost(length)
        if (end < 44 || (buf[5].toInt() and 0xFF) != 0x01) return TlsClientHelloInfo()

        var pos = 9 // Past HandshakeType(1) + Length(3)
        if (pos + 2 + 32 >= end) return TlsClientHelloInfo()
        val clientVersion = u16(buf, pos)
        pos += 2 + 32 // Version + Random

        val sessionIdLen = buf[pos].toInt() and 0xFF
        pos += 1 + sessionIdLen
        if (pos + 2 > end) return TlsClientHelloInfo()

        val cipherLen = u16(buf, pos)
        pos += 2
        if (pos + cipherLen > end) return TlsClientHelloInfo()
        val ciphers = mutableListOf<Int>()
        var ci = pos
        while (ci + 1 < pos + cipherLen) {
            val c = u16(buf, ci)
            if (!isGrease(c)) ciphers.add(c)
            ci += 2
        }
        pos += cipherLen

        if (pos + 1 > end) return TlsClientHelloInfo()
        val compLen = buf[pos].toInt() and 0xFF
        pos += 1 + compLen
        if (pos + 2 > end) return TlsClientHelloInfo()

        val extTotalLen = u16(buf, pos)
        pos += 2
        val extEnd = (pos + extTotalLen).coerceAtMost(end)

        val exts = mutableListOf<Int>()
        val curves = mutableListOf<Int>()
        val ecFormats = mutableListOf<Int>()
        val alpnList = mutableListOf<String>()
        var sniHost = ""

        while (pos + 4 <= extEnd) {
            val extType = u16(buf, pos)
            val extLen = u16(buf, pos + 2)
            pos += 4
            if (pos + extLen > extEnd) break
            if (!isGrease(extType)) exts.add(extType)

            when (extType) {
                0x0000 -> if (extLen >= 5) { // server_name
                    var p = pos + 2
                    val listEnd = (pos + extLen).coerceAtMost(extEnd)
                    while (p + 3 <= listEnd) {
                        val nameType = buf[p].toInt() and 0xFF
                        val nameLen = u16(buf, p + 1)
                        p += 3
                        if (p + nameLen <= listEnd && nameType == 0) {
                            sniHost = String(buf, p, nameLen, StandardCharsets.US_ASCII)
                            break
                        }
                        p += nameLen
                    }
                }
                0x000a -> if (extLen >= 2) { // supported_groups
                    var p = pos + 2
                    val listEnd = (pos + extLen).coerceAtMost(extEnd)
                    while (p + 1 < listEnd) {
                        val g = u16(buf, p)
                        if (!isGrease(g)) curves.add(g)
                        p += 2
                    }
                }
                0x000b -> if (extLen >= 1) { // ec_point_formats
                    val fmtLen = buf[pos].toInt() and 0xFF
                    var p = pos + 1
                    val listEnd = (p + fmtLen).coerceAtMost(pos + extLen)
                    while (p < listEnd) {
                        ecFormats.add(buf[p].toInt() and 0xFF)
                        p++
                    }
                }
                0x0010 -> if (extLen >= 3) { // ALPN
                    var p = pos + 2
                    val listEnd = (pos + extLen).coerceAtMost(extEnd)
                    while (p < listEnd) {
                        val protoLen = buf[p].toInt() and 0xFF
                        p++
                        if (p + protoLen <= listEnd && protoLen > 0) {
                            alpnList.add(String(buf, p, protoLen, StandardCharsets.US_ASCII))
                        }
                        p += protoLen
                    }
                }
            }
            pos += extLen
        }

        val ja3Raw = "$clientVersion,${ciphers.joinToString("-")},${exts.joinToString("-")},${curves.joinToString("-")},${ecFormats.joinToString("-")}"
        // JA3 specification defines fingerprint hash as MD5 hex of the parameter tuple.
        val ja3Hash = runCatching {
            MessageDigest.getInstance("MD5")
                .digest(ja3Raw.toByteArray(StandardCharsets.US_ASCII))
                .joinToString("") { "%02x".format(it) }
        }.getOrDefault("")

        return TlsClientHelloInfo(
            sniHost = sniHost,
            ja3Fingerprint = ja3Hash,
            alpnProtocols = alpnList,
        )
    }

    private fun isGrease(v: Int): Boolean = (v and 0x0f0f) == 0x0a0a
    private fun u16(b: ByteArray, idx: Int): Int = ((b[idx].toInt() and 0xFF) shl 8) or (b[idx + 1].toInt() and 0xFF)
}

// --- Section: CaptureMitmProxyEngine ---

internal class CaptureMitmProxyEngine(
    private val vpnService: VpnService,
    private val certManager: CaptureCertManager,
) {
    private val running = AtomicBoolean(false)
    private var serverSocket: ServerSocket? = null
    private val executor: ExecutorService = Executors.newCachedThreadPool()

    @Volatile
    var port: Int = 0
        private set

    fun start(): Int {
        if (running.get() && port > 0) return port
        certManager.ensureCaReady()
        val server = ServerSocket(0, 128, InetAddress.getByName("127.0.0.1"))
        serverSocket = server
        port = server.localPort
        running.set(true)
        executor.execute {
            while (running.get()) {
                val client = runCatching { server.accept() }.getOrNull() ?: break
                executor.execute { handleSocksClient(client) }
            }
        }
        return port
    }

    fun stop() {
        running.set(false)
        runCatching { serverSocket?.close() }
        serverSocket = null
        port = 0
        executor.shutdownNow()
    }

    private fun handleSocksClient(client: Socket) {
        var socksUdpSocket: DatagramSocket? = null
        try {
            client.soTimeout = 30_000
            val input = PushbackInputStream(BufferedInputStream(client.getInputStream()), 8192)
            val out = client.getOutputStream()

            val ver = input.read()
            if (ver != 0x05) {
                // Support direct HTTP CONNECT fallback if a client speaks plain HTTP proxy
                if (ver > 0) input.unread(ver)
                relayRawDirectOrHttp(client, input, out)
                return
            }

            val nMethods = input.read()
            if (nMethods <= 0) return
            repeat(nMethods) { if (input.read() < 0) return }
            out.write(byteArrayOf(0x05, 0x00)) // No auth required
            out.flush()

            val reqHdr = readExact(input, 4)
            val cmd = reqHdr[1].toInt() and 0xFF
            val atyp = reqHdr[3].toInt() and 0xFF

            val dstHost = when (atyp) {
                0x01 -> InetAddress.getByAddress(readExact(input, 4)).hostAddress.orEmpty()
                0x03 -> {
                    val len = input.read()
                    if (len <= 0) throw IOException("Invalid SOCKS5 domain len")
                    String(readExact(input, len), StandardCharsets.US_ASCII)
                }
                0x04 -> InetAddress.getByAddress(readExact(input, 16)).hostAddress.orEmpty()
                else -> throw IOException("Unsupported SOCKS5 ATYP $atyp")
            }
            val portBytes = readExact(input, 2)
            val dstPort = ((portBytes[0].toInt() and 0xFF) shl 8) or (portBytes[1].toInt() and 0xFF)

            if (cmd == 0x03) { // UDP ASSOCIATE (supports DNS & UDP relays cleanly)
                socksUdpSocket = DatagramSocket(0, InetAddress.getByName("127.0.0.1"))
                val bindPort = socksUdpSocket.localPort
                val reply = byteArrayOf(
                    0x05, 0x00, 0x00, 0x01, 127, 0, 0, 1,
                    ((bindPort shr 8) and 0xFF).toByte(),
                    (bindPort and 0xFF).toByte(),
                )
                out.write(reply)
                out.flush()
                runSocks5UdpRelay(client, socksUdpSocket)
                return
            }

            if (cmd != 0x01) {
                out.write(byteArrayOf(0x05, 0x07, 0x00, 0x01, 0, 0, 0, 0, 0, 0))
                out.flush()
                return
            }

            // Acknowledge TCP CONNECT immediately so client sends ClientHello / HTTP request
            out.write(byteArrayOf(0x05, 0x00, 0x00, 0x01, 127, 0, 0, 1, 0, 0))
            out.flush()

            val peekBuf = ByteArray(4096)
            val peekLen = input.read(peekBuf)
            if (peekLen <= 0) return
            input.unread(peekBuf, 0, peekLen)

            val firstByte = peekBuf[0].toInt() and 0xFF
            if (firstByte == 0x16) {
                val hello = ClientHelloJa3Parser.parse(peekBuf, peekLen)
                val targetHost = hello.sniHost.ifBlank { dstHost }
                handleTlsIntercept(client, input, targetHost, dstPort, hello)
            } else if (looksLikeHttpMethod(peekBuf, peekLen)) {
                handlePlainHttp(client, input, out, dstHost, dstPort)
            } else {
                handleOpaqueTcpTunnel(input, out, dstHost, dstPort)
            }
        } catch (_: Exception) {
        } finally {
            runCatching { socksUdpSocket?.close() }
            runCatching { client.close() }
        }
    }

    private fun handleTlsIntercept(
        rawClient: Socket,
        clientPushback: PushbackInputStream,
        targetHost: String,
        targetPort: Int,
        hello: TlsClientHelloInfo,
    ) {
        val wrappedClient = PushbackSocket(rawClient, clientPushback)
        val localTls = certManager.wrapClientSocketAsTlsServer(wrappedClient, targetHost)
        var upstreamTls: SSLSocket? = null
        try {
            localTls.startHandshake()

            val upstreamTcp = openProtectedTcpSocket(targetHost, targetPort)
            val factory = SSLSocketFactory.getDefault() as SSLSocketFactory
            upstreamTls = factory.createSocket(upstreamTcp, targetHost, targetPort, true) as SSLSocket
            val params: SSLParameters = upstreamTls.sslParameters
            params.endpointIdentificationAlgorithm = "HTTPS"
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                params.applicationProtocols = arrayOf("http/1.1")
            }
            upstreamTls.sslParameters = params
            upstreamTls.startHandshake()

            val alpn = hello.alpnProtocols.joinToString(",")
            relayHttp1Loop(
                clientIn = BufferedInputStream(localTls.inputStream),
                clientOut = localTls.outputStream,
                upstreamIn = BufferedInputStream(upstreamTls.inputStream),
                upstreamOut = upstreamTls.outputStream,
                scheme = "https",
                fallbackHost = targetHost,
                fallbackPort = targetPort,
                ja3 = hello.ja3Fingerprint,
                alpn = alpn,
            )
        } finally {
            runCatching { localTls.close() }
            runCatching { upstreamTls?.close() }
        }
    }

    private fun handlePlainHttp(
        client: Socket,
        clientPushback: PushbackInputStream,
        clientOut: OutputStream,
        dstHost: String,
        dstPort: Int,
    ) {
        val upstream = openProtectedTcpSocket(dstHost, dstPort)
        try {
            relayHttp1Loop(
                clientIn = BufferedInputStream(clientPushback),
                clientOut = clientOut,
                upstreamIn = BufferedInputStream(upstream.getInputStream()),
                upstreamOut = upstream.getOutputStream(),
                scheme = "http",
                fallbackHost = dstHost,
                fallbackPort = dstPort,
                ja3 = "",
                alpn = "http/1.1",
            )
        } finally {
            runCatching { upstream.close() }
            runCatching { client.close() }
        }
    }

    private fun handleOpaqueTcpTunnel(
        clientIn: InputStream,
        clientOut: OutputStream,
        dstHost: String,
        dstPort: Int,
    ) {
        val upstream = openProtectedTcpSocket(dstHost, dstPort)
        try {
            pipeBidirectional(clientIn, clientOut, upstream.getInputStream(), upstream.getOutputStream())
        } finally {
            runCatching { upstream.close() }
        }
    }

    private fun relayRawDirectOrHttp(client: Socket, input: PushbackInputStream, out: OutputStream) {
        val head = readHeaderBlock(input)
        val reqLine = head.firstOrNull().orEmpty()
        if (reqLine.startsWith("CONNECT ", ignoreCase = true)) {
            val target = reqLine.substringAfter(' ').substringBefore(' ').trim()
            val host = target.substringBefore(':')
            val p = target.substringAfter(':', "443").toIntOrNull() ?: 443
            out.write("HTTP/1.1 200 Connection Established\r\n\r\n".toByteArray(StandardCharsets.US_ASCII))
            out.flush()
            val peekBuf = ByteArray(4096)
            val peekLen = input.read(peekBuf)
            if (peekLen > 0) {
                input.unread(peekBuf, 0, peekLen)
                if ((peekBuf[0].toInt() and 0xFF) == 0x16) {
                    val hello = ClientHelloJa3Parser.parse(peekBuf, peekLen)
                    handleTlsIntercept(client, input, hello.sniHost.ifBlank { host }, p, hello)
                    return
                }
            }
            handleOpaqueTcpTunnel(input, out, host, p)
        }
    }

    private fun relayHttp1Loop(
        clientIn: BufferedInputStream,
        clientOut: OutputStream,
        upstreamIn: BufferedInputStream,
        upstreamOut: OutputStream,
        scheme: String,
        fallbackHost: String,
        fallbackPort: Int,
        ja3: String,
        alpn: String,
    ) {
        while (running.get()) {
            val reqLines = readHeaderBlock(clientIn)
            if (reqLines.isEmpty()) break
            val requestLine = reqLines[0]
            val parts = requestLine.split(' ', limit = 3)
            val method = parts.getOrNull(0).orEmpty().uppercase(Locale.ROOT)
            val pathOrUrl = parts.getOrNull(1).orEmpty()
            val reqHeaders = parseHeadersPreserveOrder(reqLines.drop(1))

            val hostHeader = reqHeaders.entries.firstOrNull { it.key.equals("host", true) }?.value.orEmpty()
            val effectiveHost = hostHeader.ifBlank {
                if ((scheme == "https" && fallbackPort == 443) || (scheme == "http" && fallbackPort == 80)) fallbackHost
                else "$fallbackHost:$fallbackPort"
            }
            val fullUrl = if (pathOrUrl.startsWith("http://", true) || pathOrUrl.startsWith("https://", true)) {
                pathOrUrl
            } else {
                "$scheme://$effectiveHost$pathOrUrl"
            }

            val startedMs = SystemClock.elapsedRealtime()
            writeHeaderBlock(upstreamOut, reqLines)
            val reqBodyPreview = forwardRequestBody(clientIn, upstreamOut, reqHeaders)
            upstreamOut.flush()

            val resLines = readHeaderBlock(upstreamIn)
            if (resLines.isEmpty()) break
            val statusLine = resLines[0]
            val statusCode = statusLine.split(' ').getOrNull(1)?.toIntOrNull() ?: 0
            val resHeaders = parseHeadersPreserveOrder(resLines.drop(1))

            writeHeaderBlock(clientOut, resLines)
            val capturedBody = forwardAndCaptureResponseBody(method, statusCode, resHeaders, upstreamIn, clientOut)
            clientOut.flush()
            val durationMs = (SystemClock.elapsedRealtime() - startedMs).coerceAtLeast(0L)

            val contentType = resHeaders.entries.firstOrNull { it.key.equals("content-type", true) }?.value.orEmpty()
            val contentEnc = resHeaders.entries.firstOrNull { it.key.equals("content-encoding", true) }?.value.orEmpty()
            val decodedBytes = if (contentEnc.contains("gzip", true) && capturedBody.previewBytes.isNotEmpty()) {
                runCatching { GZIPInputStream(capturedBody.previewBytes.inputStream()).use { it.readBytes() } }
                    .getOrDefault(capturedBody.previewBytes)
            } else {
                capturedBody.previewBytes
            }

            CaptureStudioEngine.onVpnMitmNetworkEvent(
                url = fullUrl,
                method = method,
                statusCode = statusCode,
                statusLine = statusLine,
                contentType = contentType,
                durationMs = durationMs,
                reqHeaders = reqHeaders,
                resHeaders = resHeaders,
                reqBodyPreview = reqBodyPreview,
                bodyBytes = decodedBytes,
                totalBodyBytes = capturedBody.totalBytes,
                bodyTruncated = capturedBody.truncated,
                ja3Fingerprint = ja3,
                alpnProtocol = alpn,
            )

            if (statusCode == 101) {
                pipeBidirectional(clientIn, clientOut, upstreamIn, upstreamOut)
                break
            }
            val reqConn = reqHeaders.entries.firstOrNull { it.key.equals("connection", true) }?.value.orEmpty()
            val resConn = resHeaders.entries.firstOrNull { it.key.equals("connection", true) }?.value.orEmpty()
            if (reqConn.equals("close", true) || resConn.equals("close", true) || capturedBody.closedByEof) {
                break
            }
        }
    }

    private fun openProtectedTcpSocket(host: String, port: Int): Socket {
        val sock = Socket()
        vpnService.protect(sock)
        sock.connect(InetSocketAddress(host, port), 15_000)
        sock.soTimeout = 30_000
        return sock
    }

    private fun runSocks5UdpRelay(controlSocket: Socket, localUdp: DatagramSocket) {
        val outUdp = DatagramSocket()
        vpnService.protect(outUdp)
        localUdp.soTimeout = 30_000
        outUdp.soTimeout = 30_000
        val clientAddr = AtomicReference<InetAddress?>(null)
        val clientPort = AtomicInteger(0)

        val returnFuture = executor.submit {
            val recvBuf = ByteArray(4096)
            try {
                while (running.get() && !controlSocket.isClosed && !localUdp.isClosed) {
                    val pkt = DatagramPacket(recvBuf, recvBuf.size)
                    outUdp.receive(pkt)
                    val targetAddr = clientAddr.get() ?: continue
                    val targetPort = clientPort.get()
                    if (targetPort <= 0) continue

                    val srcAddrBytes = pkt.address.address
                    val atyp: Byte = if (srcAddrBytes.size == 4) 0x01 else 0x04
                    val hdr = ByteArray(4 + srcAddrBytes.size + 2 + pkt.length)
                    hdr[0] = 0; hdr[1] = 0; hdr[2] = 0; hdr[3] = atyp
                    System.arraycopy(srcAddrBytes, 0, hdr, 4, srcAddrBytes.size)
                    val pIdx = 4 + srcAddrBytes.size
                    hdr[pIdx] = ((pkt.port shr 8) and 0xFF).toByte()
                    hdr[pIdx + 1] = (pkt.port and 0xFF).toByte()
                    System.arraycopy(pkt.data, pkt.offset, hdr, pIdx + 2, pkt.length)
                    localUdp.send(DatagramPacket(hdr, hdr.size, targetAddr, targetPort))
                }
            } catch (_: Exception) {
            }
        }

        try {
            val buf = ByteArray(4096)
            while (running.get() && !controlSocket.isClosed) {
                val pkt = DatagramPacket(buf, buf.size)
                localUdp.receive(pkt)
                clientAddr.set(pkt.address)
                clientPort.set(pkt.port)
                if (pkt.length < 10) continue
                val atyp = buf[3].toInt() and 0xFF
                val (addr, headerLen) = when (atyp) {
                    0x01 -> InetAddress.getByAddress(buf.copyOfRange(4, 8)) to 10
                    0x04 -> if (pkt.length >= 22) InetAddress.getByAddress(buf.copyOfRange(4, 20)) to 22 else continue
                    0x03 -> {
                        val dLen = buf[4].toInt() and 0xFF
                        if (pkt.length >= 7 + dLen) {
                            InetAddress.getByName(String(buf, 5, dLen, StandardCharsets.US_ASCII)) to (7 + dLen)
                        } else continue
                    }
                    else -> continue
                }
                val dstPort = ((buf[headerLen - 2].toInt() and 0xFF) shl 8) or (buf[headerLen - 1].toInt() and 0xFF)
                val payloadLen = pkt.length - headerLen
                if (payloadLen > 0) {
                    outUdp.send(DatagramPacket(buf, headerLen, payloadLen, addr, dstPort))
                }
            }
        } catch (_: Exception) {
        } finally {
            returnFuture.cancel(true)
            runCatching { outUdp.close() }
            runCatching { localUdp.close() }
        }
    }

    private fun pipeBidirectional(aIn: InputStream, aOut: OutputStream, bIn: InputStream, bOut: OutputStream) {
        val f1 = executor.submit {
            runCatching {
                val buf = ByteArray(8192)
                while (running.get()) {
                    val n = aIn.read(buf)
                    if (n < 0) break
                    bOut.write(buf, 0, n)
                    bOut.flush()
                }
            }
        }
        val f2 = executor.submit {
            runCatching {
                val buf = ByteArray(8192)
                while (running.get()) {
                    val n = bIn.read(buf)
                    if (n < 0) break
                    aOut.write(buf, 0, n)
                    aOut.flush()
                }
            }
        }
        runCatching { f1.get() }
        runCatching { f2.get() }
    }

    private fun readHeaderBlock(input: InputStream): List<String> {
        val lines = mutableListOf<String>()
        while (true) {
            val line = readCrLfLine(input) ?: break
            if (line.isEmpty()) {
                if (lines.isEmpty()) continue else break
            }
            lines.add(line)
            if (lines.size > 200) break
        }
        return lines
    }

    private fun readCrLfLine(input: InputStream): String? {
        val baos = ByteArrayOutputStream(128)
        while (true) {
            val b = input.read()
            if (b < 0) return if (baos.size() == 0) null else baos.toString(StandardCharsets.ISO_8859_1.name())
            if (b == '\n'.code) break
            if (b != '\r'.code) baos.write(b)
        }
        return baos.toString(StandardCharsets.ISO_8859_1.name())
    }

    private fun writeHeaderBlock(out: OutputStream, lines: List<String>) {
        for (l in lines) {
            out.write(l.toByteArray(StandardCharsets.ISO_8859_1))
            out.write('\r'.code)
            out.write('\n'.code)
        }
        out.write('\r'.code)
        out.write('\n'.code)
    }

    private fun parseHeadersPreserveOrder(lines: List<String>): Map<String, String> {
        val map = linkedMapOf<String, String>()
        for (l in lines) {
            val idx = l.indexOf(':')
            if (idx <= 0) continue
            val k = l.substring(0, idx).trim()
            val v = l.substring(idx + 1).trim()
            map[k] = if (map.containsKey(k)) "${map[k]}\n$v" else v
        }
        return map
    }

    private fun forwardRequestBody(input: InputStream, out: OutputStream, headers: Map<String, String>): String {
        val te = headers.entries.firstOrNull { it.key.equals("transfer-encoding", true) }?.value.orEmpty()
        val cl = headers.entries.firstOrNull { it.key.equals("content-length", true) }?.value?.toLongOrNull() ?: 0L
        val preview = ByteArrayOutputStream()
        if (te.contains("chunked", true)) {
            forwardChunked(input, out, preview, 8192)
        } else if (cl > 0L) {
            forwardFixed(input, out, cl, preview, 8192)
        }
        return String(preview.toByteArray(), StandardCharsets.UTF_8)
    }

    private data class ResponseBodyCapture(
        val previewBytes: ByteArray,
        val totalBytes: Long,
        val truncated: Boolean,
        val closedByEof: Boolean,
    )

    private fun forwardAndCaptureResponseBody(
        method: String,
        statusCode: Int,
        headers: Map<String, String>,
        input: InputStream,
        out: OutputStream,
    ): ResponseBodyCapture {
        if (method == "HEAD" || statusCode in 100..199 || statusCode == 204 || statusCode == 304) {
            return ResponseBodyCapture(ByteArray(0), 0L, truncated = false, closedByEof = false)
        }
        val te = headers.entries.firstOrNull { it.key.equals("transfer-encoding", true) }?.value.orEmpty()
        val cl = headers.entries.firstOrNull { it.key.equals("content-length", true) }?.value?.toLongOrNull() ?: -1L
        val maxPreview = 131_072
        val preview = ByteArrayOutputStream()
        return when {
            te.contains("chunked", true) -> {
                val total = forwardChunked(input, out, preview, maxPreview)
                ResponseBodyCapture(preview.toByteArray(), total, total > maxPreview, closedByEof = false)
            }
            cl >= 0L -> {
                val total = forwardFixed(input, out, cl, preview, maxPreview)
                ResponseBodyCapture(preview.toByteArray(), total, total > maxPreview, closedByEof = false)
            }
            else -> {
                val buf = ByteArray(8192)
                var total = 0L
                while (true) {
                    val n = input.read(buf)
                    if (n < 0) break
                    out.write(buf, 0, n)
                    total += n
                    if (preview.size() < maxPreview) {
                        preview.write(buf, 0, minOf(n, maxPreview - preview.size()))
                    }
                }
                ResponseBodyCapture(preview.toByteArray(), total, total > maxPreview, closedByEof = true)
            }
        }
    }

    private fun forwardFixed(
        input: InputStream,
        out: OutputStream,
        len: Long,
        preview: ByteArrayOutputStream,
        maxPreview: Int,
    ): Long {
        var remaining = len
        val buf = ByteArray(8192)
        while (remaining > 0L) {
            val n = input.read(buf, 0, minOf(buf.size.toLong(), remaining).toInt())
            if (n < 0) break
            out.write(buf, 0, n)
            if (preview.size() < maxPreview) {
                preview.write(buf, 0, minOf(n, maxPreview - preview.size()))
            }
            remaining -= n
        }
        return len - remaining
    }

    private fun forwardChunked(
        input: InputStream,
        out: OutputStream,
        preview: ByteArrayOutputStream,
        maxPreview: Int,
    ): Long {
        var totalDecoded = 0L
        val buf = ByteArray(8192)
        while (true) {
            val sizeLine = readCrLfLine(input) ?: break
            out.write(sizeLine.toByteArray(StandardCharsets.ISO_8859_1))
            out.write('\r'.code); out.write('\n'.code)
            val chunkSize = sizeLine.substringBefore(';').trim().toLongOrNull(16) ?: 0L
            if (chunkSize == 0L) {
                while (true) {
                    val trailer = readCrLfLine(input) ?: break
                    out.write(trailer.toByteArray(StandardCharsets.ISO_8859_1))
                    out.write('\r'.code); out.write('\n'.code)
                    if (trailer.isEmpty()) break
                }
                break
            }
            var rem = chunkSize
            while (rem > 0L) {
                val n = input.read(buf, 0, minOf(buf.size.toLong(), rem).toInt())
                if (n < 0) break
                out.write(buf, 0, n)
                totalDecoded += n
                if (preview.size() < maxPreview) {
                    preview.write(buf, 0, minOf(n, maxPreview - preview.size()))
                }
                rem -= n
            }
            readCrLfLine(input)
            out.write('\r'.code); out.write('\n'.code)
        }
        return totalDecoded
    }

    private fun readExact(input: InputStream, count: Int): ByteArray {
        val buf = ByteArray(count)
        var off = 0
        while (off < count) {
            val n = input.read(buf, off, count - off)
            if (n < 0) throw EOFException("Unexpected EOF")
            off += n
        }
        return buf
    }

    private fun looksLikeHttpMethod(buf: ByteArray, len: Int): Boolean {
        val head = String(buf, 0, minOf(len, 12), StandardCharsets.US_ASCII)
        return head.startsWith("GET ") || head.startsWith("POST ") || head.startsWith("PUT ") ||
            head.startsWith("DELETE ") || head.startsWith("HEAD ") || head.startsWith("OPTIONS ") ||
            head.startsWith("PATCH ")
    }

    private class PushbackSocket(
        private val delegate: Socket,
        private val pushbackIn: PushbackInputStream,
    ) : Socket() {
        override fun getInputStream(): InputStream = pushbackIn
        override fun getOutputStream(): OutputStream = delegate.getOutputStream()
        override fun getInetAddress(): InetAddress = delegate.inetAddress
        override fun getPort(): Int = delegate.port
        override fun getLocalPort(): Int = delegate.localPort
        override fun isClosed(): Boolean = delegate.isClosed
        override fun close() = delegate.close()
    }
}
