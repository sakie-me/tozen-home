package app.sakixi

import android.content.ContentUris
import android.content.Context
import android.provider.CalendarContract
import java.util.Calendar
import java.util.TimeZone

/** Next calendar event, shown under the weather. */
data class CalendarEvent(val id: Long, val title: String, val start: Long, val end: Long, val allDay: Boolean) {
    /** Label before the title: "14:00", "TOMORROW 09:00", "UNTIL 15:00", "TODAY"… */
    fun whenLabel(ctx: Context, now: Long = System.currentTimeMillis()): String {
        val hhmm = { t: Long -> Calendar.getInstance().apply { timeInMillis = t }.let { "%02d:%02d".format(it.get(Calendar.HOUR_OF_DAY), it.get(Calendar.MINUTE)) } }
        val day = { t: Long -> Calendar.getInstance().apply { timeInMillis = t }.let { it.get(Calendar.YEAR) * 1000 + it.get(Calendar.DAY_OF_YEAR) } }
        val tomorrow = day(now + 86_400_000L)
        if (allDay) return if (utcDay(start) == day(now) || start <= now) ctx.getString(R.string.ag_aujourdhui) else ctx.getString(R.string.ag_demain)
        return when {
            start <= now -> ctx.getString(R.string.ag_jusqua, hhmm(end))
            day(start) == tomorrow -> ctx.getString(R.string.ag_demain_a, hhmm(start))
            else -> hhmm(start)
        }
    }
    // All-day events are stored at UTC midnight: read their date in UTC.
    private fun utcDay(t: Long) = Calendar.getInstance(TimeZone.getTimeZone("UTC")).apply { timeInMillis = t }
        .let { it.get(Calendar.YEAR) * 1000 + it.get(Calendar.DAY_OF_YEAR) }
}

object CalendarReader {
    /**
     * First choice: the current or next timed event starting within 24 h.
     * Else an all-day event today or tomorrow. Else null. Declined invitations are skipped.
     */
    fun read(ctx: Context): CalendarEvent? = runCatching {
        val now = System.currentTimeMillis()
        val uri = CalendarContract.Instances.CONTENT_URI.buildUpon().also {
            ContentUris.appendId(it, now - 86_400_000L); ContentUris.appendId(it, now + 2 * 86_400_000L)
        }.build()
        val cols = arrayOf(
            CalendarContract.Instances.EVENT_ID, CalendarContract.Instances.TITLE, CalendarContract.Instances.BEGIN,
            CalendarContract.Instances.END, CalendarContract.Instances.ALL_DAY, CalendarContract.Instances.SELF_ATTENDEE_STATUS,
            CalendarContract.Instances.VISIBLE,
        )
        val endOfTomorrow = Calendar.getInstance().apply {
            add(Calendar.DAY_OF_YEAR, 2); set(Calendar.HOUR_OF_DAY, 0); set(Calendar.MINUTE, 0); set(Calendar.SECOND, 0)
        }.timeInMillis
        var timed: CalendarEvent? = null
        var allDay: CalendarEvent? = null
        ctx.contentResolver.query(uri, cols, null, null, "${CalendarContract.Instances.BEGIN} ASC")?.use { c ->
            while (c.moveToNext()) {
                if (c.getInt(6) == 0) continue
                if (c.getInt(5) == CalendarContract.Attendees.ATTENDEE_STATUS_DECLINED) continue
                val e = CalendarEvent(c.getLong(0), c.getString(1)?.trim().orEmpty().ifEmpty { ctx.getString(R.string.ag_sans_titre) },
                    c.getLong(2), c.getLong(3), c.getInt(4) == 1)
                if (e.end <= now) continue
                if (e.allDay) { if (allDay == null && e.start < endOfTomorrow) allDay = e }
                else if (timed == null && e.start < now + 86_400_000L) timed = e
            }
        }
        timed ?: allDay
    }.getOrNull()
}
