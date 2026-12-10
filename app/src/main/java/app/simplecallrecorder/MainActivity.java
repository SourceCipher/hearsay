package app.simplecallrecorder;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.UiModeManager;
import android.content.ActivityNotFoundException;
import android.content.Intent;
import android.database.ContentObserver;
import android.graphics.Insets;
import android.graphics.Typeface;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.MediaStore;
import android.text.SpannableString;
import android.text.Spanned;
import android.text.style.TypefaceSpan;
import android.view.Gravity;
import android.view.Menu;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowInsets;
import android.view.animation.DecelerateInterpolator;
import android.widget.AbsListView;
import android.widget.BaseAdapter;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.PopupMenu;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;

import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * The main screen, drawn as an answering machine: an LCD with the number of recordings,
 * the recording light and switch, two settings keys, the recordings on a card grouped by
 * day, and a player deck at the bottom. Setup has a screen of its own, SetupActivity.
 */
public class MainActivity extends Activity implements Player.Listener {

    /** Least room for the list, for the face to stay fixed: a day heading and three rows. */
    private static final int MIN_LIST_DP = 190;
    /** Gap between the grille at the bottom and the navigation bar. */
    private static final int BOTTOM_GAP_DP = 16;

    private final Handler handler = new Handler(Looper.getMainLooper());
    private final RecordingAdapter adapter = new RecordingAdapter();

    private View root;
    private ViewGroup column;
    private View face;
    private View machine;
    private View footer;
    private View cardBody;
    private ListView list;
    private boolean faceFixed = true;
    private boolean folded;
    private View playerPanel;
    private Player player;
    private int bottomInset;

    private View statusDot;
    private TextView statusTitle;
    private TextView statusDetail;
    private Switch enabledSwitch;
    private View setupButton;
    private ImageView setupIcon;
    private TextView setupValue;
    private TextView sourceValue;
    private View emptyView;
    private View cardHint;

    private View lcd;
    private TextView lcdCount;
    private TextView lcdGhost;
    private View lcdRecRow;
    private View lcdRecDot;
    private TextView lcdRec;
    private TextView lcdLabel;
    private TextView lcdLast;
    private TextView lcdLastWhen;

    private final Runnable reload = this::reloadRecordings;
    private final ContentObserver mediaObserver = new ContentObserver(handler) {
        @Override
        public void onChange(boolean selfChange) {
            handler.removeCallbacks(reload);
            handler.postDelayed(reload, 300);
        }
    };

    @Override
    @SuppressWarnings("deprecation") // setDecorFitsSystemWindows: still needed on Android 12–14
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        getWindow().setDecorFitsSystemWindows(false);
        setContentView(R.layout.activity_main);

        root = findViewById(R.id.root);
        column = findViewById(R.id.column);
        face = findViewById(R.id.face);
        machine = findViewById(R.id.machine);
        footer = findViewById(R.id.footer);
        cardBody = findViewById(R.id.card_body);
        list = findViewById(R.id.list);
        playerPanel = findViewById(R.id.player);
        player = new Player(this, playerPanel, this);
        list.setAdapter(adapter);

        // Decided before each frame is drawn, so a switch never shows half done.
        root.getViewTreeObserver().addOnPreDrawListener(() -> !fitFace());

        // Draw behind the status and navigation bars, keeping text and buttons clear of them.
        root.setOnApplyWindowInsetsListener((v, insets) -> {
            Insets bars = insets.getInsets(
                    WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout());
            v.setPadding(bars.left, bars.top, bars.right, 0);
            bottomInset = bars.bottom;
            ViewGroup.MarginLayoutParams lp = (ViewGroup.MarginLayoutParams) playerPanel.getLayoutParams();
            lp.bottomMargin = bars.bottom + dp(10);
            playerPanel.setLayoutParams(lp);
            updateListPadding();
            return WindowInsets.CONSUMED;
        });
        playerPanel.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) -> {
            if (b - t == ob - ot) return;
            updateListPadding();
            list.post(this::revealPlaying);
        });

        // The name, slanted like the badge on a 90s machine. Archivo has no italic axis.
        TextView wordmark = face.findViewById(R.id.wordmark);
        wordmark.getPaint().setTextSkewX(-0.18f);

        // Theme key: shows the theme it switches to, the moon while light and the sun while dark.
        View themeKey = face.findViewById(R.id.theme_key);
        boolean dark = getResources().getConfiguration().isNightModeActive();
        ImageView themeIcon = face.findViewById(R.id.theme_icon);
        themeIcon.setImageResource(dark ? R.drawable.ic_sun : R.drawable.ic_moon);
        String switchTo = getString(dark ? R.string.theme_to_light : R.string.theme_to_dark);
        themeKey.setContentDescription(switchTo);
        themeKey.setTooltipText(switchTo);
        // Android remembers the choice for the app, and restarts the screen in the new colours.
        themeKey.setOnClickListener(v -> getSystemService(UiModeManager.class)
                .setApplicationNightMode(dark ? UiModeManager.MODE_NIGHT_NO : UiModeManager.MODE_NIGHT_YES));

        lcd = face.findViewById(R.id.lcd);
        lcdCount = face.findViewById(R.id.lcd_count);
        lcdGhost = face.findViewById(R.id.lcd_ghost);
        lcdRecRow = face.findViewById(R.id.lcd_rec_row);
        lcdRecDot = face.findViewById(R.id.lcd_rec_dot);
        lcdRec = face.findViewById(R.id.lcd_rec);
        lcdLabel = face.findViewById(R.id.lcd_label);
        lcdLast = face.findViewById(R.id.lcd_last);
        lcdLastWhen = face.findViewById(R.id.lcd_last_when);

        // Status and settings
        statusDot = face.findViewById(R.id.status_dot);
        statusTitle = face.findViewById(R.id.status_title);
        statusDetail = face.findViewById(R.id.status_detail);
        enabledSwitch = face.findViewById(R.id.switch_enabled);
        setupButton = face.findViewById(R.id.btn_setup);
        setupIcon = face.findViewById(R.id.setup_icon);
        setupValue = face.findViewById(R.id.setup_value);
        sourceValue = face.findViewById(R.id.source_value);
        emptyView = face.findViewById(R.id.empty);
        cardHint = face.findViewById(R.id.card_hint);

        enabledSwitch.setChecked(Prefs.isEnabled(this));
        enabledSwitch.setOnCheckedChangeListener((button, checked) -> {
            Prefs.setEnabled(this, checked);
            updateStatus();
        });
        face.findViewById(R.id.row_status).setOnClickListener(v -> enabledSwitch.toggle());
        face.findViewById(R.id.row_source).setOnClickListener(v -> chooseSource());
        setupButton.setOnClickListener(v -> openSetup());
        face.findViewById(R.id.row_setup).setOnClickListener(v -> openSetup());
        showSource();

        // Recordings
        list.setOnItemClickListener((parent, view, position, id) -> {
            Object item = parent.getItemAtPosition(position);
            if (item instanceof Recordings.Item) {
                player.play((Recordings.Item) item, adapter.numberOf((Recordings.Item) item));
            }
        });
        list.setOnItemLongClickListener((parent, view, position, id) -> {
            Object item = parent.getItemAtPosition(position);
            if (!(item instanceof Recordings.Item)) return false;
            showActions(view, (Recordings.Item) item);
            return true;
        });

        // Until the app can record, it opens on the setup screen.
        if (savedInstanceState == null && !SetupState.isReady(this)) {
            startActivity(new Intent(this, SetupActivity.class)
                    .putExtra(SetupActivity.EXTRA_FIRST_RUN, true)
                    .addFlags(Intent.FLAG_ACTIVITY_NO_ANIMATION));
        }
    }

    @Override
    protected void onStart() {
        super.onStart();
        getContentResolver().registerContentObserver(
                Uri.parse("content://" + MediaStore.AUTHORITY), true, mediaObserver);
    }

    @Override
    protected void onResume() {
        super.onResume();
        updateStatus();
        reloadRecordings();
    }

    @Override
    protected void onStop() {
        super.onStop();
        getContentResolver().unregisterContentObserver(mediaObserver);
        handler.removeCallbacks(reload);
        player.pause();
    }

    @Override
    protected void onDestroy() {
        player.release();
        super.onDestroy();
    }

    // ---------------------------------------------------------------- player

    @Override
    public void onPlayerChanged() {
        adapter.notifyDataSetChanged();
        fold(faceFixed && player.isOpen());
        updateListPadding();
    }

    @Override
    public void onPlayerShare(Recordings.Item item) {
        share(item);
    }

    @Override
    public void onPlayerErase(Recordings.Item item) {
        confirmDelete(item);
    }

    /** Leaves room at the bottom of the list for the navigation bar and the player. */
    private void updateListPadding() {
        int gap = bottomInset + dp(BOTTOM_GAP_DP);
        int bottom;
        if (faceFixed) {
            column.setPadding(0, 0, 0, gap);
            // The card ends above the grille, so only the part of the player that reaches
            // above that covers the list. Both are measured up from the bottom of the screen.
            int playerTop = bottomInset + dp(10) + playerPanel.getHeight();
            int listBottom = gap + footer.getHeight();
            bottom = player.isOpen() ? Math.max(0, playerTop + dp(10) - listBottom) : 0;
        } else {
            column.setPadding(0, 0, 0, 0);
            bottom = gap;
            if (player.isOpen()) bottom += playerPanel.getHeight() + dp(10);
        }
        list.setPadding(0, 0, 0, bottom);
    }

    /**
     * Keeps the face of the machine fixed above the card, with the recordings scrolling
     * inside it, when the screen leaves room for a few of them. Otherwise (landscape, very
     * large text) the face and the footer go into the list and the whole page scrolls.
     *
     * @return whether it switched, so the frame about to be drawn is out of date
     */
    private boolean fitFace() {
        if (root.getHeight() == 0) return false;
        int room = root.getHeight() - root.getPaddingTop() - bottomInset - dp(BOTTOM_GAP_DP)
                - face.getHeight() - footer.getHeight();
        boolean fixed = room >= dp(MIN_LIST_DP);
        if (fixed == faceFixed) return false;

        faceFixed = fixed;
        if (fixed) {
            list.removeHeaderView(face);
            list.removeFooterView(footer);
            // The list lets go of its header and footer views only when it's reset.
            list.setAdapter(adapter);
            column.addView(face, 0, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            column.addView(footer, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        } else {
            column.removeView(face);
            column.removeView(footer);
            // The list expects its own kind of layout params on these, before it lays them out.
            face.setLayoutParams(new AbsListView.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            footer.setLayoutParams(new AbsListView.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            list.addHeaderView(face, null, false);
            list.addFooterView(footer, null, false);
            if (folded) {
                folded = false;
                machine.setVisibility(View.VISIBLE);
            }
        }
        // Fixed, the card's middle is drawn behind the list; otherwise each row draws its slice.
        cardBody.setBackgroundResource(fixed ? R.drawable.bg_card : 0);
        updateListPadding();
        return true;
    }

    /**
     * With the face fixed, the player would leave little or none of the card in view, so
     * while it's open the face folds away and the card slides up to the top. The player has
     * an LCD of its own.
     */
    private void fold(boolean fold) {
        if (fold == folded) return;
        folded = fold;
        // A view that is gone keeps the size of its last layout, so this works both ways.
        int shift = machine.getHeight();
        machine.setVisibility(fold ? View.GONE : View.VISIBLE);
        // Start from where the card was, and slide it into its new place.
        column.setTranslationY(fold ? shift : -shift);
        column.animate().translationY(0f).setDuration(fold ? 220 : 160)
                .setInterpolator(new DecelerateInterpolator()).start();
    }

    /** Scrolls the list so the recording in the player isn't hidden behind it. */
    private void revealPlaying() {
        if (!player.isOpen()) return;
        if (list.isLayoutRequested()) {
            list.post(this::revealPlaying);
            return;
        }
        Uri playing = player.currentUri();
        int first = list.getFirstVisiblePosition();
        for (int i = 0; i < list.getChildCount(); i++) {
            Object row = list.getItemAtPosition(first + i);
            if (row instanceof Recordings.Item && ((Recordings.Item) row).uri.equals(playing)) {
                View child = list.getChildAt(i);
                int visibleBottom = list.getHeight() - list.getPaddingBottom();
                int hidden = child.getBottom() - visibleBottom;
                // Not when the player leaves too little room to show it (landscape).
                if (hidden > 0 && child.getHeight() <= visibleBottom) {
                    list.smoothScrollBy(hidden, 250);
                }
                return;
            }
        }
    }

    // ---------------------------------------------------------------- status and setup

    private void updateStatus() {
        boolean ready = SetupState.isReady(this);
        boolean enabled = Prefs.isEnabled(this);

        boolean recording = ready && enabled;
        statusDot.setBackgroundResource(recording ? R.drawable.dot_on : R.drawable.dot_off);
        if (!ready) {
            statusTitle.setText(R.string.status_setup);
            statusDetail.setText(R.string.status_setup_detail);
            lcdRec.setText(R.string.lcd_not_ready);
        } else if (enabled) {
            statusTitle.setText(R.string.status_on);
            statusDetail.setText(R.string.status_on_detail);
            lcdRec.setText(R.string.lcd_rec);
        } else {
            statusTitle.setText(R.string.status_off);
            statusDetail.setText(R.string.status_off_detail);
            lcdRec.setText(R.string.lcd_off);
        }
        // "OFF" is shown in the faint ink of unlit segments.
        lcdRecDot.setVisibility(ready ? View.VISIBLE : View.GONE);
        lcdRecRow.setAlpha(ready && !enabled ? 0.4f : 1f);

        boolean allDone = ready && SetupState.isBackgroundAllowed(this);
        setupButton.setVisibility(ready ? View.GONE : View.VISIBLE);
        setupIcon.setVisibility(allDone ? View.VISIBLE : View.GONE);
        setupValue.setText(!ready ? R.string.setup_key_unfinished
                : allDone ? R.string.setup_key_done : R.string.setup_key_background);
    }

    private void openSetup() {
        startActivity(new Intent(this, SetupActivity.class));
    }

    private void showSource() {
        String[] names = getResources().getStringArray(R.array.audio_sources_short);
        sourceValue.setText(names[Prefs.indexOfSource(Prefs.getSource(this))]);
    }

    private void chooseSource() {
        View title = getLayoutInflater().inflate(R.layout.dialog_source_title, null);
        new AlertDialog.Builder(this)
                .setCustomTitle(title)
                .setSingleChoiceItems(archivo(getResources().getStringArray(R.array.audio_sources)),
                        Prefs.indexOfSource(Prefs.getSource(this)), (dialog, which) -> {
                            Prefs.setSource(this, Prefs.SOURCES[which]);
                            showSource();
                            dialog.dismiss();
                        })
                .setNegativeButton(R.string.cancel, null)
                .show();
    }

    // ---------------------------------------------------------------- recordings

    private void reloadRecordings() {
        List<Recordings.Item> items = Recordings.list(getContentResolver());
        adapter.setItems(items);
        emptyView.setVisibility(items.isEmpty() ? View.VISIBLE : View.GONE);
        cardHint.setVisibility(items.isEmpty() ? View.GONE : View.VISIBLE);
        showCount(items);
    }

    /** The LCD: how many recordings there are, and who the newest one is with. */
    private void showCount(List<Recordings.Item> items) {
        int n = items.size();
        String digits = String.format(Locale.ROOT, "%02d", n);
        lcdCount.setText(digits);
        lcdGhost.setText(digits.replaceAll("\\d", "8"));
        lcdLabel.setText(getResources().getQuantityString(R.plurals.lcd_recordings, n));
        if (n == 0) {
            lcdLast.setText(R.string.lcd_no_calls);
            lcdLastWhen.setVisibility(View.GONE);
            lcd.setContentDescription(getString(R.string.no_recordings));
            return;
        }
        Recordings.Item newest = items.get(0);
        String who = newest.title(this);
        lcdLast.setText(who);
        lcdLastWhen.setVisibility(View.VISIBLE);
        lcdLastWhen.setText(Formats.dayLabel(this, newest.dateMillis) + " "
                + Formats.time(this, newest.dateMillis));
        lcd.setContentDescription(getString(R.string.lcd_summary,
                getResources().getQuantityString(R.plurals.lcd_count, n, n),
                who, Formats.when(this, newest.dateMillis)));
    }

    private void showActions(View anchor, Recordings.Item item) {
        PopupMenu menu = new PopupMenu(this, anchor, Gravity.END);
        menu.inflate(R.menu.recording_actions);
        Menu items = menu.getMenu();
        for (int i = 0; i < items.size(); i++) {
            items.getItem(i).setTitle(archivo(items.getItem(i).getTitle(), 400));
        }
        menu.setOnMenuItemClickListener(action -> {
            int id = action.getItemId();
            if (id == R.id.action_share) share(item);
            else if (id == R.id.action_open) openWith(item);
            else if (id == R.id.action_delete) confirmDelete(item);
            return true;
        });
        menu.show();
    }

    private void share(Recordings.Item item) {
        Intent send = new Intent(Intent.ACTION_SEND)
                .setType(Recordings.MIME_TYPE)
                .putExtra(Intent.EXTRA_STREAM, item.uri)
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        startActivity(Intent.createChooser(send, item.title(this)));
    }

    private void openWith(Recordings.Item item) {
        Intent view = new Intent(Intent.ACTION_VIEW)
                .setDataAndType(item.uri, Recordings.MIME_TYPE)
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        try {
            startActivity(view);
        } catch (ActivityNotFoundException e) {
            Toast.makeText(this, R.string.cannot_open, Toast.LENGTH_SHORT).show();
        }
    }

    private void confirmDelete(Recordings.Item item) {
        new AlertDialog.Builder(this)
                .setTitle(archivo(getString(R.string.delete_confirm), 700))
                .setMessage(archivo(item.title(this) + ", " + Formats.when(this, item.dateMillis), 400))
                .setPositiveButton(R.string.action_delete, (dialog, which) -> {
                    if (item.uri.equals(player.currentUri())) player.close();
                    try {
                        getContentResolver().delete(item.uri, null, null);
                        VoiceBoost.forget(this, item.uri);
                    } catch (RuntimeException e) {
                        Toast.makeText(this, R.string.cannot_delete, Toast.LENGTH_SHORT).show();
                    }
                    reloadRecordings();
                })
                .setNegativeButton(R.string.cancel, null)
                .show();
    }

    /**
     * Text for a platform dialog or menu, in Archivo like the rest of the app. Their styles
     * fix their own font, so it has to come with the text.
     */
    private CharSequence archivo(CharSequence text, int weight) {
        Typeface face = Typeface.create(getResources().getFont(R.font.archivo_text), weight, false);
        SpannableString s = new SpannableString(text);
        s.setSpan(new TypefaceSpan(face), 0, s.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        return s;
    }

    private CharSequence[] archivo(String[] texts) {
        CharSequence[] out = new CharSequence[texts.length];
        for (int i = 0; i < texts.length; i++) out[i] = archivo(texts[i], 400);
        return out;
    }

    private int dp(int value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }

    /** Recordings, newest first, with a heading for each day. */
    private final class RecordingAdapter extends BaseAdapter {
        private static final int TYPE_DAY = 0;
        private static final int TYPE_RECORDING = 1;

        private final List<Object> rows = new ArrayList<>();   // String (day) or Recordings.Item
        private final List<Recordings.Item> items = new ArrayList<>();
        private int timeWidth;

        /** Its number on the card, like a tape counter: the oldest recording is 01. */
        int numberOf(Recordings.Item item) {
            int index = items.indexOf(item);
            return index < 0 ? 0 : items.size() - index;
        }

        void setItems(List<Recordings.Item> newItems) {
            items.clear();
            items.addAll(newItems);
            rows.clear();
            LocalDate lastDay = null;
            for (Recordings.Item item : items) {
                LocalDate day = Formats.day(item.dateMillis);
                if (!day.equals(lastDay)) {
                    rows.add(Formats.dayLabel(MainActivity.this, item.dateMillis));
                    lastDay = day;
                }
                rows.add(item);
            }
            notifyDataSetChanged();
        }

        @Override
        public int getCount() {
            return rows.size();
        }

        @Override
        public Object getItem(int position) {
            return rows.get(position);
        }

        @Override
        public long getItemId(int position) {
            return position;
        }

        @Override
        public int getViewTypeCount() {
            return 2;
        }

        @Override
        public int getItemViewType(int position) {
            return rows.get(position) instanceof String ? TYPE_DAY : TYPE_RECORDING;
        }

        @Override
        public boolean areAllItemsEnabled() {
            return false;
        }

        @Override
        public boolean isEnabled(int position) {
            return rows.get(position) instanceof Recordings.Item;
        }

        @Override
        public View getView(int position, View convertView, ViewGroup parent) {
            Object row = rows.get(position);
            if (row instanceof String) {
                View day = convertView != null ? convertView
                        : getLayoutInflater().inflate(R.layout.item_day, parent, false);
                ((TextView) day.findViewById(R.id.day_label)).setText((String) row);
                return day;
            }

            View view = convertView != null ? convertView
                    : getLayoutInflater().inflate(R.layout.item_recording, parent, false);
            Recordings.Item item = (Recordings.Item) row;
            TextView slot = view.findViewById(R.id.slot);
            TextView time = view.findViewById(R.id.time);
            ImageView direction = view.findViewById(R.id.direction);
            TextView title = view.findViewById(R.id.title);
            TextView length = view.findViewById(R.id.length);

            // Same width for every time, so the arrows and names line up.
            if (timeWidth == 0) timeWidth = widestTime(time);
            time.setMinWidth(timeWidth);
            time.setText(Formats.time(MainActivity.this, item.dateMillis));

            if (item.incoming == null) {
                direction.setVisibility(View.INVISIBLE);
            } else {
                direction.setVisibility(View.VISIBLE);
                direction.setImageResource(item.incoming ? R.drawable.ic_incoming : R.drawable.ic_outgoing);
                direction.setContentDescription(getString(
                        item.incoming ? R.string.incoming_call : R.string.outgoing_call));
            }

            slot.setText(String.format(Locale.ROOT, "%02d", numberOf(item)));
            title.setText(item.title(MainActivity.this));
            length.setText(item.durationMs > 0 ? Formats.length(item.durationMs) : "");

            // The one in the player is printed in reverse (the colours follow "activated").
            boolean current = item.uri.equals(player.currentUri());
            view.setActivated(current);
            title.setFontVariationSettings(current ? "'wght' 760" : "'wght' 680");
            return view;
        }

        private int widestTime(TextView sample) {
            float widest = 0;
            LocalDate today = LocalDate.now();
            for (int hour = 0; hour < 24; hour++) {
                long millis = today.atTime(hour, 58).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli();
                widest = Math.max(widest, sample.getPaint().measureText(Formats.time(MainActivity.this, millis)));
            }
            return (int) Math.ceil(widest);
        }
    }
}
