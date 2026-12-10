package app.simplecallrecorder;

import android.content.Context;
import android.icu.text.MeasureFormat;
import android.icu.util.Measure;
import android.icu.util.MeasureUnit;
import android.text.format.DateFormat;
import android.text.format.DateUtils;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.Date;
import java.util.Locale;

/** Turns times and lengths into text, following the phone's language and 12/24-hour setting. */
final class Formats {

    private Formats() {
    }

    static LocalDate day(long millis) {
        return Instant.ofEpochMilli(millis).atZone(ZoneId.systemDefault()).toLocalDate();
    }

    /** "Today", "Yesterday", "Mon, 8 Dec" or "Mon, 8 Dec 2025". */
    static String dayLabel(Context context, long millis) {
        LocalDate day = day(millis);
        LocalDate today = LocalDate.now();
        if (day.equals(today)) return context.getString(R.string.today);
        if (day.equals(today.minusDays(1))) return context.getString(R.string.yesterday);
        int flags = DateUtils.FORMAT_SHOW_DATE | DateUtils.FORMAT_SHOW_WEEKDAY
                | DateUtils.FORMAT_ABBREV_WEEKDAY | DateUtils.FORMAT_ABBREV_MONTH;
        flags |= day.getYear() == today.getYear()
                ? DateUtils.FORMAT_NO_YEAR : DateUtils.FORMAT_SHOW_YEAR;
        return DateUtils.formatDateTime(context, millis, flags);
    }

    /** "14:03" or "2:03 PM". */
    static String time(Context context, long millis) {
        // Keep "4:05 PM" together when a line wraps.
        return DateFormat.getTimeFormat(context).format(new Date(millis)).replace(' ', ' ');
    }

    /** "today at 14:03", "yesterday at 14:03" or "on 8 Dec at 14:03". */
    static String when(Context context, long millis) {
        String time = time(context, millis);
        LocalDate day = day(millis);
        LocalDate today = LocalDate.now();
        if (day.equals(today)) return context.getString(R.string.when_today, time);
        if (day.equals(today.minusDays(1))) return context.getString(R.string.when_yesterday, time);
        int flags = DateUtils.FORMAT_SHOW_DATE | DateUtils.FORMAT_ABBREV_MONTH
                | (day.getYear() == today.getYear() ? DateUtils.FORMAT_NO_YEAR : DateUtils.FORMAT_SHOW_YEAR);
        return context.getString(R.string.when_date, DateUtils.formatDateTime(context, millis, flags), time);
    }

    /** How long a call was: "48s", "3m 21s", "1h 5m". Clearly not a clock time. */
    static String length(long ms) {
        long s = Math.max(1, ms / 1000);   // whole seconds, like the player shows
        MeasureFormat f = MeasureFormat.getInstance(Locale.getDefault(), MeasureFormat.FormatWidth.NARROW);
        if (s < 60) return f.format(new Measure(s, MeasureUnit.SECOND));
        if (s < 3600) {
            return f.formatMeasures(new Measure(s / 60, MeasureUnit.MINUTE),
                    new Measure(s % 60, MeasureUnit.SECOND));
        }
        return f.formatMeasures(new Measure(s / 3600, MeasureUnit.HOUR),
                new Measure((s % 3600) / 60, MeasureUnit.MINUTE));
    }

    /** A player position: "0:07", "12:34", "1:02:03". */
    static String clock(long ms) {
        long s = Math.max(0, ms) / 1000;
        if (s >= 3600) {
            return String.format(Locale.ROOT, "%d:%02d:%02d", s / 3600, (s % 3600) / 60, s % 60);
        }
        return String.format(Locale.ROOT, "%d:%02d", s / 60, s % 60);
    }

    /** "1×", "1.5×", "2×". */
    static String speed(float speed) {
        String number = speed == Math.floor(speed)
                ? String.valueOf((int) speed) : String.valueOf(speed);
        return number + "×";
    }

    static String capitalize(String s) {
        if (s == null || s.isEmpty()) return s;
        return s.substring(0, 1).toUpperCase(Locale.getDefault()) + s.substring(1);
    }
}
