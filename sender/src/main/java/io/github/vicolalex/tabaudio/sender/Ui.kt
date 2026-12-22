package io.github.vicolalex.tabaudio.sender

import android.app.Activity
import android.content.Context
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Switch
import android.widget.TextView

/** Mic set de componente pentru interfață (carduri, rânduri, comutatoare), fără biblioteci externe. */
class Ui(private val a: Activity, accentHex: String) {
    val night = (a.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES
    val accent = Color.parseColor(accentHex)
    val bg = if (night) 0xFF121417.toInt() else 0xFFF2F4F7.toInt()
    val card = if (night) 0xFF1E2126.toInt() else Color.WHITE
    val text = if (night) 0xFFE8EAED.toInt() else 0xFF1B1F24.toInt()
    val sub = if (night) 0xFF9AA0A6.toInt() else 0xFF5F6670.toInt()
    val line = if (night) 0xFF2C3036.toInt() else 0xFFE6E8EC.toInt()
    val ok = 0xFF2E9E5B.toInt()
    val warn = 0xFFE0A100.toInt()
    val err = 0xFFD93C3C.toInt()
    val idle = 0xFF9AA0A6.toInt()

    fun dp(v: Int) = (v * a.resources.displayMetrics.density).toInt()

    private fun round(color: Int, r: Int, stroke: Int? = null) = GradientDrawable().apply {
        setColor(color); cornerRadius = dp(r).toFloat()
        if (stroke != null) setStroke(dp(1), stroke)
    }

    /** Ecran lat (tableta în landscape): telefonul în stânga, setările în dreapta. */
    fun wide(): Boolean = a.resources.configuration.screenWidthDp >= 900

    /** Două panouri: [left] (ex. pagina Phone) și coloana de setări în dreapta, cu derulare proprie. */
    fun splitPage(left: View, title: String, subtitle: String): LinearLayout {
        a.actionBar?.hide()
        a.window.statusBarColor = bg
        a.window.navigationBarColor = bg
        if (!night) a.window.decorView.systemUiVisibility =
            View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR or View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR
        val col = LinearLayout(a).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(20), dp(20), dp(24))
        }
        col.addView(TextView(a).apply {
            this.text = title; textSize = 26f; setTypeface(typeface, Typeface.BOLD); setTextColor(this@Ui.text)
        })
        col.addView(TextView(a).apply {
            this.text = subtitle; textSize = 14f; setTextColor(sub); setPadding(0, dp(2), 0, dp(12))
        })
        val root = LinearLayout(a).apply {
            orientation = LinearLayout.HORIZONTAL; setBackgroundColor(bg)
            addView(left, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f))
            addView(View(a).apply { setBackgroundColor(line) }, LinearLayout.LayoutParams(dp(1), ViewGroup.LayoutParams.MATCH_PARENT).apply {
                topMargin = dp(20); bottomMargin = dp(20)
            })
            addView(ScrollView(a).apply { isFillViewport = true; addView(col) },
                LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f))
            insets(this)
        }
        a.setContentView(root)
        return col
    }

    /** Pagina: titlu, subtitlu și coloana în care se adaugă cardurile. */
    fun page(title: String, subtitle: String): LinearLayout {
        a.actionBar?.hide()
        a.window.statusBarColor = bg
        a.window.navigationBarColor = bg
        if (!night) a.window.decorView.systemUiVisibility =
            View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR or View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR
        val col = LinearLayout(a).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(20), dp(16), dp(24))
        }
        col.addView(TextView(a).apply {
            this.text = title; textSize = 26f; setTypeface(typeface, Typeface.BOLD); setTextColor(this@Ui.text)
        })
        col.addView(TextView(a).apply {
            this.text = subtitle; textSize = 14f; setTextColor(sub); setPadding(0, dp(2), 0, dp(12))
        })
        // pe ecrane late (tabletă) conținutul rămâne o coloană centrată de max. 760 dp, ușor de citit
        val maxW = dp(760)
        val wrap = android.widget.FrameLayout(a).apply {
            addView(col, android.widget.FrameLayout.LayoutParams(
                minOf(maxW, a.resources.displayMetrics.widthPixels), ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER_HORIZONTAL))
        }
        a.setContentView(ScrollView(a).apply { setBackgroundColor(bg); isFillViewport = true; addView(wrap); insets(this) })
        return col
    }

    /** Android 15 desenează aplicația sub barele sistemului: adăugăm spațiu cât ocupă ele (și tastatura). */
    fun insets(v: View) {
        v.setOnApplyWindowInsetsListener { view, ins ->
            if (android.os.Build.VERSION.SDK_INT >= 30) {
                val b = ins.getInsets(android.view.WindowInsets.Type.systemBars() or android.view.WindowInsets.Type.ime())
                view.setPadding(b.left, b.top, b.right, b.bottom)
            } else {
                @Suppress("DEPRECATION")
                view.setPadding(ins.systemWindowInsetLeft, ins.systemWindowInsetTop, ins.systemWindowInsetRight, ins.systemWindowInsetBottom)
            }
            ins
        }
        v.requestApplyInsets()
    }

    /** Card cu titlu opțional; întoarce containerul pentru rânduri. */
    fun card(parent: LinearLayout, title: String? = null): LinearLayout {
        if (title != null) parent.addView(TextView(a).apply {
            this.text = title.uppercase(); textSize = 12f; letterSpacing = 0.08f
            setTypeface(typeface, Typeface.BOLD); setTextColor(sub)
            setPadding(dp(4), dp(14), 0, dp(6))
        })
        val c = LinearLayout(a).apply {
            orientation = LinearLayout.VERTICAL
            background = round(card, 16, if (night) null else line)
            setPadding(dp(16), dp(6), dp(16), dp(6))
            elevation = if (night) 0f else dp(1).toFloat()
        }
        parent.addView(c, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            if (title == null) topMargin = dp(12)
        })
        return c
    }

    private fun divider(c: LinearLayout) {
        if (c.childCount == 0) return
        c.addView(View(a).apply { setBackgroundColor(line) },
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(1)))
    }

    private fun texts(title: String, subtitle: String?): LinearLayout = LinearLayout(a).apply {
        orientation = LinearLayout.VERTICAL
        addView(TextView(a).apply { this.text = title; textSize = 16f; setTextColor(this@Ui.text) })
        if (subtitle != null) addView(TextView(a).apply {
            this.text = subtitle; textSize = 13f; setTextColor(sub); setPadding(0, dp(2), 0, 0)
        })
    }

    /** Rând cu comutator. */
    fun switchRow(c: LinearLayout, title: String, subtitle: String?, checked: Boolean, onChange: (Boolean) -> Unit): Switch {
        divider(c)
        val sw = Switch(a).apply {
            isChecked = checked
            val states = arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf())
            thumbTintList = ColorStateList(states, intArrayOf(accent, if (night) 0xFFBDC1C6.toInt() else Color.WHITE))
            trackTintList = ColorStateList(states, intArrayOf(accent and 0x00FFFFFF or 0x80000000.toInt(), if (night) 0xFF5F6368.toInt() else 0xFFC4C8CE.toInt()))
            setOnCheckedChangeListener { _, v -> onChange(v) }
        }
        val row = LinearLayout(a).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(12), 0, dp(12))
            addView(texts(title, subtitle), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            addView(sw)
            setOnClickListener { sw.toggle() }
        }
        c.addView(row)
        return sw
    }

    /** Rând apăsabil cu valoare în dreapta și săgeată. Întoarce TextView-ul valorii, ca să-l actualizăm. */
    fun navRow(c: LinearLayout, title: String, subtitle: String?, onClick: () -> Unit): TextView {
        divider(c)
        val value = TextView(a).apply { textSize = 14f; setTextColor(sub); gravity = Gravity.END; maxLines = 2 }
        val row = LinearLayout(a).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(12), 0, dp(12))
            background = RippleDrawable(ColorStateList.valueOf(line), null, null)
            addView(texts(title, subtitle), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            addView(value, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { marginStart = dp(8) })
            addView(TextView(a).apply { this.text = "›"; textSize = 22f; setTextColor(sub); setPadding(dp(8), 0, 0, dp(2)) })
            setOnClickListener { onClick() }
        }
        c.addView(row)
        return value
    }

    /** Câmp de text cu etichetă. */
    fun field(c: LinearLayout, label: String, value: String, hint: String? = null, number: Boolean = false,
              visiblePassword: Boolean = false, onChange: ((String) -> Unit)? = null): EditText {
        divider(c)
        val box = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL; setPadding(0, dp(10), 0, dp(10)) }
        box.addView(TextView(a).apply { this.text = label; textSize = 13f; setTextColor(sub) })
        val e = EditText(a).apply {
            setText(value); this.hint = hint; isSingleLine = true; textSize = 16f
            setTextColor(this@Ui.text); setHintTextColor(sub)
            inputType = when {
                number -> InputType.TYPE_CLASS_NUMBER
                visiblePassword -> InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD
                else -> InputType.TYPE_CLASS_TEXT
            }
            background = round(if (night) 0xFF2A2E34.toInt() else 0xFFF4F5F7.toInt(), 10)
            setPadding(dp(12), dp(10), dp(12), dp(10))
            if (onChange != null) addTextChangedListener(object : android.text.TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, st: Int, b: Int, cnt: Int) {}
                override fun onTextChanged(s: CharSequence?, st: Int, b: Int, cnt: Int) {}
                override fun afterTextChanged(s: android.text.Editable?) { onChange(s?.toString().orEmpty()) }
            })
        }
        box.addView(e, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(6) })
        c.addView(box)
        return e
    }

    fun note(c: LinearLayout, t: String, color: Int = sub): TextView = TextView(a).apply {
        this.text = t; textSize = 13f; setTextColor(color); setPadding(0, dp(4), 0, dp(8))
        c.addView(this)
    }

    /** Buton plin (principal) sau contur (secundar). */
    fun button(parent: LinearLayout, label: String, primary: Boolean, onClick: () -> Unit): Button = Button(a).apply {
        this.text = label; isAllCaps = false; textSize = 15f; stateListAnimator = null
        setTypeface(typeface, Typeface.BOLD)
        setTextColor(if (primary) Color.WHITE else accent)
        background = RippleDrawable(ColorStateList.valueOf(0x33FFFFFF),
            round(if (primary) accent else card, 14, if (primary) null else accent), null)
        setOnClickListener { onClick() }
        parent.addView(this, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(50)).apply { topMargin = dp(10) })
    }

    fun setPrimary(b: Button, primary: Boolean, color: Int = accent) {
        b.setTextColor(if (primary) Color.WHITE else color)
        b.background = RippleDrawable(ColorStateList.valueOf(0x33FFFFFF),
            round(if (primary) color else card, 14, if (primary) null else color), null)
    }

    /** Cardul de stare: bulină colorată + titlu + detalii. */
    inner class Status(parent: LinearLayout) {
        private val dot = View(a)
        val title = TextView(a).apply { textSize = 18f; setTypeface(typeface, Typeface.BOLD); setTextColor(this@Ui.text) }
        val detail = TextView(a).apply { textSize = 14f; setTextColor(sub); setPadding(0, dp(4), 0, 0) }
        init {
            val c = card(parent)
            c.setPadding(dp(16), dp(16), dp(16), dp(16))
            val row = LinearLayout(a).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
            row.addView(dot, LinearLayout.LayoutParams(dp(14), dp(14)).apply { marginEnd = dp(12) })
            row.addView(title, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            c.addView(row)
            c.addView(detail)
        }
        fun set(level: Int, t: String, d: String) {
            dot.background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(level) }
            title.text = t; detail.text = d; detail.visibility = if (d.isEmpty()) View.GONE else View.VISIBLE
        }
    }

    /** Culoarea stării după text (verde = merge, galben = așteaptă, roșu = eroare, gri = oprit). */
    fun levelOf(status: String): Int {
        val s = status.lowercase()
        return when {
            s.startsWith("stopped") || s == "-" -> idle
            listOf("error", "rejected", "denied", "cannot", "stuck", "lost", "stalled", "unavailable", "missing").any { s.contains(it) } -> err
            listOf("streaming", "playing").any { s.contains(it) } && !s.startsWith("paused") -> ok
            else -> warn
        }
    }

    /** Secțiune pliabilă cu text monospațiat (diagnostic). */
    fun diagnostics(parent: LinearLayout): TextView {
        val c = card(parent)
        val body = TextView(a).apply {
            textSize = 12f; typeface = Typeface.MONOSPACE; setTextColor(sub); setTextIsSelectable(true)
            setPadding(0, 0, 0, dp(10)); visibility = View.GONE
        }
        lateinit var head: TextView
        head = TextView(a).apply {
            this.text = "Diagnostics  ▸"; textSize = 15f; setTextColor(this@Ui.text)
            setPadding(0, dp(12), 0, dp(12))
            setOnClickListener {
                val open = body.visibility != View.VISIBLE
                body.visibility = if (open) View.VISIBLE else View.GONE
                head.text = if (open) "Diagnostics  ▾" else "Diagnostics  ▸"
            }
        }
        c.addView(head); c.addView(body)
        return body
    }
}
