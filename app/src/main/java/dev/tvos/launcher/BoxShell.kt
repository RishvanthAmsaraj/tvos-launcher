package dev.tvos.launcher

import android.annotation.TargetApi
import android.content.Context
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import android.util.Log
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.Closeable
import java.io.DataInputStream
import java.io.IOException
import java.io.OutputStream
import java.math.BigInteger
import java.net.InetSocketAddress
import java.net.Socket
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.PrivateKey
import java.security.Signature
import java.security.interfaces.RSAPublicKey
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

/**
 * A shell on this box through its own debugging service (adb, on 127.0.0.1:5555 while network debugging is on), for
 * the two things Android lets no app do: stop another app completely, and restart the box. TV OS signs in with its own
 * key, made in the Android keystore and never leaving it. The first time, the TV asks whether to allow it (Android's
 * own "Allow debugging?" prompt: tick Always allow). TV OS only ever runs `am force-stop <app>` and a restart with it.
 */
object BoxShell {
    private const val TAG = "TvOs"
    private const val APPROVED = "shell_approved"
    private const val REFRESHED = "shell_refreshed"
    /** Android drops a debugging permission unused for 7 days: TV OS signs in at most once a day to keep it. */
    private const val REFRESH_MS = 20 * 60 * 60 * 1000L

    internal val worker: ExecutorService = Executors.newSingleThreadExecutor { r -> Thread(r, "tvos-shell") }
    internal val main = Handler(Looper.getMainLooper())

    /** Whether the TV has allowed TV OS in before. */
    fun approved(c: Context) = prefs(c).getBoolean(APPROVED, false)

    /**
     * Sign in; [done] gets the line on the main thread, or null (network debugging off, or not allowed). If the TV
     * has to ask, [onAsk] runs first (main thread) so Home can say what the prompt is for.
     */
    fun connect(c: Context, onAsk: () -> Unit, done: (Link?) -> Unit) = open(c.applicationContext, true, onAsk, done)

    /**
     * For checking over adb (`am start -n dev.tvos.launcher/.MainActivity --ez shellcheck true`): signs in without
     * ever prompting, and logs what the box said plus TV OS's public key, one token and its signature, so the key's
     * encoding and the signing can be verified off the box.
     */
    fun check(c: Context) {
        worker.execute {
            try {
                val key = ShellKey.get() ?: run { Log.i(TAG, "shell check: no keystore"); return@execute }
                Log.i(TAG, "shell check: key ${String(key.adbPublicKey()).trimEnd('\u0000')}")
                Conn(key).use { cn ->
                    val r = cn.signIn(false, {}) { token, sig -> Log.i(TAG, "shell check: token ${hex(token)} signature ${hex(sig)}") }
                    Log.i(TAG, "shell check: " + when (r) { Conn.IN -> "signed in"; Conn.NOT_ALLOWED -> "the box answered; TV OS not allowed yet"; else -> "failed" })
                }
            } catch (e: Exception) {
                Log.i(TAG, "shell check: ${e.javaClass.simpleName}: ${e.message}")
            }
        }
    }

    private fun hex(b: ByteArray) = b.joinToString("") { "%02x".format(it) }

    /** Keeps the permission from lapsing (see [REFRESH_MS]). Never prompts: if it has lapsed, the next restart asks. */
    fun refresh(c: Context) {
        val app = c.applicationContext
        if (!approved(app) || System.currentTimeMillis() - prefs(app).getLong(REFRESHED, 0L) < REFRESH_MS) return
        open(app, false, {}) { it?.close() }
    }

    private fun open(app: Context, mayAsk: Boolean, onAsk: () -> Unit, done: (Link?) -> Unit) {
        worker.execute {
            var conn: Conn? = null
            val link = try {
                val key = ShellKey.get() ?: throw IOException("no keystore on this Android")
                val cn = Conn(key)
                conn = cn
                when (cn.signIn(mayAsk, onAsk = { main.post(onAsk) })) {
                    Conn.IN -> {
                        prefs(app).edit().putBoolean(APPROVED, true).putLong(REFRESHED, System.currentTimeMillis()).apply()
                        Link(cn)
                    }
                    Conn.NOT_ALLOWED -> {
                        prefs(app).edit().putBoolean(APPROVED, false).apply()
                        null
                    }
                    else -> null
                }
            } catch (e: Exception) {
                Log.i(TAG, "box shell: ${e.javaClass.simpleName}: ${e.message}")
                null
            }
            if (link == null) conn?.close()
            main.post { done(link) }
        }
    }

    private fun prefs(c: Context) = c.getSharedPreferences("prefs", Context.MODE_PRIVATE)

    /** A signed-in line to the box's shell: use it once ([run]) or let it go ([close]). */
    class Link internal constructor(private val conn: Conn) {
        /** Runs one adb service ("shell:...", "reboot:") and hangs up; [done] (main thread) gets whether it ran. */
        fun run(service: String, done: (Boolean) -> Unit) {
            worker.execute {
                val ok = try {
                    conn.service(service)
                } catch (e: Exception) {
                    Log.i(TAG, "box shell: ${e.javaClass.simpleName}: ${e.message}")
                    false
                } finally {
                    conn.close()
                }
                main.post { done(ok) }
            }
        }

        fun close() = worker.execute { conn.close() }
    }
}

/** The adb wire protocol, just enough of it: sign in, open one service, read it to the end. */
internal class Conn(private val key: ShellKey) : Closeable {
    private val sock = Socket()
    private val input: DataInputStream
    private val output: OutputStream

    init {
        sock.connect(InetSocketAddress("127.0.0.1", PORT), 1500)
        sock.soTimeout = READ_MS
        sock.tcpNoDelay = true
        input = DataInputStream(BufferedInputStream(sock.getInputStream()))
        output = BufferedOutputStream(sock.getOutputStream())
    }

    /** [IN], [NOT_ALLOWED] (this key isn't trusted and asking wasn't allowed or was turned down) or [FAILED]. */
    fun signIn(mayAsk: Boolean, onAsk: () -> Unit, onSigned: ((ByteArray, ByteArray) -> Unit)? = null): Int {
        send(A_CNXN, A_VERSION, MAX_DATA, "host::\u0000".toByteArray())
        var signed = false
        var asked = false
        while (true) {
            val m = read()
            when (m.cmd) {
                A_CNXN -> return IN
                A_AUTH -> {
                    if (m.a0 != AUTH_TOKEN) return FAILED
                    when {
                        !signed -> {
                            signed = true
                            val sig = key.sign(m.data)
                            onSigned?.invoke(m.data, sig)
                            send(A_AUTH, AUTH_SIGNATURE, 0, sig)
                        }
                        !mayAsk || asked -> return NOT_ALLOWED
                        else -> {
                            // a key the box doesn't know yet: it shows its prompt and waits for an answer
                            asked = true
                            onAsk()
                            sock.soTimeout = ASK_MS
                            send(A_AUTH, AUTH_RSAPUBLICKEY, 0, key.adbPublicKey())
                        }
                    }
                }
                else -> return FAILED // TLS asked for (wireless debugging's port), or something unexpected
            }
        }
    }

    fun service(name: String): Boolean {
        sock.soTimeout = SERVICE_MS
        send(A_OPEN, LOCAL_ID, 0, "$name\u0000".toByteArray())
        var opened = false
        val said = StringBuilder()
        try {
            while (true) {
                val m = read()
                when (m.cmd) {
                    A_OKAY -> opened = true
                    A_WRTE -> {
                        said.append(String(m.data))
                        send(A_OKAY, LOCAL_ID, m.a0)
                    }
                    A_CLSE -> {
                        if (opened) send(A_CLSE, LOCAL_ID, m.a0)
                        break
                    }
                }
            }
        } catch (e: IOException) {
            // a restart drops the line as it goes
            if (!opened) throw e
        }
        if (said.isNotBlank()) Log.i("TvOs", "box shell: ${said.trim().take(160)}")
        return opened
    }

    private class Msg(val cmd: Int, val a0: Int, val a1: Int, val data: ByteArray)

    private fun send(cmd: Int, a0: Int, a1: Int, data: ByteArray = ByteArray(0)) {
        val b = ByteBuffer.allocate(24 + data.size).order(ByteOrder.LITTLE_ENDIAN)
        b.putInt(cmd).putInt(a0).putInt(a1).putInt(data.size).putInt(data.sumOf { it.toInt() and 0xFF }).putInt(cmd.inv())
        b.put(data)
        output.write(b.array())
        output.flush()
    }

    private fun read(): Msg {
        val h = ByteArray(24)
        input.readFully(h)
        val b = ByteBuffer.wrap(h).order(ByteOrder.LITTLE_ENDIAN)
        val cmd = b.int
        val a0 = b.int
        val a1 = b.int
        val len = b.int
        b.int // checksum: not needed over TCP
        if (b.int != cmd.inv() || len < 0 || len > MAX_DATA) throw IOException("not an adb packet")
        val data = ByteArray(len)
        input.readFully(data)
        return Msg(cmd, a0, a1, data)
    }

    override fun close() {
        try { sock.close() } catch (e: IOException) { }
    }

    companion object {
        const val IN = 0
        const val NOT_ALLOWED = 1
        const val FAILED = 2

        private const val PORT = 5555
        private const val READ_MS = 4000
        private const val ASK_MS = 60_000
        private const val SERVICE_MS = 15_000
        private const val LOCAL_ID = 1

        private const val A_CNXN = 0x4e584e43
        private const val A_AUTH = 0x48545541
        private const val A_OPEN = 0x4e45504f
        private const val A_OKAY = 0x59414b4f
        private const val A_CLSE = 0x45534c43
        private const val A_WRTE = 0x45545257
        private const val A_VERSION = 0x01000001
        private const val MAX_DATA = 256 * 1024
        private const val AUTH_TOKEN = 1
        private const val AUTH_SIGNATURE = 2
        private const val AUTH_RSAPUBLICKEY = 3
    }
}

/** TV OS's adb key: RSA 2048, generated inside the Android keystore (the private half can't be read out of it). */
internal class ShellKey private constructor(private val priv: PrivateKey, private val pub: RSAPublicKey) {
    /** adb's sign-in: the box's 20-byte token signed as if it were a SHA-1 digest (PKCS#1 v1.5). */
    fun sign(token: ByteArray): ByteArray = Signature.getInstance("NONEwithRSA").run {
        initSign(priv)
        update(SHA1_DIGEST_INFO)
        update(token)
        sign()
    }

    /** The public key as adb writes it: Android's RSA key struct (little-endian), base64, a name, a NUL. */
    fun adbPublicKey(): ByteArray {
        val n = pub.modulus
        val r32 = BigInteger.ONE.shiftLeft(32)
        val n0inv = r32.subtract(n.mod(r32).modInverse(r32)).toLong().toInt()
        val rr = BigInteger.ONE.shiftLeft(4096).mod(n)
        val b = ByteBuffer.allocate(4 + 4 + 256 + 256 + 4).order(ByteOrder.LITTLE_ENDIAN)
        b.putInt(64).putInt(n0inv).put(littleEndian(n)).put(littleEndian(rr)).putInt(pub.publicExponent.toInt())
        val name = "tvos@" + Build.MODEL.replace(' ', '_')
        return (Base64.encodeToString(b.array(), Base64.NO_WRAP) + " " + name + "\u0000").toByteArray()
    }

    private fun littleEndian(x: BigInteger): ByteArray {
        val be = x.toByteArray()
        return ByteArray(256) { i -> be.getOrElse(be.size - 1 - i) { 0 } }
    }

    companion object {
        private const val ALIAS = "tvos-shell"
        private val SHA1_DIGEST_INFO = byteArrayOf(0x30, 0x21, 0x30, 0x09, 0x06, 0x05, 0x2b, 0x0e, 0x03, 0x02, 0x1a, 0x05, 0x00, 0x04, 0x14)

        fun get(): ShellKey? = if (Build.VERSION.SDK_INT >= 23) make() else null

        @TargetApi(23)
        private fun make(): ShellKey {
            val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
            if (!ks.containsAlias(ALIAS)) {
                KeyPairGenerator.getInstance(KeyProperties.KEY_ALGORITHM_RSA, "AndroidKeyStore").apply {
                    initialize(
                        KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_SIGN)
                            .setKeySize(2048)
                            .setDigests(KeyProperties.DIGEST_NONE)
                            .setSignaturePaddings(KeyProperties.SIGNATURE_PADDING_RSA_PKCS1)
                            .build(),
                    )
                }.generateKeyPair()
            }
            return ShellKey(ks.getKey(ALIAS, null) as PrivateKey, ks.getCertificate(ALIAS).publicKey as RSAPublicKey)
        }
    }
}
