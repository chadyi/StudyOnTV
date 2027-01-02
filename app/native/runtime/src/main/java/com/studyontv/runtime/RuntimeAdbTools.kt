package com.studyontv.runtime

import android.annotation.TargetApi
import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import com.studyontv.host.HostBridge
import com.studyontv.host.OsKernel
import com.studyontv.host.RuntimeApiRequest
import com.studyontv.host.RuntimeApiResponse
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.EOFException
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.math.BigInteger
import java.net.InetSocketAddress
import java.net.Socket
import java.net.SocketTimeoutException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.KeyFactory
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.Signature
import java.security.interfaces.RSAPrivateKey
import java.security.interfaces.RSAPublicKey
import java.security.spec.PKCS8EncodedKeySpec
import java.security.spec.X509EncodedKeySpec

/**
 * 热更内核侧本机回环 ADB 工具（仅连 127.0.0.1，满足 EU Local-Only 零外联守卫）：
 * - 复用宿主 `filesDir/local_adb_key` 与 `remote@studyontv` 身份，已授权过遥控器的电视不重复弹窗；
 * - 承接 `POST /api/tv-remote/shell` 与 `POST /api/update/install-adb`，让 v0.7.8+ 存量设备无需重装主包即可热更获得。
 */
object RuntimeAdbTools {
    private const val LOOPBACK = "127.0.0.1"
    private const val DEFAULT_PORT = 5555
    private const val USER_HOST = "remote@studyontv"
    private const val SHELL_TIMEOUT_MS = 30_000
    private const val SHELL_MAX_BYTES = 2 * 1024 * 1024
    private const val INSTALL_TIMEOUT_MS = 180_000
    private const val INSTALL_MAX_BYTES = 4 * 1024 * 1024
    private const val MIME_APK = "application/vnd.android.package-archive"
    internal const val HOST_EXEC_PATH = "/api/tv-remote/host-exec"

    private const val A_CNXN = 0x4e584e43
    private const val A_OPEN = 0x4e45504f
    private const val A_OKAY = 0x59414b4f
    private const val A_CLSE = 0x45534c43
    private const val A_WRTE = 0x45545257
    private const val A_AUTH = 0x48545541
    private const val AUTH_TOKEN = 1
    private const val AUTH_SIGNATURE = 2
    private const val AUTH_RSAPUBLICKEY = 3
    private const val ADB_VERSION = 0x01000000
    private const val ADB_VERSION_SKIP_CHECKSUM = 0x01000001
    private const val CLIENT_MAX_PAYLOAD = 256 * 1024
    private const val MAX_FRAME_PAYLOAD = 1024 * 1024
    private const val MODULUS_SIZE = 256
    private const val MODULUS_WORDS = 64
    private const val PUBKEY_STRUCT_BYTES = 4 + 4 + MODULUS_SIZE * 2 + 4
    private val EMPTY = ByteArray(0)
    private val SHA1_PREFIX = byteArrayOf(
        0x30, 0x21, 0x30, 0x09, 0x06, 0x05, 0x2b, 0x0e,
        0x03, 0x02, 0x1a, 0x05, 0x00, 0x04, 0x14
    )
    private const val B64 = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/"

    private data class Packet(val command: Int, val arg0: Int, val arg1: Int, val payload: ByteArray)

    fun handleApi(
        request: RuntimeApiRequest,
        bridge: HostBridge?,
        kernel: OsKernel?
    ): RuntimeApiResponse? {
        if (request.method != "POST") return null
        val isShell = request.path == "/api/tv-remote/shell"
        val isInstall = request.path == "/api/update/install-adb"
        if (!isShell && !isInstall) return null
        if (!request.isParent) return RuntimeApiResponse(403, """{"error":"forbidden"}""")
        if (kernel == null) {
            return errorResponse(
                400,
                "unsupported_host",
                "当前主包底座版本较低，请先升级设备端主包至 v0.7.8 及以上再使用本机 ADB 命令与兜底安装"
            )
        }
        return try {
            val ctx = kernel.appContext
            val port = resolveAdbPort(bridge)
            if (isShell) {
                val input = if (request.body.isBlank()) JSONObject() else JSONObject(request.body)
                val cmd = validateShellCommand(input.optString("command", ""))
                tryHostExec(bridge, cmd, SHELL_TIMEOUT_MS)?.let { return it }
                val out = runLoopbackShell(ctx, port, cmd, SHELL_TIMEOUT_MS, SHELL_MAX_BYTES)
                RuntimeApiResponse(200, JSONObject().put("ok", true).put("output", out).toString())
            } else {
                val res = installDownloadedApk(ctx, port, bridge)
                RuntimeApiResponse(200, res.toString())
            }
        } catch (e: org.json.JSONException) {
            errorResponse(400, "bad_request", "请求内容格式错误")
        } catch (e: Exception) {
            bridge?.log("warn", "AdbTools", "${request.path} failed: ${e.message?.take(160)}")
            errorResponse(400, "bad_request", e.message?.take(240)?.ifBlank { null } ?: "本机 ADB 执行失败")
        }
    }

    fun validateShellCommand(command: String): String {
        val cmd = command.trim().replace("\r", "")
        require(cmd.isNotEmpty()) { "请输入要执行的命令" }
        require(cmd.length <= 2000) { "单条命令不能超过 2000 字符" }
        require(!cmd.contains('\u0000')) { "命令包含非法字符" }
        return cmd
    }

    fun shellQuote(arg: String): String = "'" + arg.replace("'", "'\\''") + "'"

    /**
     * 先经 shell 复制到 /data/local/tmp 再执行 pm install -r，避免 Android 7+ 上 system_server
     * 受 SELinux 限制无法直接读取 /sdcard 或外部缓存目录；若极少数 ROM 不可写 tmp 则直接安装原路径。
     */
    fun buildAdbInstallCommand(apkPath: String): String {
        val quoted = shellQuote(apkPath)
        val tmp = "/data/local/tmp/studyontv-update.apk"
        return "if cp $quoted $tmp 2>/dev/null; then pm install -r $tmp; rm -f $tmp; else pm install -r $quoted; fi"
    }

    fun resolveAdbPort(bridge: HostBridge?): Int {
        if (bridge == null) return DEFAULT_PORT
        return try {
            val raw = bridge.localApi(
                method = "GET",
                path = "/api/tv-remote/status?connect=0",
                asParent = true,
                bypassIntercept = true
            )
            val resp = JSONObject(raw)
            if (resp.optInt("status", 0) !in 200..299) return DEFAULT_PORT
            val body = JSONObject(resp.optString("body", "{}"))
            body.optInt("port", DEFAULT_PORT).takeIf { it in 1024..65535 } ?: DEFAULT_PORT
        } catch (_: Exception) {
            DEFAULT_PORT
        }
    }

    /**
     * 优先让宿主复用遥控器现有的唯一 ADB 连接；旧主包没有该内部接口时返回 null，回退到本模块直连。
     */
    fun tryHostExec(bridge: HostBridge?, command: String, timeoutMs: Int): RuntimeApiResponse? {
        if (bridge == null) return null
        val payload = JSONObject().put("command", command).put("timeoutMs", timeoutMs).toString()
        val raw = try {
            bridge.localApi(
                method = "POST",
                path = HOST_EXEC_PATH,
                bodyJson = payload,
                asParent = true,
                bypassIntercept = true
            )
        } catch (_: Exception) {
            return null
        }
        val resp = try { JSONObject(raw) } catch (_: Exception) { return null }
        val status = resp.optInt("status", 0)
        if (status == 404 || status == 405) return null
        val bodyText = resp.optString("body", "")
        if (status in 200..299) return RuntimeApiResponse(200, bodyText)
        val message = try {
            JSONObject(bodyText).optString("message", "")
        } catch (_: Exception) { "" }
        val errorBody = if (bodyText.isNotBlank()) bodyText.take(2048)
        else errorResponse(400, "bad_request", message.ifBlank { "本机 ADB 执行失败" }).jsonBody
        return RuntimeApiResponse(if (status in 400..499) status else 400, errorBody)
    }

    private fun installDownloadedApk(context: Context, port: Int, bridge: HostBridge?): JSONObject {
        val file = File(File(context.cacheDir, "updates"), "update.apk")
        require(file.isFile && file.length() > 0L) { "安装包尚未下载完成，请先下载后再试" }
        val target = shellReadableApk(context, file, archiveVersionName(context, file, bridge))
        val command = buildAdbInstallCommand(target.absolutePath)
        val hostResult = tryHostExec(bridge, command, INSTALL_TIMEOUT_MS)
        val out = if (hostResult != null) {
            if (hostResult.statusCode !in 200..299) {
                val msg = try {
                    JSONObject(hostResult.jsonBody).optString("message", "")
                } catch (_: Exception) { "" }
                throw IOException(msg.ifBlank { "本机 ADB 执行失败" })
            }
            try { JSONObject(hostResult.jsonBody).optString("output", "") } catch (_: Exception) { "" }
        } else {
            runLoopbackShell(context, port, command, INSTALL_TIMEOUT_MS, INSTALL_MAX_BYTES)
        }
        val ok = out.contains("Success", ignoreCase = true)
        bridge?.log("info", "Install", "adb fallback install ok=$ok file=${target.name}")
        return JSONObject()
            .put("ok", ok)
            .put("output", out.trim())
            .put("path", target.absolutePath)
    }

    @Suppress("DEPRECATION")
    private fun archiveVersionName(context: Context, file: File, bridge: HostBridge?): String =
        runCatching {
            context.packageManager.getPackageArchiveInfo(file.absolutePath, 0)?.versionName?.takeIf { it.isNotBlank() }
        }.getOrNull().orEmpty().ifEmpty { bridge?.env?.versionName.orEmpty().ifEmpty { "update" } }

    internal fun downloadDisplayName(versionName: String): String {
        val clean = versionName.trim().ifEmpty { "unknown" }.replace(Regex("[^0-9A-Za-z._-]"), "-")
        return "StudyOnTV-$clean.apk"
    }

    @Suppress("DEPRECATION")
    private fun shellReadableApk(context: Context, file: File, versionName: String): File {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val displayName = downloadDisplayName(versionName)
            val published = runCatching { publishToPublicDownloads(context, file, displayName) }.getOrNull()
            if (published == true) {
                val dir = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
                val target = File(dir, displayName)
                // 校验字节数与当前下载包一致，防止 MediaStore 因同名冲突自动改名而误装旧包
                if (target.isFile && target.length() == file.length()) return target
            }
        }
        val ext = context.externalCacheDir ?: throw IllegalStateException("无法准备可读安装包")
        val shared = File(ext, "studyontv-update.adb.apk")
        file.inputStream().use { input ->
            shared.outputStream().use { output -> input.copyTo(output, 64 * 1024) }
        }
        shared.setReadable(true, false)
        if (!shared.isFile || shared.length() != file.length()) throw IllegalStateException("无法准备可读安装包")
        return shared
    }

    @TargetApi(Build.VERSION_CODES.Q)
    private fun publishToPublicDownloads(ctx: Context, file: File, displayName: String): Boolean {
        val resolver = ctx.contentResolver
        val collection = MediaStore.Downloads.EXTERNAL_CONTENT_URI
        runCatching {
            resolver.query(
                collection,
                arrayOf(MediaStore.Downloads._ID),
                "${MediaStore.Downloads.DISPLAY_NAME}=?",
                arrayOf(displayName),
                null
            )?.use { cursor ->
                while (cursor.moveToNext()) {
                    val id = cursor.getLong(0)
                    runCatching { resolver.delete(ContentUris.withAppendedId(collection, id), null, null) }
                }
            }
        }
        val values = ContentValues().apply {
            put(MediaStore.Downloads.DISPLAY_NAME, displayName)
            put(MediaStore.Downloads.MIME_TYPE, MIME_APK)
            put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS)
            put(MediaStore.Downloads.IS_PENDING, 1)
        }
        val uri = resolver.insert(collection, values) ?: return false
        val written = runCatching {
            resolver.openOutputStream(uri)?.use { output ->
                file.inputStream().use { input -> input.copyTo(output, 64 * 1024) }
            } ?: error("openOutputStream returned null")
        }.isSuccess
        if (!written) {
            runCatching { resolver.delete(uri, null, null) }
            return false
        }
        runCatching { resolver.update(uri, ContentValues().apply { put(MediaStore.Downloads.IS_PENDING, 0) }, null, null) }
        return true
    }

    private fun runLoopbackShell(
        context: Context,
        port: Int,
        command: String,
        timeoutMs: Int,
        maxBytes: Int
    ): String {
        require(port in 1024..65535) { "ADB 端口需在 1024–65535 之间" }
        val keyPair = loadOrCreateKeyPair(context)
        val socket = Socket()
        try {
            socket.tcpNoDelay = true
            try {
                socket.connect(InetSocketAddress(LOOPBACK, port), 2_500)
            } catch (e: Exception) {
                throw IOException("未检测到本机无线 ADB（端口 $port），请先开启网络调试", e)
            }
            socket.soTimeout = 3_500
            val input = socket.getInputStream()
            val output = socket.getOutputStream()
            writePacket(output, Packet(A_CNXN, ADB_VERSION, CLIENT_MAX_PAYLOAD, "host::\u0000".toByteArray(Charsets.UTF_8)))
            var triedSig = false
            var sentPub = false
            var peerVersion = ADB_VERSION_SKIP_CHECKSUM
            while (true) {
                val pkt = try {
                    readPacket(input, ADB_VERSION_SKIP_CHECKSUM)
                } catch (e: SocketTimeoutException) {
                    if (sentPub) throw IOException("请在电视屏幕上点「一律允许」后重试", e)
                    throw IOException("连接本机 ADB 超时，请确认已开启网络调试", e)
                } catch (e: EOFException) {
                    throw IOException("本机 ADB 断开了连接", e)
                }
                when (pkt.command) {
                    A_CNXN -> {
                        peerVersion = pkt.arg0
                        break
                    }
                    A_AUTH -> {
                        if (pkt.arg0 != AUTH_TOKEN) throw IOException("ADB 认证协议异常")
                        if (!triedSig) {
                            triedSig = true
                            val sig = signToken(keyPair.private as RSAPrivateKey, pkt.payload)
                            writePacket(output, Packet(A_AUTH, AUTH_SIGNATURE, 0, sig))
                        } else if (!sentPub) {
                            sentPub = true
                            socket.soTimeout = 4_500
                            val pub = formatAndroidPublicKey(keyPair.public as RSAPublicKey, USER_HOST)
                            writePacket(output, Packet(A_AUTH, AUTH_RSAPUBLICKEY, 0, pub))
                        } else {
                            throw IOException("设备拒绝了 ADB 授权")
                        }
                    }
                    else -> throw IOException("ADB 握手收到非预期指令")
                }
            }

            val deadlineNs = System.nanoTime() + timeoutMs.toLong().coerceAtLeast(1L) * 1_000_000L
            socket.soTimeout = timeoutMs.coerceAtLeast(1)
            val localId = 1
            writePacket(output, Packet(A_OPEN, localId, 0, "shell:$command\u0000".toByteArray(Charsets.UTF_8)))
            val remoteId = awaitStreamOpen(input, output, peerVersion, localId)
            val out = ByteArrayOutputStream()
            while (true) {
                val remainMs = ((deadlineNs - System.nanoTime()) / 1_000_000L).toInt()
                if (remainMs <= 0) {
                    try { writePacket(output, Packet(A_CLSE, localId, remoteId, EMPTY)) } catch (_: Exception) { }
                    throw SocketTimeoutException("本机 ADB 命令执行超时")
                }
                socket.soTimeout = remainMs
                val pkt = readPacket(input, peerVersion)
                when (pkt.command) {
                    A_WRTE -> {
                        if (pkt.arg1 == localId) {
                            if (out.size() < maxBytes) {
                                val remain = maxBytes - out.size()
                                out.write(pkt.payload, 0, minOf(pkt.payload.size, remain))
                            }
                            if (out.size() >= maxBytes) {
                                // 达到输出上限后立即发送 A_CLSE 终止流，避免 logcat 等持续输出命令锁死线程
                                try { writePacket(output, Packet(A_CLSE, localId, pkt.arg0, EMPTY)) } catch (_: Exception) { }
                                break
                            }
                            writePacket(output, Packet(A_OKAY, localId, pkt.arg0, EMPTY))
                        } else {
                            writePacket(output, Packet(A_CLSE, pkt.arg1, pkt.arg0, EMPTY))
                        }
                    }
                    A_CLSE -> {
                        if (pkt.arg1 == localId) {
                            writePacket(output, Packet(A_CLSE, localId, remoteId, EMPTY))
                            break
                        }
                    }
                }
            }
            return out.toString(Charsets.UTF_8.name())
        } finally {
            try { socket.close() } catch (_: Exception) { }
        }
    }

    private fun awaitStreamOpen(input: InputStream, output: OutputStream, peerVersion: Int, localId: Int): Int {
        while (true) {
            val pkt = readPacket(input, peerVersion)
            when (pkt.command) {
                A_OKAY -> if (pkt.arg1 == localId) return pkt.arg0
                A_CLSE -> if (pkt.arg1 == localId) throw IOException("本机 ADB 拒绝打开通道，请确认已允许调试")
                A_WRTE -> writePacket(output, Packet(A_CLSE, pkt.arg1, pkt.arg0, EMPTY))
            }
        }
    }

    @Synchronized
    private fun loadOrCreateKeyPair(context: Context): KeyPair {
        val dir = File(context.filesDir, "local_adb_key").apply { mkdirs() }
        val privFile = File(dir, "adb_rsa.pkcs8")
        val pubFile = File(dir, "adb_rsa.x509")
        if (privFile.isFile && pubFile.isFile) {
            try {
                val kf = KeyFactory.getInstance("RSA")
                val priv = kf.generatePrivate(PKCS8EncodedKeySpec(privFile.readBytes())) as RSAPrivateKey
                val pub = kf.generatePublic(X509EncodedKeySpec(pubFile.readBytes())) as RSAPublicKey
                if (pub.modulus.bitLength() == 2048) return KeyPair(pub, priv)
            } catch (_: Exception) { }
        }
        val kp = KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }.generateKeyPair()
        try {
            privFile.writeBytes(kp.private.encoded)
            privFile.setReadable(false, false); privFile.setReadable(true, true)
            privFile.setWritable(false, false); privFile.setWritable(true, true)
            pubFile.writeBytes(kp.public.encoded)
            pubFile.setReadable(false, false); pubFile.setReadable(true, true)
        } catch (_: Exception) { }
        return kp
    }

    fun formatAndroidPublicKey(pub: RSAPublicKey, userHost: String = USER_HOST): ByteArray {
        val mod = pub.modulus
        val exp = pub.publicExponent.toInt()
        val r32 = BigInteger.ONE.shiftLeft(32)
        val n0inv = r32.subtract(mod.mod(r32).modInverse(r32))
        val rr = BigInteger.ONE.shiftLeft(MODULUS_SIZE * 8).let { it.multiply(it).mod(mod) }
        val buf = ByteBuffer.allocate(PUBKEY_STRUCT_BYTES).order(ByteOrder.LITTLE_ENDIAN)
        buf.putInt(MODULUS_WORDS)
        buf.putInt(n0inv.toInt())
        buf.put(toLeBytes(mod, MODULUS_SIZE))
        buf.put(toLeBytes(rr, MODULUS_SIZE))
        buf.putInt(exp)
        return "${encodeB64(buf.array())} $userHost\u0000".toByteArray(Charsets.UTF_8)
    }

    fun signToken(priv: RSAPrivateKey, token: ByteArray): ByteArray {
        require(token.size == 20) { "ADB token 长度应为 20" }
        val sig = Signature.getInstance("NONEwithRSA")
        sig.initSign(priv)
        sig.update(SHA1_PREFIX)
        sig.update(token)
        return sig.sign()
    }

    private fun toLeBytes(value: BigInteger, len: Int): ByteArray {
        val out = ByteArray(len)
        val be = value.toByteArray()
        var s = be.size - 1
        var d = 0
        while (s >= 0 && d < len) out[d++] = be[s--]
        return out
    }

    private fun encodeB64(input: ByteArray): String {
        val sb = StringBuilder(((input.size + 2) / 3) * 4)
        var i = 0
        while (i < input.size) {
            val b0 = input[i].toInt() and 0xFF
            val has1 = i + 1 < input.size
            val has2 = i + 2 < input.size
            val b1 = if (has1) input[i + 1].toInt() and 0xFF else 0
            val b2 = if (has2) input[i + 2].toInt() and 0xFF else 0
            sb.append(B64[b0 ushr 2])
            sb.append(B64[((b0 and 0x03) shl 4) or (b1 ushr 4)])
            sb.append(if (has1) B64[((b1 and 0x0F) shl 2) or (b2 ushr 6)] else '=')
            sb.append(if (has2) B64[b2 and 0x3F] else '=')
            i += 3
        }
        return sb.toString()
    }

    private fun checksum(data: ByteArray): Int {
        var sum = 0
        for (b in data) sum += (b.toInt() and 0xFF)
        return sum
    }

    private fun writePacket(out: OutputStream, pkt: Packet) {
        val hdr = ByteBuffer.allocate(24).order(ByteOrder.LITTLE_ENDIAN)
            .putInt(pkt.command).putInt(pkt.arg0).putInt(pkt.arg1)
            .putInt(pkt.payload.size).putInt(checksum(pkt.payload)).putInt(pkt.command xor -1).array()
        out.write(hdr)
        if (pkt.payload.isNotEmpty()) out.write(pkt.payload)
        out.flush()
    }

    private fun readPacket(input: InputStream, negotiatedVersion: Int): Packet {
        val hdr = readFully(input, 24)
        val bb = ByteBuffer.wrap(hdr).order(ByteOrder.LITTLE_ENDIAN)
        val cmd = bb.int
        val a0 = bb.int
        val a1 = bb.int
        val len = bb.int
        val chk = bb.int
        val magic = bb.int
        if (magic != (cmd xor -1)) throw IOException("非 ADB 服务响应")
        if (len !in 0..MAX_FRAME_PAYLOAD) throw IOException("ADB 包长度异常：$len")
        val payload = if (len == 0) EMPTY else readFully(input, len)
        val skip = chk == 0 && negotiatedVersion >= ADB_VERSION_SKIP_CHECKSUM
        if (!skip && checksum(payload) != chk) throw IOException("ADB 包校验失败")
        return Packet(cmd, a0, a1, payload)
    }

    private fun readFully(input: InputStream, len: Int): ByteArray {
        val out = ByteArray(len)
        var off = 0
        while (off < len) {
            val n = input.read(out, off, len - off)
            if (n < 0) throw EOFException("ADB 连接已关闭")
            off += n
        }
        return out
    }

    private fun errorResponse(status: Int, error: String, message: String): RuntimeApiResponse =
        RuntimeApiResponse(status, JSONObject().put("error", error).put("message", message).toString())
}
