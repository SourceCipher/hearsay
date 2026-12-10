package app.simplecallrecorder;

import android.Manifest;
import android.animation.ValueAnimator;
import android.annotation.SuppressLint;
import android.app.Activity;
import android.content.ActivityNotFoundException;
import android.content.ComponentName;
import android.content.Intent;
import android.content.res.ColorStateList;
import android.graphics.Insets;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.view.View;
import android.view.WindowInsets;
import android.view.animation.AccelerateInterpolator;
import android.view.animation.DecelerateInterpolator;
import android.view.animation.OvershootInterpolator;
import android.widget.Button;
import android.widget.ImageButton;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Setting the app up, one task per page: permissions, Accessibility, running in the
 * background, then a summary. Each page follows what the user does in Settings, ticks the
 * task off and moves on by itself. Opened at start until the app can record, and from
 * "Setup and permissions" on the main screen after that.
 */
public class SetupActivity extends Activity {

    /** Set when the app opens this screen by itself at start. */
    static final String EXTRA_FIRST_RUN = "first_run";

    private static final int REQUEST_PERMISSIONS = 1;
    private static final long ADVANCE_DELAY_MS = 700;

    // Pages, in order. PERMISSIONS to BACKGROUND are the numbered steps.
    private static final int WELCOME = 0;
    private static final int PERMISSIONS = 1;
    private static final int SERVICE = 2;
    private static final int BACKGROUND = 3;
    private static final int DONE = 4;
    private static final int STEP_COUNT = 3;

    // Lets Settings scroll to Hearsay in the Accessibility list and highlight it.
    private static final String EXTRA_HIGHLIGHT = ":settings:fragment_args_key";
    private static final String EXTRA_HIGHLIGHT_ARGS = ":settings:show_fragment_args";

    private final Handler handler = new Handler(Looper.getMainLooper());
    private final ArrayDeque<Integer> history = new ArrayDeque<>();
    private final View[] pages = new View[5];
    private int page = -1;

    // Where the user went from step 2, to work out how far they got when they come back.
    private static final int LEFT_FOR_NOTHING = 0;
    private static final int LEFT_FOR_ACCESSIBILITY = 1;
    private static final int LEFT_FOR_APP_INFO = 2;

    // What the phone allows, as last read.
    private boolean permissionsOk;
    private boolean serviceOn;
    private boolean backgroundOk;
    private boolean probablyBlocked;    // Android likely blocks the Accessibility switch

    // Unblocking the switch: 0 = not started, 1 = Android has said no once (so App info now
    // offers "Allow restricted settings"), 2 = back from App info. Android doesn't let apps
    // read this, so it follows where the user went.
    private int unblockStage;
    private int leftFor = LEFT_FOR_NOTHING;
    private boolean restrictedHelp;     // the user tapped "Switch greyed out?"
    private boolean showedRestrictedSteps;
    private boolean askedPermissions;
    private boolean skippedBackground;
    private boolean markArmed;

    private ImageButton back;
    private View progress;
    private final View[] segments = new View[STEP_COUNT];
    private Button primary;
    private Button secondary;

    private View permissionsBadge;
    private final List<PermissionRow> permissionRows = new ArrayList<>();
    private TextView permissionsBlocked;

    private View serviceBadge;
    private View serviceRestricted;
    private LinearLayout serviceSteps;
    private Button serviceHelp;

    private View backgroundBadge;

    private RecordMark doneMark;
    private TextView doneTitle;
    private TextView doneText;
    private Row doneServiceRow;
    private Row donePermissionsRow;
    private Row doneBackgroundRow;

    private final Runnable advance = () -> {
        if (page >= PERMISSIONS && page <= BACKGROUND && isDone(page)) go(nextAfter(page));
    };
    private final Runnable arm = () -> doneMark.setArmed(true, true);

    @Override
    @SuppressWarnings("deprecation") // setDecorFitsSystemWindows: still needed on Android 12–14
    protected void onCreate(Bundle saved) {
        super.onCreate(saved);
        getWindow().setDecorFitsSystemWindows(false);
        setContentView(R.layout.activity_setup);
        findViewById(R.id.root).setOnApplyWindowInsetsListener((v, insets) -> {
            Insets bars = insets.getInsets(
                    WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout());
            v.setPadding(bars.left, bars.top, bars.right, bars.bottom);
            return WindowInsets.CONSUMED;
        });

        pages[WELCOME] = findViewById(R.id.page_welcome);
        pages[PERMISSIONS] = findViewById(R.id.page_permissions);
        pages[SERVICE] = findViewById(R.id.page_service);
        pages[BACKGROUND] = findViewById(R.id.page_background);
        pages[DONE] = findViewById(R.id.page_done);

        back = findViewById(R.id.back);
        progress = findViewById(R.id.progress);
        segments[0] = findViewById(R.id.segment1);
        segments[1] = findViewById(R.id.segment2);
        segments[2] = findViewById(R.id.segment3);
        primary = findViewById(R.id.primary);
        secondary = findViewById(R.id.secondary);
        back.setOnClickListener(v -> goBack());
        primary.setOnClickListener(v -> onPrimary());
        secondary.setOnClickListener(v -> onSecondary());

        // Step 1: permissions
        permissionsBadge = findViewById(R.id.perm_badge);
        LinearLayout rows = findViewById(R.id.perm_rows);
        rows.setClipToOutline(true);
        permissionRows.add(new PermissionRow(rows, Manifest.permission.RECORD_AUDIO, true,
                R.drawable.ic_mic, R.string.perm_mic, R.string.perm_mic_why));
        permissionRows.add(new PermissionRow(rows, Manifest.permission.READ_PHONE_STATE, true,
                R.drawable.ic_phone, R.string.perm_phone, R.string.perm_phone_why));
        permissionRows.add(new PermissionRow(rows, Manifest.permission.READ_CALL_LOG, false,
                R.drawable.ic_history, R.string.perm_call_log, R.string.perm_call_log_why));
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            permissionRows.add(new PermissionRow(rows, Manifest.permission.POST_NOTIFICATIONS, false,
                    R.drawable.ic_notifications, R.string.perm_notifications, R.string.perm_notifications_why));
        }
        permissionsBlocked = findViewById(R.id.perm_blocked);

        // Step 2: Accessibility
        serviceBadge = findViewById(R.id.service_badge);
        serviceRestricted = findViewById(R.id.service_restricted);
        serviceSteps = findViewById(R.id.service_steps);
        serviceHelp = findViewById(R.id.service_help);
        serviceHelp.setOnClickListener(v -> {
            restrictedHelp = true;
            refresh();
        });

        // Step 3: running in the background
        backgroundBadge = findViewById(R.id.background_badge);
        showPhoneSpecificHint();

        // Summary
        doneMark = findViewById(R.id.done_mark);
        doneTitle = findViewById(R.id.done_title);
        doneText = findViewById(R.id.done_text);
        LinearLayout doneRows = findViewById(R.id.done_rows);
        doneRows.setClipToOutline(true);
        donePermissionsRow = new Row(doneRows, R.drawable.ic_mic, R.string.done_permissions);
        doneServiceRow = new Row(doneRows, R.drawable.ic_accessibility, R.string.done_service);
        doneBackgroundRow = new Row(doneRows, R.drawable.ic_battery, R.string.done_background);
        donePermissionsRow.onClick(() -> go(PERMISSIONS));
        doneServiceRow.onClick(() -> go(SERVICE));
        doneBackgroundRow.onClick(() -> go(BACKGROUND));

        readState();
        int start;
        if (saved != null) {
            start = saved.getInt("page", PERMISSIONS);
            int[] previous = saved.getIntArray("history");
            if (previous != null) for (int p : previous) history.addLast(p);
            unblockStage = saved.getInt("unblockStage");
            leftFor = saved.getInt("leftFor");
            restrictedHelp = saved.getBoolean("restrictedHelp");
            showedRestrictedSteps = saved.getBoolean("showedRestrictedSteps");
            askedPermissions = saved.getBoolean("askedPermissions");
            skippedBackground = saved.getBoolean("skippedBackground");
        } else {
            start = firstPage();
        }
        updatePages(false);
        show(start, true, false);
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
    }

    @Override
    protected void onResume() {
        super.onResume();
        SetupState.stopWaitingForService();
        // Back from Settings with the switch still off: on to the next unblocking step.
        if (restrictedSteps() && !SetupState.isServiceEnabled(this)) {
            if (leftFor == LEFT_FOR_ACCESSIBILITY && unblockStage == 0) unblockStage = 1;
            else if (leftFor == LEFT_FOR_APP_INFO && unblockStage == 1) unblockStage = 2;
        }
        leftFor = LEFT_FOR_NOTHING;
        refresh();
    }

    @Override
    protected void onDestroy() {
        handler.removeCallbacksAndMessages(null);
        super.onDestroy();
    }

    @Override
    protected void onSaveInstanceState(Bundle out) {
        super.onSaveInstanceState(out);
        out.putInt("page", page);
        int[] saved = new int[history.size()];
        int i = 0;
        for (int p : history) saved[i++] = p;
        out.putIntArray("history", saved);
        out.putInt("unblockStage", unblockStage);
        out.putInt("leftFor", leftFor);
        out.putBoolean("restrictedHelp", restrictedHelp);
        out.putBoolean("showedRestrictedSteps", showedRestrictedSteps);
        out.putBoolean("askedPermissions", askedPermissions);
        out.putBoolean("skippedBackground", skippedBackground);
    }

    @Override
    @SuppressWarnings("deprecation") // still called for apps that don't opt in to predictive back
    public void onBackPressed() {
        goBack();
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] results) {
        super.onRequestPermissionsResult(requestCode, permissions, results);
        if (requestCode == REQUEST_PERMISSIONS) askedPermissions = true;
        refresh();
    }

    // ---------------------------------------------------------------- state

    private void readState() {
        permissionsOk = SetupState.hasRequiredPermissions(this);
        serviceOn = SetupState.isServiceEnabled(this);
        backgroundOk = SetupState.isBackgroundAllowed(this);
        probablyBlocked = SetupState.isAccessibilityProbablyBlocked(this);
    }

    /** Step 2 shows how to unblock the switch first. */
    private boolean restrictedSteps() {
        return !serviceOn && (probablyBlocked || restrictedHelp);
    }

    /** Reads what the phone allows now, and moves on if that finished the current step. */
    private void refresh() {
        boolean before = page >= 0 && isDone(page);
        readState();
        boolean now = page >= 0 && isDone(page);
        updatePages(true);
        updateChrome();
        if (page == DONE) armMark(true);
        if (!before && now && page >= PERMISSIONS && page <= BACKGROUND) {
            handler.removeCallbacks(advance);
            handler.postDelayed(advance, ADVANCE_DELAY_MS);
        }
    }

    private boolean isDone(int step) {
        switch (step) {
            case PERMISSIONS: return permissionsOk;
            case SERVICE: return serviceOn;
            case BACKGROUND: return backgroundOk;
            default: return false;
        }
    }

    private boolean isReady() {
        return permissionsOk && serviceOn;
    }

    private int firstPage() {
        boolean firstRun = getIntent().getBooleanExtra(EXTRA_FIRST_RUN, false);
        if (firstRun && !permissionsOk && !serviceOn) return WELCOME;
        if (!permissionsOk) return PERMISSIONS;
        if (!serviceOn) return SERVICE;
        return DONE;
    }

    /** The next step that still needs doing, or the summary. */
    private int nextAfter(int from) {
        for (int step = Math.max(from + 1, PERMISSIONS); step <= BACKGROUND; step++) {
            if (step == BACKGROUND && skippedBackground) continue;
            if (!isDone(step)) return step;
        }
        return DONE;
    }

    /** Android has stopped showing the permission prompt, so it has to be done in App info. */
    private boolean permissionsBlocked() {
        if (!askedPermissions || permissionsOk) return false;
        for (PermissionRow row : permissionRows) {
            if (row.required && !SetupState.has(this, row.permission)
                    && !shouldShowRequestPermissionRationale(row.permission)) {
                return true;
            }
        }
        return false;
    }

    // ---------------------------------------------------------------- showing it

    private void updatePages(boolean animate) {
        // Step 1
        setBadge(permissionsBadge, R.drawable.ic_mic, permissionsOk, animate);
        for (PermissionRow row : permissionRows) row.update();
        permissionsBlocked.setVisibility(permissionsBlocked() ? View.VISIBLE : View.GONE);

        // Step 2
        setBadge(serviceBadge, R.drawable.ic_accessibility, serviceOn, animate);
        // Once it's on, keep showing the steps the user followed, all ticked.
        if (restrictedSteps()) showedRestrictedSteps = true;
        boolean restrictedSteps = restrictedSteps() || (serviceOn && showedRestrictedSteps);
        serviceRestricted.setVisibility(restrictedSteps() ? View.VISIBLE : View.GONE);
        serviceSteps.removeAllViews();
        if (restrictedSteps) {
            addInstruction(1, R.string.service_restricted1, serviceOn || unblockStage >= 1, false);
            // At stage 1 the main button goes to App info, so this one isn't needed then.
            addInstruction(2, R.string.service_restricted2, serviceOn || unblockStage >= 2,
                    !serviceOn && unblockStage != 1);
            addInstruction(3, R.string.service_restricted3, serviceOn, false);
        } else {
            addInstruction(1, R.string.service_step1, serviceOn, false);
            addInstruction(2, R.string.service_step2, serviceOn, false);
            addInstruction(3, R.string.service_step3, serviceOn, false);
        }
        serviceHelp.setVisibility(!serviceOn && !restrictedSteps
                && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU ? View.VISIBLE : View.GONE);

        // Step 3
        setBadge(backgroundBadge, R.drawable.ic_battery, backgroundOk, animate);

        // Summary
        boolean ready = isReady();
        doneTitle.setText(ready ? R.string.done_title : R.string.done_title_unfinished);
        doneText.setText(ready ? R.string.done_lead : R.string.done_lead_unfinished);
        pages[DONE].setAccessibilityPaneTitle(doneTitle.getText());
        donePermissionsRow.set(permissionsOk,
                getText(permissionsOk ? R.string.allowed : R.string.done_permissions_off));
        doneServiceRow.set(serviceOn,
                getText(serviceOn ? R.string.done_service_on : R.string.done_service_off));
        doneBackgroundRow.set(backgroundOk,
                getText(backgroundOk ? R.string.allowed : R.string.done_background_off));
    }

    /** Back button, progress and the buttons at the bottom, for the current page. */
    private void updateChrome() {
        boolean step = page >= PERMISSIONS && page <= BACKGROUND;
        progress.setVisibility(step ? View.VISIBLE : View.INVISIBLE);
        for (int i = 0; i < STEP_COUNT; i++) {
            int s = PERMISSIONS + i;
            int color = isDone(s) ? R.color.c_primary
                    : s == page ? R.color.c_outline : R.color.c_outline_variant;
            segments[i].setBackgroundTintList(ColorStateList.valueOf(getColor(color)));
        }
        if (step) {
            progress.setContentDescription(getString(R.string.setup_progress, page, STEP_COUNT));
        }

        boolean canGoBack = !history.isEmpty();
        back.setImageResource(canGoBack ? R.drawable.ic_back : R.drawable.ic_close);
        back.setContentDescription(getString(canGoBack ? R.string.back : R.string.close_setup));

        int main;
        int other = 0;
        switch (page) {
            case WELCOME:
                main = R.string.start_setup;
                break;
            case PERMISSIONS:
                main = permissionsOk ? R.string.next
                        : permissionsBlocked() ? R.string.open_app_info : R.string.allow;
                break;
            case SERVICE:
                main = serviceOn ? R.string.next
                        : restrictedSteps() && unblockStage == 1 ? R.string.open_app_info
                        : R.string.open_accessibility;
                break;
            case BACKGROUND:
                main = backgroundOk ? R.string.next : R.string.allow;
                if (!backgroundOk) other = R.string.skip;
                break;
            default:
                main = R.string.done;
                if (isReady()) other = R.string.test_call;
                break;
        }
        primary.setText(main);
        secondary.setVisibility(other != 0 ? View.VISIBLE : View.INVISIBLE);
        if (other != 0) secondary.setText(other);
    }

    private void go(int target) {
        if (target == page) return;
        handler.removeCallbacks(advance);
        // The summary is where setup ends: Back from there closes it.
        if (target == DONE) history.clear();
        else history.push(page);
        show(target, true, true);
    }

    private void goBack() {
        handler.removeCallbacks(advance);
        if (history.isEmpty()) {
            finish();
        } else {
            show(history.pop(), false, true);
        }
    }

    /** Slides the new page in from the side it comes from. */
    private void show(int target, boolean forward, boolean animate) {
        View from = page >= 0 ? pages[page] : null;
        View to = pages[target];
        page = target;
        updateChrome();
        ((ScrollView) to).scrollTo(0, 0);
        if (target == DONE) armMark(animate);

        boolean slide = animate && from != null && from != to && ValueAnimator.areAnimatorsEnabled();
        for (View p : pages) {
            if (slide && (p == from || p == to)) continue;
            p.animate().cancel();
            p.setAlpha(1f);
            p.setTranslationX(0f);
            p.setVisibility(p == to ? View.VISIBLE : View.GONE);
        }
        if (!slide) return;

        boolean rtl = getResources().getConfiguration().getLayoutDirection() == View.LAYOUT_DIRECTION_RTL;
        float shift = dp(40) * (forward ? 1 : -1) * (rtl ? -1 : 1);
        from.animate().cancel();
        from.animate()
                .alpha(0f)
                .translationX(-shift)
                .setStartDelay(0)
                .setDuration(140)
                .setInterpolator(new AccelerateInterpolator())
                .withEndAction(() -> {
                    if (pages[page] != from) from.setVisibility(View.GONE);
                    from.setAlpha(1f);
                    from.setTranslationX(0f);
                })
                .start();
        to.animate().cancel();
        to.setVisibility(View.VISIBLE);
        to.setAlpha(0f);
        to.setTranslationX(shift);
        to.animate()
                .alpha(1f)
                .translationX(0f)
                .setStartDelay(80)
                .setDuration(260)
                .setInterpolator(new DecelerateInterpolator(1.5f))
                .withEndAction(null)
                .start();
    }

    /** The summary's dot turns red once calls can be recorded. */
    private void armMark(boolean animate) {
        handler.removeCallbacks(arm);
        if (!isReady()) {
            markArmed = false;
            doneMark.setArmed(false, false);
        } else if (!markArmed) {
            markArmed = true;
            if (animate) handler.postDelayed(arm, 350);
            else doneMark.setArmed(true, false);
        }
    }

    private void setBadge(View badge, int icon, boolean done, boolean animate) {
        ImageView image = badge.findViewById(R.id.badge_icon);
        boolean wasDone = Boolean.TRUE.equals(badge.getTag());
        badge.setTag(done);
        image.setImageResource(done ? R.drawable.ic_check : icon);
        image.setImageTintList(ColorStateList.valueOf(
                getColor(done ? R.color.c_on_primary : R.color.c_on_primary_container)));
        badge.setBackgroundResource(done ? R.drawable.bg_badge_done : R.drawable.bg_badge);
        if (animate && done && !wasDone && ValueAnimator.areAnimatorsEnabled()) {
            badge.setScaleX(0.7f);
            badge.setScaleY(0.7f);
            badge.animate().scaleX(1f).scaleY(1f).setStartDelay(0).setDuration(320)
                    .setInterpolator(new OvershootInterpolator(3f)).start();
        }
    }

    private void addInstruction(int number, int text, boolean done, boolean appInfoButton) {
        View view = getLayoutInflater().inflate(R.layout.item_instruction, serviceSteps, false);
        View badge = view.findViewById(R.id.instruction_badge);
        TextView digit = view.findViewById(R.id.instruction_number);
        TextView label = view.findViewById(R.id.instruction_text);
        badge.setBackgroundResource(done ? R.drawable.step_done : R.drawable.step_todo);
        digit.setText(String.format(Locale.getDefault(), "%d", number));
        digit.setVisibility(done ? View.GONE : View.VISIBLE);
        view.findViewById(R.id.instruction_check).setVisibility(done ? View.VISIBLE : View.GONE);
        label.setText(getText(text));
        label.setTextColor(getColor(done ? R.color.c_on_surface_variant : R.color.c_on_surface));
        if (done) label.setStateDescription(getString(R.string.done));
        if (appInfoButton) {
            Button action = view.findViewById(R.id.instruction_action);
            action.setText(R.string.open_app_info);
            action.setVisibility(View.VISIBLE);
            action.setOnClickListener(v -> openAppInfo());
        }
        serviceSteps.addView(view);
    }

    private void showPhoneSpecificHint() {
        String maker = Build.MANUFACTURER.toLowerCase(Locale.ROOT);
        int hint = 0;
        boolean appInfo = false;
        if (maker.contains("xiaomi") || maker.contains("redmi") || maker.contains("poco")) {
            hint = R.string.background_xiaomi;
            appInfo = true;
        } else if (maker.contains("huawei") || maker.contains("honor")) {
            hint = R.string.background_huawei;
        }
        if (hint == 0) return;
        findViewById(R.id.background_extra).setVisibility(View.VISIBLE);
        ((TextView) findViewById(R.id.background_extra_text)).setText(getText(hint));
        if (appInfo) {
            Button button = findViewById(R.id.background_app_info);
            button.setVisibility(View.VISIBLE);
            button.setOnClickListener(v -> openAppInfo());
        }
    }

    // ---------------------------------------------------------------- actions

    private void onPrimary() {
        switch (page) {
            case WELCOME:
                go(nextAfter(WELCOME));
                break;
            case PERMISSIONS:
                if (permissionsOk) go(nextAfter(PERMISSIONS));
                else if (permissionsBlocked()) openAppInfo();
                else askForPermissions();
                break;
            case SERVICE:
                if (serviceOn) go(nextAfter(SERVICE));
                else if (restrictedSteps() && unblockStage == 1) openAppInfo();
                else openAccessibility();
                break;
            case BACKGROUND:
                if (backgroundOk) go(nextAfter(BACKGROUND));
                else askToRunInBackground();
                break;
            default:
                finish();
                break;
        }
    }

    private void onSecondary() {
        if (page == BACKGROUND) {
            skippedBackground = true;
            go(DONE);
        } else if (page == DONE) {
            try {
                startActivity(new Intent(Intent.ACTION_DIAL));
            } catch (ActivityNotFoundException e) {
                // No phone app; nothing to open.
            }
        }
    }

    private void askForPermissions() {
        List<String> missing = new ArrayList<>();
        for (PermissionRow row : permissionRows) {
            if (!SetupState.has(this, row.permission)) missing.add(row.permission);
        }
        if (missing.isEmpty()) {
            refresh();
        } else {
            requestPermissions(missing.toArray(new String[0]), REQUEST_PERMISSIONS);
        }
    }

    private void openAccessibility() {
        Intent intent = new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS);
        String key = new ComponentName(this, RecorderService.class).flattenToString();
        Bundle args = new Bundle();
        args.putString(EXTRA_HIGHLIGHT, key);
        intent.putExtra(EXTRA_HIGHLIGHT, key);
        intent.putExtra(EXTRA_HIGHLIGHT_ARGS, args);
        // RecorderService brings the user back here once it's switched on.
        SetupState.waitForService();
        leftFor = LEFT_FOR_ACCESSIBILITY;
        openSettings(intent);
    }

    private void openAppInfo() {
        if (page == SERVICE) leftFor = LEFT_FOR_APP_INFO;
        openSettings(new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                Uri.fromParts("package", getPackageName(), null)));
    }

    @SuppressLint("BatteryLife") // the app needs it to keep recording calls; it isn't on Google Play
    private void askToRunInBackground() {
        Intent ask = new Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                Uri.fromParts("package", getPackageName(), null));
        try {
            startActivity(ask);
        } catch (ActivityNotFoundException e) {
            openSettings(new Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS));
        }
    }

    private void openSettings(Intent intent) {
        try {
            startActivity(intent);
        } catch (ActivityNotFoundException e) {
            startActivity(new Intent(Settings.ACTION_SETTINGS));
        }
    }

    private int dp(int value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }

    // ---------------------------------------------------------------- rows

    /** A line in a group: icon, title, subtitle, and a tick or an arrow at the end. */
    private final class Row {
        final View view;
        final TextView subtitle;
        final TextView status;
        final View tick;
        final View arrow;

        Row(LinearLayout parent, int icon, int title) {
            view = getLayoutInflater().inflate(R.layout.item_setup_row, parent, false);
            ((ImageView) view.findViewById(R.id.row_icon)).setImageResource(icon);
            ((TextView) view.findViewById(R.id.row_title)).setText(title);
            subtitle = view.findViewById(R.id.row_subtitle);
            status = view.findViewById(R.id.row_status);
            tick = view.findViewById(R.id.row_done);
            arrow = view.findViewById(R.id.row_chevron);
            view.setScreenReaderFocusable(true);
            parent.addView(view);
        }

        void onClick(Runnable action) {
            view.setBackgroundResource(R.drawable.bg_settings_row);
            view.setOnClickListener(v -> action.run());
        }

        /** For the summary: the state goes in the subtitle, then a tick or an arrow. */
        void set(boolean done, CharSequence state) {
            subtitle.setText(state);
            status.setVisibility(View.GONE);
            tick.setVisibility(done ? View.VISIBLE : View.GONE);
            arrow.setVisibility(done ? View.GONE : View.VISIBLE);
        }

        /** For a permission: what it's for in the subtitle, then a tick or "Required"/"Optional". */
        void setStatus(boolean done, CharSequence label) {
            status.setText(label);
            status.setVisibility(done ? View.GONE : View.VISIBLE);
            tick.setVisibility(done ? View.VISIBLE : View.GONE);
            arrow.setVisibility(View.GONE);
            view.setStateDescription(done ? getString(R.string.allowed) : label);
        }
    }

    private final class PermissionRow {
        final String permission;
        final boolean required;
        final Row row;

        PermissionRow(LinearLayout parent, String permission, boolean required,
                      int icon, int title, int why) {
            this.permission = permission;
            this.required = required;
            row = new Row(parent, icon, title);
            row.subtitle.setText(why);
        }

        void update() {
            boolean granted = SetupState.has(SetupActivity.this, permission);
            row.setStatus(granted, getText(required ? R.string.required : R.string.optional));
        }
    }
}
