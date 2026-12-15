package com.priberry.tvos

import android.content.Context
import android.util.Base64
import java.io.DataInputStream
import java.io.File
import java.io.OutputStream
import java.math.BigInteger
import java.net.InetSocketAddress
import java.net.Socket
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.KeyFactory
import java.security.KeyPairGenerator
import java.security.PrivateKey
import java.security.interfaces.RSAPublicKey
import java.security.spec.PKCS8EncodedKeySpec
import java.security.spec.X509EncodedKeySpec
import java.util.concurrent.Semaphore
import java.util.concurrent.TimeUnit
import javax.crypto.Cipher

/**
 * The phone remote's way to press OK, the arrows and letters in any app (founder said yes, 15 Dec 2026).
 *
 * Android lets no ordinary app press keys in another app. The TV's debug connection (adb, already on at
 * 127.0.0.1:5555 on this TV) can, so the home app talks adb to it, the way a computer would, and starts
 * [Injector] as the shell user. The first time, the TV asks "Allow USB debugging?" and the person ticks
 * "Always allow" once; the key that remembers this lives only in this app's private storage.
 *
 * What it can do is deliberately small: it only ever starts Injector, and Injector only presses the keys
 * in its own list and types text. Nothing the phone sends is run as a command.
 *
 * Every call blocks on the network: never call from the main thread.
 */
object AdbLink {
    private const val PORT = 5555
    private const val CNXN = 0x4e584e43
    private const val AUTH = 0x48545541
    private const val OPEN = 0x4e45504f
    private const val OKAY = 0x59414b4f
    private const val CLSE = 0x45534c43
    private const val WRTE = 0x45545257
    private const val VERSION = 0x01000000
    private const val MAX_DATA = 4096
    private const val LOCAL_ID = 7

    private val lock = Any()
    @Volatile private var sock: Socket? = null
    @Volatile private var out: OutputStream? = null
    @Volatile private var remoteId = 0
    @Volatile private var ready = false
    private val canWrite = Semaphore(0)
    private val opened = Semaphore(0)
    private val connected = Semaphore(0)
    private var tokenAnswered = false

    /** "off" until set up, "waiting" while the TV shows Allow, "on" when keys work. */
    @Volatile var status = "off"
        private set

    fun linked(ctx: Context) = ctx.getSharedPreferences("home", Context.MODE_PRIVATE).getBoolean("keysAllowed", false)

    private fun setLinked(ctx: Context, v: Boolean) =
        ctx.getSharedPreferences("home", Context.MODE_PRIVATE).edit().putBoolean("keysAllowed", v).apply()

    // ---- Commands ---------------------------------------------------------------------------------

    fun key(ctx: Context, code: Int) = send(ctx, "k $code")

    /** Whether this TV's debug port answers at all (it's off until someone turns debugging on). */
    fun reachable(): Boolean = try {
        java.net.Socket().use { it.connect(java.net.InetSocketAddress("127.0.0.1", 5555), 600) }
        true
    } catch (e: Exception) { false }
    fun down(ctx: Context, code: Int) = send(ctx, "d $code")
    fun up(ctx: Context, code: Int) = send(ctx, "u $code")
    fun type(ctx: Context, text: String) = send(ctx, "t " + java.net.URLEncoder.encode(text, "UTF-8"))

    /** Switches an app on or off (Speed up). Injector checks the name again before it acts. */
    fun setApp(ctx: Context, pkg: String, on: Boolean): Boolean =
        Speed.safeName(pkg) && send(ctx, (if (on) "e " else "x ") + pkg)

    /** Sends one line to Injector, connecting first if needed. Only after setup: never pops the Allow box. */
    private fun send(ctx: Context, line: String): Boolean {
        if (!linked(ctx)) return false
        repeat(2) {
            if (!ensure(ctx, allowPrompt = false)) return false
            try {
                synchronized(lock) {
                    if (!canWrite.tryAcquire(2, TimeUnit.SECONDS)) throw IllegalStateException("busy")
                    write(WRTE, LOCAL_ID, remoteId, (line + "\n").toByteArray())
                }
                return true
            } catch (e: Exception) {
                drop()
            }
        }
        return false
    }

    /** First-time setup: connects and waits (up to 90 s) for the person to tap Allow on the TV. */
    fun setup(ctx: Context): Boolean {
        val ok = ensure(ctx, allowPrompt = true)
        if (ok) setLinked(ctx, true)
        return ok
    }

    fun forget(ctx: Context) {
        setLinked(ctx, false)
        drop()
    }

    // ---- Connection -------------------------------------------------------------------------------

    private fun ensure(ctx: Context, allowPrompt: Boolean): Boolean {
        if (ready && sock?.isClosed == false) return true
        synchronized(lock) {
            if (ready && sock?.isClosed == false) return true
            drop()
            return try {
                open(ctx, allowPrompt)
            } catch (e: Exception) {
                drop()
                false
            }
        }
    }

    private fun open(ctx: Context, allowPrompt: Boolean): Boolean {
        val (key, pub) = keys(ctx)
        val s = Socket()
        s.connect(InetSocketAddress("127.0.0.1", PORT), 3000)
        s.tcpNoDelay = true
        sock = s
        out = s.getOutputStream()
        connected.drainPermits(); opened.drainPermits(); canWrite.drainPermits()
        tokenAnswered = false
        status = "connecting"
        Thread({ read(s, key, pub, allowPrompt) }, "adb-link").apply { isDaemon = true }.start()
        write(CNXN, VERSION, MAX_DATA, "host::\u0000".toByteArray())
        val wait = if (allowPrompt) 90L else 4L
        if (!connected.tryAcquire(wait, TimeUnit.SECONDS)) return false
        val cmd = "shell:CLASSPATH=${ctx.applicationInfo.sourceDir} app_process / ${Injector::class.java.name}\u0000"
        write(OPEN, LOCAL_ID, 0, cmd.toByteArray())
        if (!opened.tryAcquire(4, TimeUnit.SECONDS)) return false
        // Injector says "ready" once it can press keys (about two seconds: it starts a small Java runtime).
        val until = System.currentTimeMillis() + 6000
        while (!ready && System.currentTimeMillis() < until && !s.isClosed) Thread.sleep(25)
        if (ready) status = "on"
        return ready
    }

    private fun read(s: Socket, key: PrivateKey, pub: ByteArray, allowPrompt: Boolean) {
        try {
            val input = DataInputStream(s.getInputStream())
            val head = ByteArray(24)
            while (!s.isClosed) {
                input.readFully(head)
                val b = ByteBuffer.wrap(head).order(ByteOrder.LITTLE_ENDIAN)
                val cmd = b.int; val arg0 = b.int; val arg1 = b.int; val len = b.int
                if (len < 0 || len > 1024 * 1024) throw IllegalStateException("bad length")
                val data = ByteArray(len)
                input.readFully(data)
                when (cmd) {
                    AUTH -> if (arg0 == 1) { // a token to sign
                        if (!tokenAnswered) {
                            tokenAnswered = true
                            write(AUTH, 2, 0, sign(key, data))
                        } else if (allowPrompt) {
                            status = "waiting" // the TV now shows "Allow USB debugging?"
                            write(AUTH, 3, 0, pub)
                        } else {
                            throw IllegalStateException("not allowed")
                        }
                    }
                    CNXN -> connected.release()
                    OKAY -> if (arg1 == LOCAL_ID) {
                        // The first OKAY opens the stream; every OKAY lets us write the next line.
                        if (remoteId == 0) {
                            remoteId = arg0
                            opened.release()
                        }
                        canWrite.release()
                    }
                    WRTE -> {
                        if (String(data).contains("ready")) {
                            ready = true
                        }
                        write(OKAY, LOCAL_ID, arg0, ByteArray(0))
                    }
                    CLSE -> throw IllegalStateException("closed")
                }
            }
        } catch (e: Exception) {
            // Dropped: the next press connects again.
        } finally {
            if (sock === s) drop()
        }
    }

    private fun drop() {
        ready = false
        remoteId = 0
        try { sock?.close() } catch (e: Exception) {}
        sock = null
        out = null
        if (status != "waiting") status = "off"
    }

    private fun write(cmd: Int, arg0: Int, arg1: Int, data: ByteArray) {
        val o = out ?: throw IllegalStateException("no link")
        var sum = 0
        for (x in data) sum += x.toInt() and 0xFF
        val head = ByteBuffer.allocate(24).order(ByteOrder.LITTLE_ENDIAN)
            .putInt(cmd).putInt(arg0).putInt(arg1).putInt(data.size).putInt(sum).putInt(cmd.inv())
        synchronized(o) {
            o.write(head.array())
            o.write(data)
            o.flush()
        }
    }

    // ---- Key -------------------------------------------------------------------------------------

    /** The app's own adb key, made once in private storage (never backed up). */
    private fun keys(ctx: Context): Pair<PrivateKey, ByteArray> {
        val priv = File(ctx.noBackupFilesDir, "adbkey")
        val pubFile = File(ctx.noBackupFilesDir, "adbkey.x509")
        if (!priv.exists() || !pubFile.exists()) {
            val pair = KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }.generateKeyPair()
            priv.writeBytes(pair.private.encoded)
            pubFile.writeBytes(pair.public.encoded)
        }
        val kf = KeyFactory.getInstance("RSA")
        val key = kf.generatePrivate(PKCS8EncodedKeySpec(priv.readBytes()))
        val pub = kf.generatePublic(X509EncodedKeySpec(pubFile.readBytes())) as RSAPublicKey
        return key to (androidPublicKey(pub) + " Priberry TV OS remote\u0000").toByteArray()
    }

    private val SHA1_PREFIX = byteArrayOf(
        0x30, 0x21, 0x30, 0x09, 0x06, 0x05, 0x2b, 0x0e, 0x03, 0x02, 0x1a, 0x05, 0x00, 0x04, 0x14,
    )

    /** adb signs the 20-byte token as if it were a SHA-1 digest. */
    private fun sign(key: PrivateKey, token: ByteArray): ByteArray =
        Cipher.getInstance("RSA/ECB/PKCS1Padding").apply { init(Cipher.ENCRYPT_MODE, key) }.doFinal(SHA1_PREFIX + token)

    /** The public key in adb's own format: modulus words, n0inv and R^2 mod n, little-endian, base64. */
    private fun androidPublicKey(pub: RSAPublicKey): String {
        val words = 64
        val n = pub.modulus
        val r32 = BigInteger.ONE.shiftLeft(32)
        val n0inv = n.mod(r32).modInverse(r32).negate().mod(r32).toInt()
        val rr = BigInteger.ONE.shiftLeft(words * 32 * 2).mod(n)
        val b = ByteBuffer.allocate(4 + 4 + words * 4 * 2 + 4).order(ByteOrder.LITTLE_ENDIAN)
        b.putInt(words).putInt(n0inv)
        for (i in 0 until words) b.putInt(n.shiftRight(i * 32).mod(r32).toInt())
        for (i in 0 until words) b.putInt(rr.shiftRight(i * 32).mod(r32).toInt())
        b.putInt(pub.publicExponent.toInt())
        return Base64.encodeToString(b.array(), Base64.NO_WRAP)
    }
}
