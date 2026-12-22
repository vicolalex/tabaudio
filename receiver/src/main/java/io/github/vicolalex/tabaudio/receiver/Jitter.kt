package io.github.vicolalex.tabaudio.receiver

/**
 * Buffer de compensare pentru pachetele audio UDP (5 ms fiecare), ordonate dupa numarul de
 * secventa. Pachetele intarziate (sosite dupa ce le-a venit randul) sunt aruncate.
 */
class Jitter {
    private val map = HashMap<Int, ByteArray>()
    private var session = Int.MIN_VALUE
    private var next = -1          // urmatorul pachet de redat
    private var maxSeq = -1

    @Volatile var bytes = 0L
    var received = 0L; var lost = 0L; var late = 0L; var skipped = 0L
    @Volatile var underruns = 0L

    var recovered = 0L

    /** primary=false: copie redundanta a unui pachet anterior (Opus). */
    @Synchronized fun put(sess: Int, seq: Int, data: ByteArray, primary: Boolean = true) {
        if (sess != session) { reset(); session = sess }
        if (primary) bytes += data.size
        if (next >= 0 && seq < next) { if (primary) late++; return }
        if (!primary) {
            // înainte să pornească redarea (sau după un reset) copiile sunt cadre vechi: le ignorăm,
            // altfel redarea ar începe cu ~0,5 s în urmă și le-am număra greșit ca „refăcute”
            if (next < 0 || map.containsKey(seq) || seq > maxSeq) return
            recovered++                    // pachetul original se pierduse: il refacem din copie
        }
        map[seq] = data
        if (seq > maxSeq) maxSeq = seq
        if (primary) received++
    }

    /** Cate pachete (inclusiv golurile) sunt intre urmatorul de redat si cel mai nou primit. */
    @Synchronized fun buffered(): Int {
        if (map.isEmpty()) return 0
        if (next < 0) return map.size
        return (maxSeq - next + 1).coerceAtLeast(0)
    }

    @Synchronized fun take(): ByteArray? {
        if (next < 0) { if (map.isEmpty()) return null; next = map.keys.min() }
        val d = map.remove(next)
        next++
        if (d == null) lost++
        return d
    }

    /** Sare peste n pachete (corectie de intarziere). */
    @Synchronized fun skipTo(n: Int) {
        if (next < 0) { if (map.isEmpty()) return; next = map.keys.min() }
        repeat(n) { map.remove(next); next++; skipped++ }
    }

    @Synchronized fun reset() {
        map.clear(); next = -1; maxSeq = -1
    }

    fun stats() = "pierdute $lost, refăcute din redundanță $recovered, întârziate $late, goluri $underruns, sărite $skipped"
}
