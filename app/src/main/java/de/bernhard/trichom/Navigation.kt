package de.bernhard.trichom

import android.app.Activity
import android.content.Intent
import android.graphics.PorterDuff
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedCallback
import androidx.core.content.ContextCompat

enum class Bereich(val titel: String, val symbol: Int, val ziel: Class<out Activity>) {
    KALENDER("Kalender", R.drawable.ic_tab_kalender, KalenderActivity::class.java),
    MIKROSKOP("Mikroskop", R.drawable.ic_tab_mikroskop, MainActivity::class.java),
    AUSWERTUNG("Auswertung", R.drawable.ic_tab_auswertung, VerlaufActivity::class.java),
    UEBERWACHUNG("Überwachung", R.drawable.ic_tab_ueberwachung, UeberwachungActivity::class.java),
}

/** Untere Leiste wie bei bTUNES: Kalender · Mikroskop · Auswertung */
object Navigation {

    fun gehe(a: Activity, b: Bereich) {
        if (a.javaClass == b.ziel) return
        a.startActivity(Intent(a, b.ziel).addFlags(Intent.FLAG_ACTIVITY_REORDER_TO_FRONT))
        @Suppress("DEPRECATION") a.overridePendingTransition(0, 0)
    }

    private const val PREFS = "navigation"

    /** zuletzt geöffneter Bereich; beim allerersten Start der Kalender */
    fun letzter(a: Activity): Bereich =
        runCatching { Bereich.valueOf(a.getSharedPreferences(PREFS, Activity.MODE_PRIVATE).getString("letzter", null)!!) }
            .getOrDefault(Bereich.KALENDER)

    /** beim App-Start (aus dem Startbildschirm) in den zuletzt geöffneten Bereich springen */
    fun startBereich(a: Activity) {
        val b = letzter(a)
        if (b.ziel != a.javaClass) {
            a.startActivity(Intent(a, b.ziel))
            @Suppress("DEPRECATION") a.overridePendingTransition(0, 0)
        }
    }

    fun leiste(a: Activity, aktiv: Bereich): View {
        // merken, welcher Bereich zuletzt sichtbar war
        (a as? androidx.lifecycle.LifecycleOwner)?.lifecycle?.addObserver(object : androidx.lifecycle.DefaultLifecycleObserver {
            override fun onResume(owner: androidx.lifecycle.LifecycleOwner) {
                a.getSharedPreferences(PREFS, Activity.MODE_PRIVATE).edit().putString("letzter", aktiv.name).apply()
            }
        })
        val d = a.resources.displayMetrics.density
        val akzent = ContextCompat.getColor(a, R.color.akzent)
        val grau = 0xFF7D8A7A.toInt()
        val aussen = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL }
        aussen.addView(View(a).apply { setBackgroundColor(0xFF2A352A.toInt()) }, LinearLayout.LayoutParams(MATCH_PARENT, d.toInt().coerceAtLeast(1)))
        val zeile = LinearLayout(a).apply {
            orientation = LinearLayout.HORIZONTAL
            setBackgroundColor(0xFF141B15.toInt())
        }
        for (b in Bereich.values()) {
            val farbe = if (b == aktiv) akzent else grau
            val knopf = LinearLayout(a).apply {
                orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER
                setPadding(0, (8 * d).toInt(), 0, (7 * d).toInt())
                isClickable = true
                setOnClickListener { gehe(a, b) }
                addView(ImageView(a).apply {
                    setImageResource(b.symbol); setColorFilter(farbe, PorterDuff.Mode.SRC_IN)
                }, LinearLayout.LayoutParams((24 * d).toInt(), (24 * d).toInt()))
                addView(TextView(a).apply {
                    text = b.titel; textSize = 11f; setTextColor(farbe); gravity = Gravity.CENTER
                    setTypeface(typeface, android.graphics.Typeface.BOLD); setPadding(0, (3 * d).toInt(), 0, 0)
                })
            }
            zeile.addView(knopf, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        }
        aussen.addView(zeile)
        return aussen
    }

    /** Inhalt + Leiste zu einer Bildschirmseite zusammensetzen */
    fun seite(a: Activity, inhalt: View, aktiv: Bereich): View = LinearLayout(a).apply {
        orientation = LinearLayout.VERTICAL
        fitsSystemWindows = true
        addView(inhalt, LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f))
        addView(leiste(a, aktiv))
    }

    /** Zurück-Taste in Kalender/Auswertung führt zum Mikroskop */
    fun zurueckZumMikroskop(a: ComponentActivity) {
        a.onBackPressedDispatcher.addCallback(a, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() = gehe(a, Bereich.MIKROSKOP)
        })
    }
}
