package io.github.vicolalex.tabaudio.sender

import android.os.Handler
import android.os.Looper
import org.json.JSONObject

/** Istoricul apelurilor și agenda primite de la telefon (ținute în memorie). */
object PhoneBook {
    data class Num(val number: String, val label: String)
    data class Contact(val name: String, val starred: Boolean, val numbers: List<Num>) {
        val search: String = (name + " " + numbers.joinToString(" ") { it.number }).lowercase()
            .let { java.text.Normalizer.normalize(it, java.text.Normalizer.Form.NFD).replace(Regex("\\p{M}+"), "") }
    }
    data class Call(val name: String, val number: String, val type: Int, val date: Long, val dur: Long)

    @Volatile var calls: List<Call> = emptyList()
    @Volatile var contacts: List<Contact> = emptyList()
    @Volatile var callsError: String? = null
    @Volatile var contactsError: String? = null
    @Volatile var lastDial: String? = null
    private val main = Handler(Looper.getMainLooper())
    private val listeners = mutableSetOf<() -> Unit>()

    fun listen(l: () -> Unit) { listeners += l }
    fun unlisten(l: () -> Unit) { listeners -= l }
    private fun changed() = main.post { listeners.toList().forEach { it() } }

    fun request(): Boolean {
        val a = MediaLink.sendLine("""{"t":"calllog_req"}""")
        val b = MediaLink.sendLine("""{"t":"contacts_req"}""")
        return a && b
    }

    fun dial(number: String): Boolean {
        lastDial = null
        return MediaLink.sendLine(JSONObject().put("t", "dial").put("number", number).toString())
    }

    /** Liniile de la telefon: calllog / contacts / dial_ok */
    fun handle(j: JSONObject) {
        when (j.optString("t")) {
            "calllog" -> {
                callsError = if (j.optBoolean("ok")) null else j.optString("err")
                val a = j.optJSONArray("items")
                calls = if (a == null) emptyList() else (0 until a.length()).map {
                    val o = a.getJSONObject(it)
                    Call(o.optString("name"), o.optString("number"), o.optInt("type"), o.optLong("date"), o.optLong("dur"))
                }
            }
            "contacts" -> {
                contactsError = if (j.optBoolean("ok")) null else j.optString("err")
                val a = j.optJSONArray("items")
                contacts = if (a == null) emptyList() else (0 until a.length()).map {
                    val o = a.getJSONObject(it)
                    val n = o.optJSONArray("numbers")
                    Contact(o.optString("name"), o.optBoolean("starred"),
                        if (n == null) emptyList() else (0 until n.length()).map { k ->
                            Num(n.getJSONObject(k).optString("n"), n.getJSONObject(k).optString("l"))
                        })
                }
            }
            "dial_ok" -> lastDial = if (j.optBoolean("ok")) "Calling ${j.optString("number")} from the phone…"
                else "The phone could not place the call (check the Phone permission in TabAudio Rx)"
        }
        changed()
    }

    /** Numele din agendă pentru un număr (pentru istoric fără nume). */
    fun nameFor(number: String): String? {
        val d = number.filter { it.isDigit() }.takeLast(9)
        if (d.length < 6) return null
        return contacts.firstOrNull { c -> c.numbers.any { it.number.filter { ch -> ch.isDigit() }.endsWith(d) } }?.name
    }
}
