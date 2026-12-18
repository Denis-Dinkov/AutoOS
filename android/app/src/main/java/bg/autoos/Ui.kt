package bg.autoos

import android.animation.ObjectAnimator
import android.animation.PropertyValuesHolder
import android.animation.StateListAnimator
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.LayerDrawable
import android.graphics.drawable.StateListDrawable
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.animation.PathInterpolator
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import kotlin.math.roundToInt

/** Colours of the approved mockup (autoos/design/style.css); [light] is its light theme. */
object T {
    var accent = 0xFFEF4444.toInt()
    var light = false
    val bg get() = if (light) 0xFFE9EEF5.toInt() else 0xFF07080C.toInt()
    val cardTop get() = if (light) 0xEBFFFFFF.toInt() else 0xD11E212C.toInt()
    val cardBot get() = if (light) 0xEBF4F7FB.toInt() else 0xD1101219.toInt()
    val border get() = if (light) 0x1A0F172A else 0x17FFFFFF
    val text get() = if (light) 0xFF0F172A.toInt() else 0xFFF3F4F6.toInt()
    val muted get() = if (light) 0xFF475569.toInt() else 0xFF9CA3AF.toInt()
    val dock get() = if (light) 0xF5FFFFFF.toInt() else 0xF50A0C11.toInt()
    val chip get() = if (light) 0x0F0F172A else 0x0FFFFFFF
    val WARN = 0xFFF59E0B.toInt()
    val CRIT = 0xFFEF4444.toInt()
    val OK = 0xFF34D399.toInt()
    val ACCENTS = intArrayOf(0xFFEF4444.toInt(), 0xFF38BDF8.toInt(), 0xFFF59E0B.toInt(), 0xFF10B981.toInt())
    val SPRING = PathInterpolator(0.22f, 1f, 0.36f, 1f)
    fun alpha(c: Int, a: Float) = (c and 0xFFFFFF) or ((a * 255).roundToInt() shl 24)
}

object Prefs {
    lateinit var sp: SharedPreferences
    val DEFAULT = mapOf("home" to "coolant,battery,boost,iat", "obd" to "coolant,battery,boost,iat,rpm,load")

    fun ids(where: String): MutableList<String> {
        val def = DEFAULT.getValue(where).split(',')
        val ids = (sp.getString(where, null) ?: "").split(',').filter { it in PIDS }
        return (if (ids.size == def.size) ids else def).toMutableList()
    }
}

/** The layout is drawn for the RNS-E's 800×480; one unit is 1/480 of the real screen height. */
var U = 1f
val Int.u get() = (this * U).roundToInt()
const val MATCH = -1
const val WRAP = -2

fun <V : View> V.lp(w: Int = WRAP, h: Int = WRAP, weight: Float = 0f, l: Int = 0, t: Int = 0, r: Int = 0, b: Int = 0): V = apply {
    layoutParams = LinearLayout.LayoutParams(w, h, weight).apply { setMargins(l, t, r, b) }
}

fun <V : View> V.pad(h: Int, v: Int = h): V = apply { setPadding(h.u, v.u, h.u, v.u) }

fun Context.text(s: CharSequence = "", size: Int = 14, color: Int = T.text, weight: Int = 400) = TextView(this).apply {
    text = s
    setTextColor(color)
    setTextSize(TypedValue.COMPLEX_UNIT_PX, size.u.toFloat())
    typeface = Typeface.create(Typeface.DEFAULT, weight, false)
    fontFeatureSettings = "tnum"
    includeFontPadding = false
    maxLines = 1
    ellipsize = TextUtils.TruncateAt.END
}

fun Context.row(vararg kids: View) = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL; kids.forEach(::addView) }
fun Context.col(vararg kids: View) = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; kids.forEach(::addView) }

fun Context.icon(res: Int, size: Int, color: Int = T.text) = ImageView(this).apply {
    setImageResource(res)
    imageTintList = ColorStateList.valueOf(color)
}.lp(size.u, size.u)

fun Context.dot(color: Int, size: Int = 10) = View(this).apply {
    background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(color) }
}.lp(size.u, size.u)

/** The glass card: translucent gradient over the static ambient background, hairline border. */
fun cardBg(radius: Int = 16, top: Int = T.cardTop, bot: Int = T.cardBot, stroke: Int = T.border) =
    GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, intArrayOf(top, bot)).apply {
        cornerRadius = radius.u.toFloat()
        setStroke(maxOf(1, 1.u), stroke)
    }

fun solidBg(color: Int, radius: Int = 12) = GradientDrawable().apply { setColor(color); cornerRadius = radius.u.toFloat() }

/**
 * Touch, knob and remote: focus (only shown off touch mode, i.e. for the knob or a remote) draws the
 * accent ring with a soft glow; a press springs the view to 96%.
 */
fun <V : View> V.pressable(radius: Int = 16, bg: () -> Drawable = { cardBg(radius) }, onClick: (() -> Unit)? = null): V = apply {
    fun ring(width: Int, color: Int) = GradientDrawable().apply { cornerRadius = radius.u.toFloat(); setStroke(width, color) }
    background = StateListDrawable().apply {
        addState(intArrayOf(android.R.attr.state_focused), LayerDrawable(arrayOf(bg(), ring(6.u, T.alpha(T.accent, 0.3f)), ring(2.u, T.accent))))
        addState(intArrayOf(), bg())
    }
    stateListAnimator = StateListAnimator().apply {
        // ObjectAnimator.ofPropertyValuesHolder(null, …) resolves to ValueAnimator's overload in Kotlin and crashes.
        fun to(s: Float, ms: Long) = ObjectAnimator().apply {
            setValues(PropertyValuesHolder.ofFloat(View.SCALE_X, s), PropertyValuesHolder.ofFloat(View.SCALE_Y, s))
            duration = ms
            interpolator = T.SPRING
        }
        addState(intArrayOf(android.R.attr.state_pressed), to(0.96f, 120))
        addState(intArrayOf(), to(1f, 320))
    }
    isFocusable = true
    isClickable = true
    if (onClick != null) setOnClickListener { onClick() }
}

fun Context.button(label: String, filled: Boolean = false, onClick: () -> Unit) =
    text(label, 15, if (filled) Color.WHITE else T.text, 600).apply {
        gravity = Gravity.CENTER
        pad(18, 0)
        pressable(12, { if (filled) solidBg(T.accent) else cardBg(12, T.chip, T.chip) }, onClick)
    }

/** A list row: icon, title, subtitle; [on] marks the current one in the accent colour. */
fun Context.item(iconRes: Int, title: String, sub: String, on: Boolean = false, onClick: () -> Unit) = row(
    icon(iconRes, 22, if (on) T.accent else T.muted).lp(22.u, 22.u, r = 12.u),
    col(text(title, 15, T.text, 500), text(sub, 12, if (on) T.accent else T.muted).lp(t = 3.u)).lp(0, WRAP, 1f),
).apply {
    pad(12, 10)
    pressable(12, { if (on) solidBg(T.alpha(T.accent, 0.15f)) else solidBg(Color.TRANSPARENT) }, onClick)
}.lp(MATCH, WRAP, b = 4.u)

fun Context.section(label: String) = text(label.uppercase(), 11, T.muted, 600).lp(t = 8.u, b = 6.u).apply { letterSpacing = 0.08f }

fun Context.launchIntent(pkg: String): Intent? =
    (packageManager.getLaunchIntentForPackage(pkg) ?: packageManager.getLeanbackLaunchIntentForPackage(pkg))
        ?.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
