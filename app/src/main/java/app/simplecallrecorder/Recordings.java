package app.simplecallrecorder;

import android.content.ContentResolver;
import android.content.ContentUris;
import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.net.Uri;
import android.os.Environment;
import android.provider.MediaStore;
import android.util.Log;

import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Saves recordings in the phone's shared "Recordings/Call recordings" folder, so they
 * show up in the Files app and survive if this app is uninstalled.
 */
final class Recordings {

    private static final String TAG = "CallRecorder";

    /** Relative path inside shared storage, e.g. /sdcard/Recordings/Call recordings */
    static final String FOLDER = Environment.DIRECTORY_RECORDINGS + "/Call recordings";
    static final String MIME_TYPE = "audio/mp4";

    private Recordings() {
    }

    static Uri collection() {
        return MediaStore.Audio.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY);
    }

    /** Creates an empty, hidden file for a new recording. */
    static Uri create(ContentResolver resolver, String displayName) {
        ContentValues values = new ContentValues();
        values.put(MediaStore.MediaColumns.DISPLAY_NAME, displayName);
        values.put(MediaStore.MediaColumns.MIME_TYPE, MIME_TYPE);
        values.put(MediaStore.MediaColumns.RELATIVE_PATH, FOLDER);
        values.put(MediaStore.MediaColumns.IS_PENDING, 1);
        return resolver.insert(collection(), values);
    }

    /** Makes a finished recording visible. */
    static void publish(ContentResolver resolver, Uri uri) {
        ContentValues values = new ContentValues();
        values.put(MediaStore.MediaColumns.IS_PENDING, 0);
        resolver.update(uri, values, null, null);
    }

    static void rename(ContentResolver resolver, Uri uri, String displayName) {
        try {
            ContentValues values = new ContentValues();
            values.put(MediaStore.MediaColumns.DISPLAY_NAME, displayName);
            resolver.update(uri, values, null, null);
        } catch (RuntimeException e) {
            Log.w(TAG, "Could not rename recording", e);
        }
    }

    /** Lists this app's recordings, newest first. */
    static List<Item> list(ContentResolver resolver) {
        List<Item> items = new ArrayList<>();
        String[] projection = {
                MediaStore.MediaColumns._ID,
                MediaStore.MediaColumns.DISPLAY_NAME,
                MediaStore.Audio.AudioColumns.DURATION,
                MediaStore.MediaColumns.DATE_ADDED,
                MediaStore.MediaColumns.SIZE,
        };
        String selection = MediaStore.MediaColumns.RELATIVE_PATH + " LIKE ?";
        String[] args = {FOLDER + "%"};
        String order = MediaStore.MediaColumns.DATE_ADDED + " DESC";
        try (Cursor c = resolver.query(collection(), projection, selection, args, order)) {
            if (c == null) return items;
            while (c.moveToNext()) {
                long id = c.getLong(0);
                items.add(new Item(
                        ContentUris.withAppendedId(collection(), id),
                        c.getString(1),
                        c.isNull(2) ? 0 : c.getLong(2),
                        c.getLong(3),
                        c.getLong(4)));
            }
        } catch (RuntimeException e) {
            Log.w(TAG, "Could not list recordings", e);
        }
        items.sort((a, b) -> Long.compare(b.dateMillis, a.dateMillis));
        return items;
    }

    /** Turns a caller's name and number into something safe for a file name. */
    static String describeCaller(String name, String number) {
        boolean hasName = name != null && !name.trim().isEmpty();
        boolean hasNumber = number != null && !number.trim().isEmpty();
        String who;
        if (hasName && hasNumber) who = name.trim() + " (" + number.trim() + ")";
        else if (hasName) who = name.trim();
        else if (hasNumber) who = number.trim();
        else return null;
        who = who.replaceAll("[\\\\/:*?\"<>|\\r\\n]", "_");
        return who.length() > 80 ? who.substring(0, 80) : who;
    }

    /** "2026-12-11 14-03-22 incoming Alice (+370 600 00000).m4a", caller part optional. */
    private static final Pattern FILE_NAME = Pattern.compile(
            "^(\\d{4}-\\d{2}-\\d{2} \\d{2}-\\d{2}-\\d{2}) (incoming|outgoing)(?: (.+?))?\\.m4a$");
    private static final DateTimeFormatter FILE_TIME =
            DateTimeFormatter.ofPattern("yyyy-MM-dd HH-mm-ss", Locale.ROOT);
    /** "Alice (+370 600 00000)" */
    private static final Pattern NAME_AND_NUMBER = Pattern.compile("^(.+) \\(([^()]+)\\)$");
    private static final Pattern NUMBER = Pattern.compile("^[+\\d][\\d\\s()-]*$");

    static final class Item {
        final Uri uri;
        final String name;
        final long durationMs;
        /** When the call started: from the file name, which survives copying and backups. */
        final long dateMillis;
        final long sizeBytes;

        /** Read from the file name. Any of these can be null, e.g. if the file was renamed. */
        final Boolean incoming;
        final String callerName;
        final String callerNumber;

        Item(Uri uri, String name, long durationMs, long dateAddedSeconds, long sizeBytes) {
            this.uri = uri;
            this.name = name;
            this.durationMs = durationMs;
            this.sizeBytes = sizeBytes;

            long date = dateAddedSeconds * 1000;
            Boolean in = null;
            String callerName = null;
            String callerNumber = null;
            Matcher m = FILE_NAME.matcher(name == null ? "" : name);
            if (m.matches()) {
                try {
                    date = LocalDateTime.parse(m.group(1), FILE_TIME)
                            .atZone(ZoneId.systemDefault()).toInstant().toEpochMilli();
                } catch (DateTimeParseException ignored) {
                    // keep the date the file was added
                }
                in = "incoming".equals(m.group(2));
                String who = m.group(3);
                if (who != null) {
                    Matcher both = NAME_AND_NUMBER.matcher(who);
                    if (both.matches()) {
                        callerName = both.group(1);
                        callerNumber = both.group(2);
                    } else if (NUMBER.matcher(who).matches()) {
                        callerNumber = who;
                    } else {
                        callerName = who;
                    }
                }
            }
            this.dateMillis = date;
            this.incoming = in;
            this.callerName = callerName;
            this.callerNumber = callerNumber;
        }

        /** Who the call was with, or which way it went if that isn't known. */
        String title(Context context) {
            if (callerName != null) return callerName;
            if (callerNumber != null) return callerNumber;
            if (incoming != null) {
                return context.getString(incoming ? R.string.incoming_call : R.string.outgoing_call);
            }
            String n = name == null ? "" : name;
            return n.endsWith(".m4a") ? n.substring(0, n.length() - 4) : n;
        }
    }
}
