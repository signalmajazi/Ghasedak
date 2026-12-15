package ir.ghasedak.app.core

import java.text.DecimalFormat
import java.text.DecimalFormatSymbols
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.abs

/** Formatting helpers with Persian digits and Persian unit names. */
object Fmt {

    private val FA_DIGITS = charArrayOf('۰', '۱', '۲', '۳', '۴', '۵', '۶', '۷', '۸', '۹')

    /**
     * Keeps a left-to-right value (device model, IP, file name) intact inside
     * the RTL layout. Without this a name like "SM-A356E" comes out scrambled.
     */
    fun ltr(value: String): String = "\u2066" + value + "\u2069"

    fun fa(input: String): String {
        val sb = StringBuilder(input.length)
        for (c in input) {
            sb.append(if (c in '0'..'9') FA_DIGITS[c - '0'] else c)
        }
        return sb.toString()
    }

    private fun trimNum(value: Double): String {
        val pattern = if (value >= 100) "0" else if (value >= 10) "0.#" else "0.##"
        // Always format with ASCII digits, then hand it to fa(): a device set
        // to Persian would otherwise print Arabic-Indic digits here too.
        val df = DecimalFormat(pattern, DecimalFormatSymbols(Locale.US))
        return df.format(value).replace('.', '٫')
    }

    /** Human readable file size, e.g. "۴٫۲ مگابایت". */
    fun size(bytes: Long): String {
        if (bytes < 0) return "—"
        if (bytes < 1024) return fa("$bytes بایت")
        val kb = bytes / 1024.0
        if (kb < 1024) return fa(trimNum(kb) + " کیلوبایت")
        val mb = kb / 1024.0
        if (mb < 1024) return fa(trimNum(mb) + " مگابایت")
        val gb = mb / 1024.0
        return fa(trimNum(gb) + " گیگابایت")
    }

    /** Transfer speed, e.g. "۲۴ مگابایت بر ثانیه". */
    fun speed(bytesPerSecond: Long): String {
        if (bytesPerSecond <= 0) return "—"
        val mb = bytesPerSecond / (1024.0 * 1024.0)
        return if (mb >= 1) fa(trimNum(mb) + " مگابایت/ث")
        else fa(trimNum(bytesPerSecond / 1024.0) + " کیلوبایت/ث")
    }

    /** Remaining time, e.g. "۱۲ ثانیه". */
    fun remaining(seconds: Long): String {
        if (seconds <= 0) return "—"
        if (seconds < 60) return fa("$seconds ثانیه")
        val m = seconds / 60
        val s = seconds % 60
        if (m < 60) return fa(if (s == 0L) "$m دقیقه" else "$m دقیقه و $s ثانیه")
        val h = m / 60
        return fa("$h ساعت و ${m % 60} دقیقه")
    }

    fun percent(done: Long, total: Long): String {
        if (total <= 0) return fa("۰٪")
        val p = ((done * 100) / total).coerceIn(0, 100)
        return fa("$p٪")
    }

    fun clock(ts: Long): String {
        val f = SimpleDateFormat("HH:mm", Locale.US)
        return fa(f.format(Date(ts)))
    }

    fun dateTime(ts: Long): String {
        val f = SimpleDateFormat("yyyy/MM/dd", Locale.US)
        return fa(f.format(Date(ts)))
    }

    fun timeAgo(ts: Long, now: Long = System.currentTimeMillis()): String {
        if (ts <= 0) return "—"
        val diff = abs(now - ts) / 1000
        return when {
            diff < 60 -> "همین حالا"
            diff < 3600 -> fa("${diff / 60} دقیقه پیش")
            diff < 86400 -> fa("${diff / 3600} ساعت پیش")
            diff < 604800 -> fa("${diff / 86400} روز پیش")
            else -> dateTime(ts)
        }
    }

    /** Version string like "۱.۲.۳". */
    fun version(name: String): String = fa(name)

    fun count(n: Int, unit: String): String = fa("$n $unit")
}
