package io.github.vicolalex.tabaudio.receiver

import java.io.DataInputStream
import java.io.DataOutputStream
import java.net.Socket
import java.security.MessageDigest
import java.security.SecureRandom
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/**
 * Autentificarea tabletei la telefon (comună Tx/Rx): telefonul trimite "TAUT" + 16 octeți
 * aleatori, tableta răspunde cu HMAC-SHA256(parolă, octeții). Parola nu circulă niciodată.
 * Din aceeași provocare derivăm și id-ul sesiunii UDP, ca telefonul să ignore pachete străine.
 */
object Auth {
    private const val MAGIC = "TAUT"

    fun hmac(pass: String, data: ByteArray): ByteArray =
        Mac.getInstance("HmacSHA256").run {
            init(SecretKeySpec(pass.toByteArray(Charsets.UTF_8), "HmacSHA256"))
            doFinal(data)
        }

    /** Id-ul sesiunii UDP pentru provocarea dată. */
    fun udpSession(pass: String, nonce: ByteArray): Int {
        val h = hmac(pass, nonce + "udp".toByteArray())
        return ((h[0].toInt() and 0xff) shl 24) or ((h[1].toInt() and 0xff) shl 16) or
            ((h[2].toInt() and 0xff) shl 8) or (h[3].toInt() and 0xff)
    }

    /** Telefonul (server): întoarce provocarea dacă tableta a dovedit că știe parola, altfel null. */
    fun server(s: Socket, pass: String): ByteArray? = try {
        val old = s.soTimeout
        s.soTimeout = 5000
        val nonce = ByteArray(16).also { SecureRandom().nextBytes(it) }
        val out = DataOutputStream(s.getOutputStream())
        out.writeBytes(MAGIC); out.write(nonce); out.flush()
        val got = ByteArray(32).also { DataInputStream(s.getInputStream()).readFully(it) }
        s.soTimeout = old
        if (MessageDigest.isEqual(got, hmac(pass, nonce))) nonce else null
    } catch (_: Exception) { null }

    /** Tableta (client): răspunde la provocare; întoarce provocarea (pentru id-ul UDP). */
    fun client(s: Socket, pass: String): ByteArray {
        val inp = DataInputStream(s.getInputStream())
        val m = ByteArray(4).also { inp.readFully(it) }
        require(String(m) == MAGIC) { "telefonul are o versiune veche (actualizează Rx)" }
        val nonce = ByteArray(16).also { inp.readFully(it) }
        s.getOutputStream().apply { write(hmac(pass, nonce)); flush() }
        return nonce
    }

    /** Parolă aleatorie, ușor de tastat (fără 0/O, 1/l/I). */
    fun randomPass(): String {
        val a = "abcdefghjkmnpqrstuvwxyz23456789"
        val r = SecureRandom()
        return (1..12).map { a[r.nextInt(a.length)] }.joinToString("").chunked(4).joinToString("-")
    }
}
