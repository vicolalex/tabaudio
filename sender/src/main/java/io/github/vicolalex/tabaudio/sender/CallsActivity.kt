package io.github.vicolalex.tabaudio.sender

import android.app.Activity
import android.app.AlertDialog
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.provider.CallLog
import android.text.format.DateUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.BaseAdapter
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.TextView
import android.widget.Toast

/** Pagina de apeluri ca ecran separat (iconița „TA Phone” și ecranele înguste). */
class CallsActivity : Activity() {
    private lateinit var panel: PhonePanel

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val ui = Ui(this, "#1565C0")
        actionBar?.hide()
        window.statusBarColor = ui.bg; window.navigationBarColor = ui.bg
        panel = PhonePanel(this, ui)
        setContentView(LinearLayout(this).apply {
            setBackgroundColor(ui.bg); gravity = Gravity.CENTER_HORIZONTAL
            addView(panel.view, LinearLayout.LayoutParams(minOf(ui.dp(900), resources.displayMetrics.widthPixels), ViewGroup.LayoutParams.MATCH_PARENT))
            ui.insets(this)
        })
    }

    override fun onResume() { super.onResume(); panel.onResume() }
    override fun onPause() { super.onPause(); panel.onPause() }
}

/** Istoricul și agenda telefonului, cu căutare; apăsarea sună de pe telefon. Folosit și în Tx (panoul stâng). */
class PhonePanel(private val act: Activity, private val ui: Ui) {
    val view: View
    private lateinit var list: ListView
    private lateinit var search: EditText
    private lateinit var info: TextView
    private lateinit var tabRecent: Button
    private lateinit var tabContacts: Button
    private var showContacts = false
    private var rows: List<Row> = emptyList()

    private sealed class Row {
        data class C(val c: PhoneBook.Call) : Row()
        data class P(val p: PhoneBook.Contact) : Row()
    }

    private val onData: () -> Unit = { render() }

    init {
        val root = LinearLayout(act).apply {
            orientation = LinearLayout.VERTICAL; setBackgroundColor(ui.bg)
            setPadding(ui.dp(16), ui.dp(20), ui.dp(16), 0)
        }
        // antet: titlu + reîmprospătare
        val head = LinearLayout(act).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        head.addView(TextView(act).apply {
            text = "Phone"; textSize = 26f; setTypeface(typeface, Typeface.BOLD); setTextColor(ui.text)
        }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        head.addView(TextView(act).apply {
            text = "⟳"; textSize = 26f; setTextColor(ui.accent); setPadding(ui.dp(12), 0, ui.dp(4), 0)
            setOnClickListener { refresh(true) }
        })
        root.addView(head)
        info = TextView(act).apply { textSize = 13f; setTextColor(ui.sub); setPadding(0, ui.dp(2), 0, ui.dp(10)) }
        root.addView(info)

        // file: Recente / Agendă
        val tabs = LinearLayout(act).apply { orientation = LinearLayout.HORIZONTAL }
        tabRecent = tab("Recent") { showContacts = false; render() }
        tabContacts = tab("Contacts") { showContacts = true; render() }
        tabs.addView(tabRecent, LinearLayout.LayoutParams(0, ui.dp(44), 1f).apply { marginEnd = ui.dp(6) })
        tabs.addView(tabContacts, LinearLayout.LayoutParams(0, ui.dp(44), 1f).apply { marginStart = ui.dp(6) })
        root.addView(tabs)

        search = EditText(act).apply {
            hint = "Search name or number"; isSingleLine = true; textSize = 16f
            setTextColor(ui.text); setHintTextColor(ui.sub)
            background = GradientDrawable().apply { setColor(ui.card); cornerRadius = ui.dp(12).toFloat(); setStroke(ui.dp(1), ui.line) }
            setPadding(ui.dp(14), ui.dp(12), ui.dp(14), ui.dp(12))
            addTextChangedListener(object : android.text.TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                override fun afterTextChanged(s: android.text.Editable?) { render() }
            })
        }
        root.addView(search, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            topMargin = ui.dp(12); bottomMargin = ui.dp(8)
        })

        list = ListView(act).apply {
            divider = null; dividerHeight = 0; isFastScrollEnabled = true
            adapter = Adapter()
            setOnItemClickListener { _, _, pos, _ -> onTap(rows[pos]) }
        }
        root.addView(list, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        view = root
    }

    fun onResume() {
        PhoneBook.listen(onData)
        refresh(PhoneBook.calls.isEmpty() && PhoneBook.contacts.isEmpty())
        render()
    }

    fun onPause() { PhoneBook.unlisten(onData) }

    private fun tab(label: String, f: () -> Unit) = Button(act).apply {
        text = label; isAllCaps = false; textSize = 15f; stateListAnimator = null
        setOnClickListener { f() }
    }

    private fun styleTab(b: Button, on: Boolean) {
        b.setTextColor(if (on) android.graphics.Color.WHITE else ui.accent)
        b.background = GradientDrawable().apply {
            setColor(if (on) ui.accent else ui.card); cornerRadius = ui.dp(12).toFloat()
            if (!on) setStroke(ui.dp(1), ui.accent)
        }
    }

    private fun refresh(toast: Boolean) {
        val ok = PhoneBook.request()
        if (!ok && toast) Toast.makeText(act, "Phone not connected", Toast.LENGTH_SHORT).show()
    }

    private fun norm(s: String) = java.text.Normalizer.normalize(s.lowercase(), java.text.Normalizer.Form.NFD).replace(Regex("\\p{M}+"), "")

    private fun render() {
        styleTab(tabRecent, !showContacts); styleTab(tabContacts, showContacts)
        val q = norm(search.text.toString().trim())
        val qd = q.filter { it.isDigit() }
        rows = if (showContacts) {
            val all = PhoneBook.contacts
            val f = if (q.isEmpty()) all else all.filter { c ->
                c.search.contains(q) || (qd.length >= 3 && c.numbers.any { it.number.filter { ch -> ch.isDigit() }.contains(qd) }) ||
                    c.search.split(' ').any { it.startsWith(q) }
            }
            // favoriții primii (doar fără căutare)
            (if (q.isEmpty()) f.sortedByDescending { it.starred } else f).map { Row.P(it) }
        } else {
            val all = PhoneBook.calls
            (if (q.isEmpty()) all else all.filter { c ->
                norm(displayName(c)).contains(q) || (qd.length >= 3 && c.number.filter { it.isDigit() }.contains(qd))
            }).map { Row.C(it) }
        }
        val err = if (showContacts) PhoneBook.contactsError else PhoneBook.callsError
        info.text = when {
            !MediaLink.ctrlConnected -> "Phone not connected – the list updates when TabAudio Rx is connected"
            err != null -> "⚠ $err – allow it in TabAudio Rx"
            PhoneBook.lastDial != null -> PhoneBook.lastDial
            showContacts -> "${PhoneBook.contacts.size} contacts – tap to call from the phone"
            else -> "Last ${PhoneBook.calls.size} calls – tap to call back"
        }
        (list.adapter as BaseAdapter).notifyDataSetChanged()
    }

    private fun displayName(c: PhoneBook.Call) = c.name.ifBlank { PhoneBook.nameFor(c.number) ?: c.number.ifBlank { "Unknown" } }

    private fun onTap(r: Row) {
        when (r) {
            is Row.C -> if (r.c.number.isNotBlank()) confirmDial(displayName(r.c), r.c.number)
            is Row.P -> when (r.p.numbers.size) {
                0 -> {}
                1 -> confirmDial(r.p.name, r.p.numbers[0].number)
                else -> AlertDialog.Builder(act).setTitle(r.p.name)
                    .setItems(r.p.numbers.map { "${it.label}: ${it.number}" }.toTypedArray()) { _, i -> dial(r.p.numbers[i].number) }
                    .show()
            }
        }
    }

    private fun confirmDial(name: String, number: String) {
        AlertDialog.Builder(act)
            .setTitle("Call $name?")
            .setMessage(number)
            .setPositiveButton("📞 Call") { _, _ -> dial(number) }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun dial(number: String) {
        if (!PhoneBook.dial(number)) Toast.makeText(act, "Phone not connected", Toast.LENGTH_SHORT).show()
        else Toast.makeText(act, "Calling $number…", Toast.LENGTH_SHORT).show()
    }

    private inner class Adapter : BaseAdapter() {
        override fun getCount() = rows.size
        override fun getItem(p: Int) = rows[p]
        override fun getItemId(p: Int) = p.toLong()

        override fun getView(p: Int, convert: View?, parent: ViewGroup?): View {
            val v = (convert as? LinearLayout) ?: build()
            val avatar = v.getChildAt(0) as TextView
            val texts = v.getChildAt(1) as LinearLayout
            val title = texts.getChildAt(0) as TextView
            val sub = texts.getChildAt(1) as TextView
            val right = v.getChildAt(2) as TextView
            val name: String
            when (val r = rows[p]) {
                is Row.C -> {
                    name = displayName(r.c)
                    title.text = name
                    title.setTextColor(if (r.c.type == CallLog.Calls.MISSED_TYPE || r.c.type == CallLog.Calls.REJECTED_TYPE) ui.err else ui.text)
                    val (icon, what) = when (r.c.type) {
                        CallLog.Calls.INCOMING_TYPE -> "↙" to "Incoming"
                        CallLog.Calls.OUTGOING_TYPE -> "↗" to "Outgoing"
                        CallLog.Calls.MISSED_TYPE -> "✕" to "Missed"
                        CallLog.Calls.REJECTED_TYPE -> "⊘" to "Declined"
                        else -> "•" to "Call"
                    }
                    val dur = if (r.c.dur > 0) " · ${DateUtils.formatElapsedTime(r.c.dur)}" else ""
                    val num = if (name != r.c.number && r.c.number.isNotBlank()) "${r.c.number} · " else ""
                    sub.text = "$icon $what · $num${DateUtils.getRelativeTimeSpanString(r.c.date, System.currentTimeMillis(), DateUtils.MINUTE_IN_MILLIS)}$dur"
                }
                is Row.P -> {
                    name = r.p.name
                    title.text = (if (r.p.starred) "★ " else "") + name
                    title.setTextColor(ui.text)
                    sub.text = r.p.numbers.joinToString("  ·  ") { "${it.label} ${it.number}" }
                }
            }
            avatar.text = initials(name)
            (avatar.background as GradientDrawable).setColor(colorFor(name))
            right.text = "📞"
            return v
        }

        private fun build(): LinearLayout = LinearLayout(act).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            setPadding(ui.dp(4), ui.dp(10), ui.dp(4), ui.dp(10))
            addView(TextView(context).apply {
                gravity = Gravity.CENTER; textSize = 16f; setTextColor(android.graphics.Color.WHITE)
                setTypeface(typeface, Typeface.BOLD)
                background = GradientDrawable().apply { shape = GradientDrawable.OVAL }
            }, LinearLayout.LayoutParams(ui.dp(44), ui.dp(44)).apply { marginEnd = ui.dp(14) })
            addView(LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                addView(TextView(context).apply { textSize = 17f; maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END })
                addView(TextView(context).apply { textSize = 13f; setTextColor(ui.sub); maxLines = 2 })
            }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            addView(TextView(context).apply { textSize = 20f; setPadding(ui.dp(12), 0, ui.dp(8), 0) })
        }
    }

    private fun initials(n: String): String {
        val w = n.trim().split(Regex("\\s+")).filter { it.isNotEmpty() && (it[0].isLetter()) }
        return when {
            w.isEmpty() -> "#"
            w.size == 1 -> w[0].take(1).uppercase()
            else -> (w[0].take(1) + w[1].take(1)).uppercase()
        }
    }

    private fun colorFor(n: String): Int {
        val pal = intArrayOf(0xFF1565C0.toInt(), 0xFF2E7D32.toInt(), 0xFF6A1B9A.toInt(), 0xFFC62828.toInt(),
            0xFFEF6C00.toInt(), 0xFF00838F.toInt(), 0xFF4E342E.toInt(), 0xFFAD1457.toInt())
        return pal[(n.hashCode() and 0x7fffffff) % pal.size]
    }
}
