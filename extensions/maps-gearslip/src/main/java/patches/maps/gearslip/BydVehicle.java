package patches.maps.gearslip;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.database.Cursor;
import android.net.Uri;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.view.View;
import android.widget.TextView;

import java.lang.ref.WeakReference;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Reads the vehicle's state of charge and remaining range from byd-open-remote and hands them to
 * {@link BydEtaText} for the navigation card's status line.
 *
 * <p>The UI path never blocks: {@link #decorate} reads a cache only. The cache is filled by the
 * provider's change broadcast, and an asynchronous query refills it when it goes stale. Data older
 * than {@link #MAX_AGE_MS} is treated as unknown and renders nothing, so a car parked overnight
 * never shows yesterday's range.
 */
public final class BydVehicle {
    private static final String TAG = "BydVehicle";
    public static final String AUTHORITY = "com.bydopenremote.app.vehicle";
    public static final String ACTION_STATUS_CHANGED = "com.bydopenremote.app.action.VEHICLE_STATUS_CHANGED";
    public static final String PERMISSION = "com.bydopenremote.app.permission.READ_VEHICLE";
    /** Built on demand: {@code Uri.parse} is an Android stub and throws in plain JVM tests. */
    static Uri statusUri() {
        return Uri.parse("content://" + AUTHORITY + "/status");
    }
    static final String COLUMN_SOC = "soc";
    static final String COLUMN_RANGE = "range_km";
    static final String COLUMN_TS = "ts";
    static final String COLUMN_UNIT = "distance_unit";
    static final long MAX_AGE_MS = 15L * 60L * 1000L;

    private static final AtomicBoolean ATTACHED = new AtomicBoolean();
    /**
     * TEMPORARY: renders fixed values so the display path can be verified before byd-open-remote
     * publishes the provider. False in every real build; flipped only for a demo APK.
     */
    static boolean DEMO = false;
    private static final ExecutorService QUERIES = Executors.newSingleThreadExecutor(runnable -> {
        Thread thread = new Thread(runnable, "byd-vehicle");
        thread.setDaemon(true);
        return thread;
    });

    private static volatile int soc = -1;
    private static volatile int rangeKm = -1;
    private static volatile long timestamp;
    private static volatile String unit = "km";
    private static volatile long lastQueryAt;
    /** After a missing provider or an empty row, do not retry before this moment. */
    private static volatile long nextQueryAt;
    /** Remaining route distance in kilometres, -1 when the navigation strip could not be read. */
    private static volatile double remainingKm = -1;
    /** Distance driven since the last reading the app could confirm, capped for sanity. */
    private static volatile double travelledKm;
    private static volatile double lastRemainingForTrip = -1;
    private static final double MAX_TRAVELLED_KM = 500d;
    /** Maps' own car surface, set by the projection renderer while a host is attached. */
    private static volatile WeakReference<View> carSurface;

    private BydVehicle() {
    }

    /** The status line with the arrival battery, or the original when nothing fresh is known. */
    public static String decorate(String original) {
        if (!ATTACHED.get()) attach(appContext());
        Context context = appContext();
        if (!showEstimate(context)) return original;
        if (!DEMO && !fresh(timestamp, System.currentTimeMillis())) return original;
        int charge = DEMO ? 62 : soc;
        int range = DEMO ? 310 : rangeKm;
        String rangeUnit = DEMO ? "km" : unit;
        double rangeInKm = BydEtaText.kilometres(range, rangeUnit);
        int arrival = rangeInKm > 0
                ? BydEtaText.arrivalPercent(charge, (int) Math.round(rangeInKm), remainingKm)
                : -1;
        return BydEtaText.withArrival(original, charge, arrival);
    }

    /** Remaining route distance, in kilometres, as last read from the navigation strip. */
    static void setRemainingKm(double value) {
        if (!Double.isFinite(value) || value < 0) return;
        remainingKm = value;
        double previous = lastRemainingForTrip;
        if (previous >= 0 && value <= previous) {
            travelledKm = Math.min(MAX_TRAVELLED_KM, travelledKm + (previous - value));
        } else if (previous >= 0) {
            // Remaining distance grew: a reroute or a new trip. Old progress no longer applies.
            travelledKm = 0;
        }
        lastRemainingForTrip = value;
    }

    /** Distance driven since the last confirmed reading; sent to the app with every refresh. */
    static double travelledKm() {
        return travelledKm;
    }

    /**
     * Maps has no Context at the card binder, and this hook must not depend on a separate startup
     * patch. {@code ActivityThread.currentApplication()} is the process-wide Application.
     */
    static volatile Context contextOverrideForTesting;
    private static final java.util.Map<Object, double[]> PHONE_VM_COORDS =
            java.util.Collections.synchronizedMap(new java.util.WeakHashMap<>());

    private static Context appContext() {
        Context override = contextOverrideForTesting;
        if (override != null) return override;
        try {
            Class<?> thread = Class.forName("android.app.ActivityThread");
            Object application = thread.getMethod("currentApplication").invoke(null);
            return application instanceof Context ? (Context) application : null;
        } catch (Throwable unavailable) {
            return null;
        }
    }

    /** True when {@code ts} is recent enough to show; seconds are tolerated for old payloads. */
    static boolean fresh(long ts, long now) {
        if (ts <= 0) return false;
        long millis = ts < 100_000_000_000L ? ts * 1000L : ts;
        return now - millis <= MAX_AGE_MS;
    }

    /** Validates and caches one reading; out-of-range values are ignored rather than shown. */
    static void onStatus(int socPercent, int rangeKmValue, long ts, String distanceUnit) {
        if (socPercent < -1 || socPercent > 100) return;
        if (rangeKmValue < -1) return;
        if (ts <= 0) return;
        soc = socPercent;
        rangeKm = rangeKmValue;
        timestamp = ts;
        unit = distanceUnit == null || distanceUnit.isEmpty() ? "km" : distanceUnit;
    }

    /** Registers the change receiver once; safe to call from any thread and any number of times. */
    public static void attach(Context context) {
        if (context == null || !ATTACHED.compareAndSet(false, true)) return;
        try {
            Context app = context.getApplicationContext();
            if (app == null) app = context;
            IntentFilter filter = new IntentFilter(ACTION_STATUS_CHANGED);
            if (Build.VERSION.SDK_INT >= 33) app.registerReceiver(RECEIVER, filter, Context.RECEIVER_EXPORTED);
            else app.registerReceiver(RECEIVER, filter);
            if (app instanceof android.app.Application) {
                ((android.app.Application) app).registerActivityLifecycleCallbacks(LIFECYCLE);
            }
            mainHandler = new Handler(Looper.getMainLooper());
            mainHandler.post(TICK);
            // One line that answers "which Maps build am I running?" without guessing.
            Log.i(TAG, "build=" + (DEMO ? "demo" : "real") + " demo=" + DEMO);
            refresh(app);
        } catch (RuntimeException denied) {
            // A missing permission or an unsupported registration must not affect Maps at all.
            Log.w(TAG, "Vehicle status receiver unavailable", denied);
        }
    }

    private static volatile Handler mainHandler;
    private static volatile WeakReference<android.app.Activity> resumed;
    /** The suffix currently painted, so a view Maps repaints can be re-decorated without doubling it. */
    private static volatile String appliedSuffix = "";

    private static final android.app.Application.ActivityLifecycleCallbacks LIFECYCLE =
            new android.app.Application.ActivityLifecycleCallbacks() {
                @Override public void onActivityResumed(android.app.Activity activity) {
                    resumed = new WeakReference<>(activity);
                    if (!DEMO && !installPromptShownThisSession) {
                        Handler handler = mainHandler != null ? mainHandler : new Handler(Looper.getMainLooper());
                        final WeakReference<android.app.Activity> ref = new WeakReference<>(activity);
                        handler.postDelayed(() -> {
                            android.app.Activity current = resumed == null ? null : resumed.get();
                            android.app.Activity target = ref.get();
                            if (target != null && target == current) {
                                maybeShowBydInstallPrompt(target);
                            }
                        }, 1200L);
                    }
                }

                @Override public void onActivityPaused(android.app.Activity activity) {
                    WeakReference<android.app.Activity> current = resumed;
                    if (current != null && current.get() == activity) resumed = null;
                }

                @Override public void onActivityCreated(android.app.Activity activity, android.os.Bundle state) { }

                @Override public void onActivityStarted(android.app.Activity activity) { }

                @Override public void onActivityStopped(android.app.Activity activity) { }

                @Override public void onActivitySaveInstanceState(android.app.Activity activity, android.os.Bundle state) { }

                @Override public void onActivityDestroyed(android.app.Activity activity) { }
            };

    /**
     * The phone's own navigation strip ("18 min" / "15 mi · 4:54 AM") is a plain TextView that Maps
     * rewrites every second, so it is decorated on a timer rather than at a call site. The car UI
     * uses the turn card and needs none of this.
     */
    private static final Runnable TICK = new Runnable() {
        @Override public void run() {
            try {
                WeakReference<android.app.Activity> current = resumed;
                android.app.Activity activity = current == null ? null : current.get();
                if (activity != null) paint(activity);
                WeakReference<View> car = carSurface;
                View surface = car == null ? null : car.get();
                if (surface != null) paintCar(surface);
                maybePoke();
            } catch (RuntimeException ignored) {
                // Never let the decoration affect Maps' own rendering.
            } finally {
                Handler handler = mainHandler;
                // 700 ms: Maps repaints the ETA card on its own schedule, so a slower tick leaves a
                // visible gap where its text wins. The work per tick is a small view-tree walk.
                if (handler != null) handler.postDelayed(this, 700L);
            }
        }
    };

    /** Registers the car surface; the renderer calls this when the host has one. */
    public static void setCarSurface(View surface) {
        carSurface = surface == null ? null : new WeakReference<>(surface);
        paintCar(surface);
    }

    public static void clearCarSurface() {
        carSurface = null;
        lastCarSubApplied = "";
        TextView chip = carChip == null ? null : carChip.get();
        if (chip != null && chip.getParent() instanceof android.view.ViewGroup) {
            ((android.view.ViewGroup) chip.getParent()).removeView(chip);
        }
        carChip = null;
    }

    private static volatile String lastCarSubApplied = "";
    private static volatile WeakReference<TextView> carChip;
    private static final java.util.WeakHashMap<TextView, String> CLIPPED_INLINE = new java.util.WeakHashMap<>();
    private static final java.util.regex.Pattern TIME_PATTERN = java.util.regex.Pattern.compile("[0-9]{1,2}:[0-9]{2}");

    static void paintCar(View root) {
        if (root == null) return;
        if (!showEstimate(root.getContext())) {
            hideChip();
            lastCarSubApplied = "";
            paintCarSearchResults(root, null, null);
            return;
        }
        if (!(root instanceof android.view.ViewGroup)) {
            hideChip();
            return;
        }
        TextView duration = findEtaInBottomCard(root);
        if (duration == null) {
            hideChip();
            paintCarSearchResults(root, null, null);
            return;
        }
        onNavigationFrame(root.getContext());
        double distance = siblingDistanceKm(duration);
        if (distance >= 0) setRemainingKm(distance);
        if (!DEMO && !fresh(timestamp, System.currentTimeMillis())) refresh(root.getContext());
        int level = chargeLevel();
        if (level < 0) {
            hideChip();
            paintCarSearchResults(root, duration, null);
            return;
        }
        CharSequence badge = badgeText(level);
        TextView arrivalLine = findEtaArrivalTimeView(duration);
        String blockedKey = arrivalLine == null ? null : cardWidthKey(root, arrivalLine, badge.toString());
        if (arrivalLine != null
                && !blockedKey.equals(CLIPPED_INLINE.get(arrivalLine))
                && fitsInline(root, arrivalLine, SUFFIX_TAIL + badge)) {
            allowInlineGrowth(root, arrivalLine);
            hideChip();
            lastCarSubApplied = appendInlineBadge(arrivalLine, badge, lastCarSubApplied);
            android.text.Layout layout = arrivalLine.getLayout();
            int innerW = arrivalLine.getWidth() - arrivalLine.getPaddingLeft() - arrivalLine.getPaddingRight();
            if (layout != null && innerW > 0
                    && (layout.getEllipsisCount(0) > 0 || layout.getLineWidth(0) > innerW + 1f)) {
                // Remember that this width+badge clipped so we don't oscillate back and forth.
                CLIPPED_INLINE.put(arrivalLine, blockedKey);
                stripInlineBadge(arrivalLine);
                lastCarSubApplied = "";
                showChip(root, duration, badge);
            }
        } else {
            if (arrivalLine != null) stripInlineBadge(arrivalLine);
            lastCarSubApplied = "";
            showChip(root, duration, badge);
        }
        paintCarSearchResults(root, duration, arrivalLine);
    }

    private static String cardWidthKey(View root, TextView target, String badge) {
        return root.getWidth() + ":" + target.getWidth() + ":" + badge;
    }

    /** Arrival charge only, e.g. "57%". The native automotive card also carries the battery icon. */
    static CharSequence badgeText(int level) {
        return level < 0 ? "" : level + "%";
    }

    /** The Customization screen's "BYD battery estimate" switch. Default on. */
    static boolean showEstimate(Context context) {
        if (showEstimateOverride != null) return showEstimateOverride;
        if (context == null) context = appContext();
        if (context == null) return true;
        try {
            return context.getSharedPreferences(PREFS, android.content.Context.MODE_PRIVATE)
                    .getBoolean(PREF_SHOW_ESTIMATE, true);
        } catch (RuntimeException unreadable) {
            return true;
        }
    }

    private static void allowInlineGrowth(View root, TextView target) {
        target.setMaxWidth(Integer.MAX_VALUE);
        android.view.ViewGroup.LayoutParams lp = target.getLayoutParams();
        if (lp != null && lp.width > 0) {
            lp.width = android.view.ViewGroup.LayoutParams.WRAP_CONTENT;
            target.setLayoutParams(lp);
        }
        if (target.getParent() instanceof View && target.getParent() != root) {
            View parent = (View) target.getParent();
            android.view.ViewGroup.LayoutParams plp = parent.getLayoutParams();
            if (plp != null && plp.width > 0) {
                plp.width = android.view.ViewGroup.LayoutParams.WRAP_CONTENT;
                parent.setLayoutParams(plp);
            }
        }
    }

    private static void showChip(View root, TextView duration, CharSequence badge) {
        TextView chip = ensureChip((android.view.ViewGroup) root, duration);
        if (!android.text.TextUtils.equals(badge, chip.getText())) chip.setText(badge);
        styleChip(chip, duration, root.getResources().getDisplayMetrics().density);
        chip.setVisibility(View.VISIBLE);
        placeChip(chip, duration, root);
    }

    private static boolean fitsInline(View root, TextView target, CharSequence suffix) {
        CharSequence raw = target.getText();
        if (raw == null) return false;
        String text = raw.toString();
        int sep = text.indexOf(SUFFIX_TAIL);
        String base = sep >= 0 ? text.substring(0, sep) : text;
        float needed = target.getPaint().measureText(base + suffix.toString());
        // Walk up to the ETA card container (the widest ancestor narrower than the full car surface)
        // so wrap_content inner rows don't under-report available width.
        View card = target;
        View p = target.getParent() instanceof View ? (View) target.getParent() : null;
        int rootW = root.getWidth();
        for (int i = 0; i < 4 && p != null && p != root; i++) {
            if (p.getWidth() > card.getWidth() && (rootW <= 0 || p.getWidth() < rootW * 0.85f)) {
                card = p;
            }
            p = p.getParent() instanceof View ? (View) p.getParent() : null;
        }
        int[] cardAt = new int[2];
        int[] targetAt = new int[2];
        card.getLocationInWindow(cardAt);
        target.getLocationInWindow(targetAt);
        int leftOffset = Math.max(0, targetAt[0] - cardAt[0]);
        int available = card.getWidth() - leftOffset - card.getPaddingRight() - target.getPaddingLeft() - target.getPaddingRight();
        float marginPx = 24f * target.getResources().getDisplayMetrics().density;
        return available > 0 && needed + marginPx <= available;
    }

    private static void stripInlineBadge(TextView target) {
        CharSequence raw = target.getText();
        if (raw == null) return;
        String text = raw.toString();
        int sep = text.indexOf(SUFFIX_TAIL);
        if (sep < 0) return;
        reapplying = true;
        try {
            target.setText(raw.subSequence(0, sep), TextView.BufferType.SPANNABLE);
        } finally {
            reapplying = false;
        }
    }

    private static final java.util.WeakHashMap<TextView, Boolean> WATCHED = new java.util.WeakHashMap<>();
    private static boolean reapplying;

    private static String appendInlineBadge(TextView target, CharSequence badge, String lastValue) {
        watchInlineTarget(target);
        CharSequence raw = target.getText();
        if (raw == null || raw.length() == 0) return lastValue;
        String text = raw.toString();
        int sep = text.indexOf(SUFFIX_TAIL);
        CharSequence base = sep >= 0 ? raw.subSequence(0, sep) : raw;
        String suffix = SUFFIX_TAIL + badge;
        String line = base.toString() + suffix;
        if (line.equals(text) && line.equals(lastValue)) return lastValue;
        android.text.SpannableStringBuilder ssb = new android.text.SpannableStringBuilder(base);
        ssb.append(SUFFIX_TAIL);
        ssb.append(badge);
        reapplying = true;
        try {
            target.setText(ssb, TextView.BufferType.SPANNABLE);
        } finally {
            reapplying = false;
        }
        return line;
    }

    /** Re-appends the battery suffix synchronously whenever Maps rewrites the TextView, avoiding flicker. */
    private static void watchInlineTarget(final TextView target) {
        if (WATCHED.containsKey(target)) return;
        WATCHED.put(target, Boolean.TRUE);
        target.addTextChangedListener(new android.text.TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) { }
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) { }
            @Override public void afterTextChanged(android.text.Editable s) {
                if (reapplying || s == null || s.length() == 0) return;
                if (s.toString().contains(SUFFIX_TAIL)) return;
                int level = chargeLevel();
                if (level < 0) return;
                CharSequence badge = badgeText(level);
                View root = carSurface == null ? null : carSurface.get();
                if (root != null && !fitsInline(root, target, SUFFIX_TAIL + badge)) return;
                appendInlineBadge(target, badge, "");
            }
        });
    }

    private static TextView findEtaArrivalTimeView(TextView duration) {
        TextView chip = carChip == null ? null : carChip.get();
        View node = duration;
        for (int level = 0; level < 4 && node != null; level++) {
            android.view.ViewParent parent = node.getParent();
            if (!(parent instanceof android.view.ViewGroup)) break;
            TextView found = findTimeTextView((android.view.ViewGroup) parent, duration, chip, 2);
            if (found != null) return found;
            node = (View) parent;
        }
        return null;
    }

    private static TextView findTimeTextView(android.view.ViewGroup group, View duration, View chip, int depth) {
        for (int i = 0; i < group.getChildCount(); i++) {
            View child = group.getChildAt(i);
            if (child == duration || child == chip) continue;
            if (child instanceof TextView && child.isShown()) {
                CharSequence t = ((TextView) child).getText();
                if (t != null) {
                    String s = t.toString();
                    int sep = s.indexOf(SUFFIX_TAIL);
                    String base = sep >= 0 ? s.substring(0, sep) : s;
                    if (TIME_PATTERN.matcher(base).find()) return (TextView) child;
                }
            }
            if (depth > 0 && child instanceof android.view.ViewGroup) {
                TextView found = findTimeTextView((android.view.ViewGroup) child, duration, chip, depth - 1);
                if (found != null) return found;
            }
        }
        return null;
    }

    private static void hideChip() {
        TextView chip = carChip == null ? null : carChip.get();
        if (chip != null) chip.setVisibility(View.GONE);
    }

    private static void styleChip(TextView chip, TextView duration, float density) {
        int cardText = duration.getCurrentTextColor();
        CharSequence durText = duration.getText();
        if (durText instanceof android.text.Spanned) {
            android.text.style.ForegroundColorSpan[] spans = ((android.text.Spanned) durText)
                    .getSpans(0, durText.length(), android.text.style.ForegroundColorSpan.class);
            if (spans != null && spans.length > 0) {
                cardText = spans[0].getForegroundColor();
            }
        }
        double lum = (0.299 * ((cardText >> 16) & 0xFF)
                + 0.587 * ((cardText >> 8) & 0xFF)
                + 0.114 * (cardText & 0xFF)) / 255.0;
        boolean darkCard = lum > 0.5;
        android.graphics.drawable.GradientDrawable bg =
                chip.getBackground() instanceof android.graphics.drawable.GradientDrawable
                        ? (android.graphics.drawable.GradientDrawable) chip.getBackground()
                        : new android.graphics.drawable.GradientDrawable();
        bg.setCornerRadius(999f);
        if (darkCard) {
            bg.setColor(0xE6202124);
            bg.setStroke(Math.max(1, Math.round(density)), 0x33FFFFFF);
        } else {
            bg.setColor(0xF5FFFFFF);
            bg.setStroke(Math.max(1, Math.round(density)), 0x1F000000);
        }
        chip.setTextColor(cardText);
        chip.setBackground(bg);
    }

    private static TextView ensureChip(android.view.ViewGroup root, TextView card) {
        TextView chip = carChip == null ? null : carChip.get();
        float density = root.getResources().getDisplayMetrics().density;
        float textPx = Math.max(card.getTextSize() * 0.62f, 16f * density);
        if (chip != null && chip.getParent() == root) {
            if (Math.abs(chip.getTextSize() - textPx) > 0.5f) chip.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, textPx);
            return chip;
        }
        chip = new TextView(root.getContext());
        chip.setTextColor(card.getCurrentTextColor());
        chip.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, textPx);
        chip.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
        chip.setGravity(android.view.Gravity.CENTER);
        int horizontal = Math.round(textPx * 0.65f), vertical = Math.round(textPx * 0.25f);
        chip.setPadding(horizontal, vertical, horizontal, vertical);
        chip.setElevation(4f * density);
        android.graphics.drawable.GradientDrawable background = new android.graphics.drawable.GradientDrawable();
        background.setCornerRadius(999f);
        chip.setBackground(background);
        try {
            root.addView(chip, new android.view.ViewGroup.LayoutParams(
                    android.view.ViewGroup.LayoutParams.WRAP_CONTENT,
                    android.view.ViewGroup.LayoutParams.WRAP_CONTENT));
        } catch (RuntimeException rejected) {
            Log.w(TAG, "Battery chip could not be added", rejected);
            return chip;
        }
        carChip = new WeakReference<>(chip);
        return chip;
    }

    private static void placeChip(TextView chip, TextView card, View root) {
        try {
            int[] cardAt = new int[2];
            int[] rootAt = new int[2];
            card.getLocationInWindow(cardAt);
            root.getLocationInWindow(rootAt);
            chip.measure(android.view.View.MeasureSpec.UNSPECIFIED, android.view.View.MeasureSpec.UNSPECIFIED);
            float gap = chip.getResources().getDisplayMetrics().density * 10f;
            float x = cardAt[0] - rootAt[0];
            float y = cardAt[1] - rootAt[1] - chip.getMeasuredHeight() - gap;
            chip.setTranslationX(Math.max(0, x));
            chip.setTranslationY(Math.max(0, y));
        } catch (RuntimeException unplaceable) {
            Log.w(TAG, "Battery chip could not be placed", unplaceable);
        }
    }

    static boolean isCarChipVisible() {
        TextView chip = carChip == null ? null : carChip.get();
        return chip != null && chip.getVisibility() == View.VISIBLE;
    }

    private static View findByResourceName(View view, String targetName) {
        if (view == null || targetName == null) return null;
        if (targetName.equals(NativeOccupiedAreas.name(view))) return view;
        if (view instanceof android.view.ViewGroup) {
            android.view.ViewGroup group = (android.view.ViewGroup) view;
            for (int i = 0; i < group.getChildCount(); i++) {
                View found = findByResourceName(group.getChildAt(i), targetName);
                if (found != null) return found;
            }
        }
        return null;
    }

    /**
     * Finds the active-navigation ETA text inside {@code status_card_view} when present, or falls
     * back to the bottom half of the car surface (skipping search/recents lists) for synthetic trees.
     */
    private static TextView findEtaInBottomCard(View root) {
        int height = root.getHeight();
        if (height <= 0) return null;
        View statusCard = findByResourceName(root, "status_card_view");
        if (statusCard != null) {
            if (!statusCard.isShown()) return null;
            return findDurationBelow(statusCard, Integer.MIN_VALUE, false);
        }
        int[] rootAt = new int[2];
        root.getLocationInWindow(rootAt);
        return findDurationBelow(root, rootAt[1] + Math.round(height * 0.55f), true);
    }

    private static TextView findDurationBelow(View view, int minWindowY, boolean skipSearchLists) {
        if (view == null || !view.isShown()) return null;
        if (skipSearchLists && isCarSearchList(view)) return null;
        if (view instanceof TextView) {
            CharSequence text = ((TextView) view).getText();
            if (text != null) {
                String s = text.toString();
                int sep = s.indexOf(SUFFIX_TAIL);
                String base = sep >= 0 ? s.substring(0, sep) : s;
                if (looksLikeDuration(base)) {
                    int[] at = new int[2];
                    view.getLocationInWindow(at);
                    if (at[1] >= minWindowY) return (TextView) view;
                }
            }
        }
        if (view instanceof android.view.ViewGroup) {
            android.view.ViewGroup group = (android.view.ViewGroup) view;
            for (int i = 0; i < group.getChildCount(); i++) {
                TextView found = findDurationBelow(group.getChildAt(i), minWindowY, skipSearchLists);
                if (found != null) return found;
            }
        }
        return null;
    }

    /** A line carrying a route duration ("19 min", "1 hr 12 min") and no charge of ours yet. */
    private static boolean looksLikeDuration(String value) {
        if (value.isEmpty() || value.contains(SUFFIX_TAIL)) return false;
        if (value.length() > 24) return false;
        String lower = value.toLowerCase(java.util.Locale.ROOT);
        if (!(lower.contains("min") || lower.contains("hr") || lower.contains("h "))) return false;
        for (int i = 0; i < lower.length(); i++) if (Character.isDigit(lower.charAt(i))) return true;
        return false;
    }

    private static final String SUFFIX_TAIL = " • ";

    /** How often Maps asks the app for fresher data; the app debounces independently. */
    /** Default refresh interval; the Customization screen ("BYD battery refresh") overrides it. */
    private static final int POKE_DEFAULT_MINUTES = 5;
    private static final String PREFS = "ungoogled_ui";
    private static final String PREF_REFRESH_MINUTES = "byd_refresh_minutes";
    /** Whether the patched storefront shows our arrival estimate at all. */
    private static final String PREF_SHOW_ESTIMATE = "byd_show_estimate";
    /** Null in production; tests pin the toggle without Android prefs. */
    static volatile Boolean showEstimateOverride;
    private static volatile long lastPokeAt;
    /** Last moment Maps showed its navigation UI; a poke is only allowed while this is fresh. */
    private static volatile long lastNavigationAt;

    /**
     * Asks byd-open-remote to refresh from the cloud. Without this the card can show nothing until
     * the app is opened by hand, because its own sync is on a long, user-configurable interval.
     */
    /** Marks navigation active and immediately triggers a fetch when navigation just started. */
    private static void onNavigationFrame(Context context) {
        long now = System.currentTimeMillis();
        boolean justStarted = lastNavigationAt == 0 || now - lastNavigationAt > NAVIGATION_WINDOW_MS;
        lastNavigationAt = now;
        if (justStarted) {
            // Fresh trip: only progress measured after this frame belongs to the next reading.
            travelledKm = 0;
            lastRemainingForTrip = remainingKm;
            poke(context, true);
        }
    }

    private static void maybePoke() {
        poke(appContext(), false);
    }

    private static void poke(Context context, boolean force) {
        if (!showEstimate(context)) return;
        long now = System.currentTimeMillis();
        // Only while navigating: browsing the map must never cost a cloud request.
        if (now - lastNavigationAt > NAVIGATION_WINDOW_MS) return;
        if (context == null) context = appContext();
        if (context == null) return;
        int minutes;
        try {
            minutes = context.getSharedPreferences(PREFS, android.content.Context.MODE_PRIVATE)
                    .getInt(PREF_REFRESH_MINUTES, POKE_DEFAULT_MINUTES);
        } catch (RuntimeException unreadable) {
            minutes = POKE_DEFAULT_MINUTES;
        }
        if (minutes <= 0) return;
        // First poke of a trip (or when navigation just started) is immediate.
        if (!force && lastPokeAt != 0 && now - lastPokeAt < minutes * 60_000L) return;
        lastPokeAt = now;
        final double distance = travelledKm;
        final Context app = context.getApplicationContext() != null
                ? context.getApplicationContext() : context;
        try {
            // Off the UI thread: the call may start byd-open-remote's process on a cold start.
            QUERIES.execute(() -> {
                if (!askForRefresh(app, distance)) return;
                // The app has the gap; a new reading (or its estimate) anchors the next one.
                travelledKm = 0;
                lastRemainingForTrip = remainingKm;
                query(app);
            });
        } catch (RuntimeException rejected) {
            Log.w(TAG, "poke rejected", rejected);
        }
    }

    /**
     * Asks byd-open-remote for a refresh and hands it the distance driven since the last reading.
     * Uses {@code ContentResolver.call}, which identifies the caller on every Android version;
     * the broadcast fallback exists only for app builds that predate the distance extra.
     */
    private static boolean askForRefresh(Context context, double distanceKm) {
        try {
            android.os.Bundle extras = new android.os.Bundle();
            extras.putDouble("distance_km", distanceKm);
            android.os.Bundle reply = context.getContentResolver()
                    .call(statusUri(), "refresh", null, extras);
            if (reply != null && reply.getBoolean("requested", false)) {
                Log.i(TAG, "poke -> " + AUTHORITY_PACKAGE + " distance=" + distanceKm + "km");
                return true;
            }
        } catch (RuntimeException unavailable) {
            Log.w(TAG, "provider call failed, falling back to broadcast", unavailable);
        }
        try {
            android.content.Intent intent = new android.content.Intent(ACTION_REQUEST_REFRESH);
            intent.setPackage(AUTHORITY_PACKAGE);
            context.sendBroadcast(intent);
            Log.i(TAG, "poke (broadcast) -> " + AUTHORITY_PACKAGE);
        } catch (RuntimeException ignored) {
            // A poke is an optimisation; the provider stays the source of truth.
        }
        return false;
    }

    /** How recently the navigation UI must have been seen for a poke to be allowed. */
    private static final long NAVIGATION_WINDOW_MS = 15_000L;
    private static final String ACTION_REQUEST_REFRESH = "com.bydopenremote.app.action.REQUEST_REFRESH";
    private static final String AUTHORITY_PACKAGE = "com.bydopenremote.app";

    /** "15 mi" / "1.2 km" / "350 ft" near the ETA, converted to kilometres; -1 when unreadable. */
    private static double siblingDistanceKm(TextView time) {
        android.view.View node = time;
        // The ETA time and distance are often siblings one row apart, sometimes nested; three
        // levels up covers both without scanning the whole screen.
        for (int level = 0; level < 4 && node != null; level++) {
            android.view.ViewParent parent = node.getParent();
            if (!(parent instanceof android.view.ViewGroup)) break;
            double km = distanceIn((android.view.ViewGroup) parent, time, 2);
            if (km >= 0) return km;
            node = (android.view.View) parent;
        }
        return -1;
    }

    private static double distanceIn(android.view.ViewGroup group, android.view.View time, int depth) {
        for (int i = 0; i < group.getChildCount(); i++) {
            android.view.View child = group.getChildAt(i);
            if (child == time) continue;
            if (child instanceof TextView) {
                CharSequence text = ((TextView) child).getText();
                if (text != null) {
                    java.util.regex.Matcher matcher = DISTANCE.matcher(text.toString());
                    if (matcher.find()) {
                        try {
                            double km = BydEtaText.kilometres(parseDistanceNumber(matcher.group(1)), matcher.group(2));
                            if (km >= 0) return km;
                        } catch (NumberFormatException unreadable) {
                            // Keep looking at the other texts in the row.
                        }
                    }
                }
            }
            if (depth > 0 && child instanceof android.view.ViewGroup) {
                double km = distanceIn((android.view.ViewGroup) child, time, depth - 1);
                if (km >= 0) return km;
            }
        }
        return -1;
    }

    /** Parses "1,397" / "1,397.5" and "1.397" / "1.397,5" (both thousands styles) as well as "5,2" / "5.2". */
    static double parseDistanceNumber(String raw) {
        if (raw.matches("[0-9]{1,3}(?:,[0-9]{3})+(?:\\.[0-9]+)?")) {
            return Double.parseDouble(raw.replace(",", ""));
        }
        if (raw.matches("[0-9]{1,3}(?:\\.[0-9]{3})+(?:,[0-9]+)?")) {
            return Double.parseDouble(raw.replace(".", "").replace(',', '.'));
        }
        return Double.parseDouble(raw.replace(',', '.'));
    }

    /** A distance with its unit, as Maps writes it into the navigation strip. */
    private static final java.util.regex.Pattern DISTANCE = java.util.regex.Pattern.compile(
            "([0-9]+(?:[.,][0-9]{3})*(?:[.,][0-9]+)?)\\s*(mi|km|m|ft|miles|mile|kilometres|kilometers|kilometre|kilometer|feet|foot)\\b",
            java.util.regex.Pattern.CASE_INSENSITIVE);

    /** Stricter distance matcher for search rows (ignores speeds like "50 km/h", "100 M St", "$5M"). */
    private static final java.util.regex.Pattern SEARCH_DISTANCE = java.util.regex.Pattern.compile(
            "(?<![A-Za-z0-9$\u20AC\u00A3#/.])([0-9]+(?:[.,][0-9]{3})*(?:[.,][0-9]+)?)\\s*(km|mi|ft|miles|mile|kilometres|kilometers|kilometre|kilometer|feet|foot|m)\\b(?!/[A-Za-z])",
            java.util.regex.Pattern.CASE_INSENSITIVE);

    private static final double ROAD_DETOUR_FACTOR = 1.25;
    private static final double MAX_SEARCH_DISTANCE_KM = 50_000.0;
    private static final int MAX_PLACE_CACHE = 256;
    private static final java.util.Map<String, double[]> PLACE_COORDS =
            java.util.Collections.synchronizedMap(new java.util.LinkedHashMap<String, double[]>(64, 0.75f, true) {
                @Override protected boolean removeEldestEntry(java.util.Map.Entry<String, double[]> eldest) {
                    return size() > MAX_PLACE_CACHE;
                }
            });
    private static final java.util.Map<String, Double> PLACE_DISTANCES_KM =
            java.util.Collections.synchronizedMap(new java.util.LinkedHashMap<String, Double>(64, 0.75f, true) {
                @Override protected boolean removeEldestEntry(java.util.Map.Entry<String, Double> eldest) {
                    return size() > MAX_PLACE_CACHE;
                }
            });
    private static final String[] CAR_SEARCH_LIST_IDS = {
        "navigation_search_results_list",
        "enroute_search_result_list",
        "destination_input_keyboard_search_results_view",
        "destination_input_recent_place_list_view",
        "destination_input_saved_place_category_list_view",
        "destination_input_list_parent_frame_view",
        "main_suggested_destinations_card",
        "suggested_destinations_list",
        "menu_frame_view",
    };

    private static String normalizePlaceKey(String raw) {
        return raw == null ? "" : raw.trim().toLowerCase(java.util.Locale.ROOT);
    }

    static void recordPlaceCoordinates(String label, double lat, double lng) {
        if (!Double.isFinite(lat) || !Double.isFinite(lng)
                || Math.abs(lat) > 90.0 || Math.abs(lng) > 180.0) {
            return;
        }
        String key = normalizePlaceKey(label);
        if (key.isEmpty()) return;
        PLACE_COORDS.put(key, new double[]{lat, lng});
    }

    static void recordPlaceDistanceKm(String label, double km) {
        if (!Double.isFinite(km) || km < 0.0 || km > MAX_SEARCH_DISTANCE_KM) return;
        String key = normalizePlaceKey(label);
        if (key.isEmpty() || looksLikeDuration(key) || findSearchDistance(key) != null) return;
        PLACE_DISTANCES_KM.put(key, km);
    }

    /** Registers a Maps car place (Lrfz) by reading its j() coordinates and a/b/c labels reflectively. */
    public static void recordCarPlace(Object rfz) {
        if (rfz == null) return;
        try {
            Object latLng = rfz.getClass().getMethod("j").invoke(rfz);
            if (latLng == null) return;
            Object rawLat = readField(latLng, "a");
            Object rawLng = readField(latLng, "b");
            if (!(rawLat instanceof Double) || !(rawLng instanceof Double)) return;
            double lat = (Double) rawLat;
            double lng = (Double) rawLng;
            for (String fieldName : new String[]{"a", "b", "c"}) {
                Object value = readField(rfz, fieldName);
                if (value instanceof String && !((String) value).trim().isEmpty()) {
                    recordPlaceCoordinates((String) value, lat, lng);
                }
            }
        } catch (Exception unavailable) {
            // Place metadata is optional; never disrupt Maps' own place construction.
        }
    }

    /** Registers a phone Recent History ViewModel (Layhz;) by reading c.b.d.h.{c,d} coordinates. */
    public static void recordPhoneRecentPlace(Object viewModel) {
        if (viewModel == null) return;
        try {
            Object entry = readField(viewModel, "c");
            Object proto = entry == null ? null : readField(entry, "b");
            Object detail = proto == null ? null : readField(proto, "d");
            Object latLng = detail == null ? null : readField(detail, "h");
            if (latLng == null) return;
            Object rawLat = readField(latLng, "c");
            Object rawLng = readField(latLng, "d");
            if (!(rawLat instanceof Double) || !(rawLng instanceof Double)) return;
            double lat = (Double) rawLat;
            double lng = (Double) rawLng;
            if (!Double.isFinite(lat) || !Double.isFinite(lng)
                    || Math.abs(lat) > 90.0 || Math.abs(lng) > 180.0
                    || (lat == 0.0 && lng == 0.0)) {
                return;
            }
            PHONE_VM_COORDS.put(viewModel, new double[]{lat, lng});
            Object rawD = readField(viewModel, "d");
            Object rawG = readField(viewModel, "g");
            boolean recorded = false;
            if (rawD instanceof String && !((String) rawD).trim().isEmpty()) {
                recordPlaceCoordinates((String) rawD, lat, lng);
                recorded = true;
            }
            if (rawG instanceof String && !((String) rawG).trim().isEmpty()) {
                recordPlaceCoordinates((String) rawG, lat, lng);
                recorded = true;
            }
            if (!recorded) {
                Object rawH = readField(viewModel, "h");
                if (rawH instanceof CharSequence && rawH.toString().trim().length() > 0) {
                    recordPlaceCoordinates(rawH.toString(), lat, lng);
                }
            }
        } catch (Exception unavailable) {
            // Optional phone place metadata; never disrupt Maps' own ViewModel construction.
        }
    }

    /** Registers a phone Home/Work alias chip ViewModel (Layea;) by reading e.e.{a,b} coordinates. */
    public static void recordPhoneAliasPlace(Object viewModel) {
        if (viewModel == null) return;
        try {
            Object alias = readField(viewModel, "e");
            Object latLng = alias == null ? null : readField(alias, "e");
            if (latLng == null) return;
            Object rawLat = readField(latLng, "a");
            Object rawLng = readField(latLng, "b");
            if (!(rawLat instanceof Double) || !(rawLng instanceof Double)) return;
            double lat = (Double) rawLat;
            double lng = (Double) rawLng;
            if (!Double.isFinite(lat) || !Double.isFinite(lng)
                    || Math.abs(lat) > 90.0 || Math.abs(lng) > 180.0
                    || (lat == 0.0 && lng == 0.0)) {
                return;
            }
            PHONE_VM_COORDS.put(viewModel, new double[]{lat, lng});
            Object rawName = readField(viewModel, "j");
            if (rawName instanceof String && !((String) rawName).trim().isEmpty()) {
                recordPlaceCoordinates((String) rawName, lat, lng);
            }
        } catch (Exception unavailable) {
            // Optional alias metadata; never disrupt Maps' own ViewModel construction.
        }
    }

    private static int socColorForContext(Context context, int level) {
        boolean night = context != null
                && context.getResources() != null
                && context.getResources().getConfiguration() != null
                && (context.getResources().getConfiguration().uiMode
                        & android.content.res.Configuration.UI_MODE_NIGHT_MASK)
                        == android.content.res.Configuration.UI_MODE_NIGHT_YES;
        if (night) return level >= 30 ? 0xFFA8DAB5 : level >= 15 ? 0xFFFDD663 : 0xFFF28B82;
        return level >= 30 ? 0xFF137333 : level >= 15 ? 0xFFB06000 : 0xFFC5221F;
    }

    /** Decorates a phone Recent History row title (Layhz;->j()) with the destination battery. */
    public static CharSequence decoratePhoneRecentTitle(Object viewModel, CharSequence title) {
        if (title == null || title.length() == 0) return title;
        String text = title.toString();
        if (hasBadgeSpan(title) || text.contains(SUFFIX_TAIL)) return title;
        try {
            Context ctx = appContext();
            if (!showEstimate(ctx) || (!DEMO && !fresh(timestamp, System.currentTimeMillis()))) {
                return title;
            }
            int arrival = -1;
            boolean approximate = false;
            Double cachedKm = lookupPlaceDistanceKm(text);
            if (cachedKm != null) {
                arrival = arrivalPercentForDistanceKm(cachedKm);
            }
            if (arrival < 0) {
                double[] coords = viewModel == null ? null : PHONE_VM_COORDS.get(viewModel);
                if (coords == null) coords = lookupPlaceCoordinates(text);
                if (coords != null) {
                    arrival = arrivalPercentForLatLng(ctx, coords[0], coords[1]);
                    approximate = true;
                }
            }
            if (arrival < 0) return title;
            String badge = BydEtaText.formatSearchBattery(arrival, approximate);
            int color = socColorForContext(ctx, arrival);
            android.text.SpannableStringBuilder ssb;
            if (text.trim().length() > 26) {
                String prefix = badge + SUFFIX_TAIL;
                ssb = new android.text.SpannableStringBuilder(prefix);
                ssb.append(title);
                ssb.setSpan(new BatteryBadgeSpan(color), 0, prefix.length(),
                        android.text.Spannable.SPAN_EXCLUSIVE_EXCLUSIVE);
            } else {
                ssb = new android.text.SpannableStringBuilder(title);
                int start = ssb.length();
                ssb.append(SUFFIX_TAIL).append(badge);
                ssb.setSpan(new BatteryBadgeSpan(color), start, ssb.length(),
                        android.text.Spannable.SPAN_EXCLUSIVE_EXCLUSIVE);
            }
            return ssb;
        } catch (RuntimeException ignored) {
            return title;
        }
    }

    /** Decorates a phone Home/Work alias chip subtitle (Layea;->l()) by prepending the battery. */
    public static CharSequence decoratePhoneAliasSubtitle(Object viewModel) {
        if (viewModel == null) return "";
        Object rawSub = readField(viewModel, "k");
        CharSequence subtitle = rawSub instanceof CharSequence ? (CharSequence) rawSub : "";
        try {
            if (hasBadgeSpan(subtitle) || subtitle.toString().contains(SUFFIX_TAIL)) return subtitle;
            Context ctx = appContext();
            if (!showEstimate(ctx) || (!DEMO && !fresh(timestamp, System.currentTimeMillis()))) {
                return subtitle;
            }
            Object rawName = readField(viewModel, "j");
            String aliasName = rawName instanceof String ? (String) rawName : "";
            int arrival = -1;
            boolean approximate = false;
            if (!aliasName.isEmpty()) {
                Double cachedKm = lookupPlaceDistanceKm(aliasName);
                if (cachedKm != null) {
                    arrival = arrivalPercentForDistanceKm(cachedKm);
                }
            }
            if (arrival < 0) {
                double[] coords = PHONE_VM_COORDS.get(viewModel);
                if (coords == null && !aliasName.isEmpty()) {
                    coords = lookupPlaceCoordinates(aliasName);
                }
                if (coords != null) {
                    arrival = arrivalPercentForLatLng(ctx, coords[0], coords[1]);
                    approximate = true;
                }
            }
            if (arrival < 0) return subtitle;
            String badge = BydEtaText.formatSearchBattery(arrival, approximate);
            int color = socColorForContext(ctx, arrival);
            if (subtitle.length() == 0) {
                android.text.SpannableStringBuilder ssb = new android.text.SpannableStringBuilder(badge);
                ssb.setSpan(new BatteryBadgeSpan(color), 0, ssb.length(),
                        android.text.Spannable.SPAN_EXCLUSIVE_EXCLUSIVE);
                return ssb;
            }
            String prefix = badge + SUFFIX_TAIL;
            android.text.SpannableStringBuilder ssb = new android.text.SpannableStringBuilder(prefix);
            ssb.append(subtitle);
            ssb.setSpan(new BatteryBadgeSpan(color), 0, prefix.length(),
                    android.text.Spannable.SPAN_EXCLUSIVE_EXCLUSIVE);
            return ssb;
        } catch (RuntimeException ignored) {
            return subtitle;
        }
    }

    private static Object readField(Object target, String name) {
        for (Class<?> type = target.getClass(); type != null; type = type.getSuperclass()) {
            try {
                java.lang.reflect.Field field = type.getDeclaredField(name);
                field.setAccessible(true);
                return field.get(target);
            } catch (NoSuchFieldException ignored) {
                // Keep walking superclasses.
            } catch (IllegalAccessException | RuntimeException denied) {
                return null;
            }
        }
        return null;
    }

    static double[] lookupPlaceCoordinates(String label) {
        String key = normalizePlaceKey(label);
        if (key.isEmpty()) return null;
        synchronized (PLACE_COORDS) {
            double[] exact = PLACE_COORDS.get(key);
            if (exact != null) return exact;
            String prefix = stripEllipsis(key);
            for (java.util.Map.Entry<String, double[]> entry : PLACE_COORDS.entrySet()) {
                String entryKey = entry.getKey();
                if (prefix != null && prefix.length() >= 4 && entryKey.startsWith(prefix)) {
                    return entry.getValue();
                }
                String keyPrefix = stripEllipsis(entryKey);
                if (keyPrefix != null && keyPrefix.length() >= 4 && key.startsWith(keyPrefix)) {
                    return entry.getValue();
                }
            }
        }
        return null;
    }

    static Double lookupPlaceDistanceKm(String label) {
        String key = normalizePlaceKey(label);
        if (key.isEmpty()) return null;
        synchronized (PLACE_DISTANCES_KM) {
            Double exact = PLACE_DISTANCES_KM.get(key);
            if (exact != null) return exact;
            String prefix = stripEllipsis(key);
            for (java.util.Map.Entry<String, Double> entry : PLACE_DISTANCES_KM.entrySet()) {
                String entryKey = entry.getKey();
                if (prefix != null && prefix.length() >= 4 && entryKey.startsWith(prefix)) {
                    return entry.getValue();
                }
                String keyPrefix = stripEllipsis(entryKey);
                if (keyPrefix != null && keyPrefix.length() >= 4 && key.startsWith(keyPrefix)) {
                    return entry.getValue();
                }
            }
        }
        return null;
    }

    private static String stripEllipsis(String value) {
        if (value.endsWith("...")) return value.substring(0, value.length() - 3).trim();
        if (value.endsWith("\u2026")) return value.substring(0, value.length() - 1).trim();
        return null;
    }
    private static final String[] PHONE_SEARCH_CONTAINER_IDS = {
        "typed_suggest_container",
        "below_search_omnibox_container",
        "search_list_layout",
        "navigation_search_results_list",
        "enroute_search_result_list",
        "suggested_destinations_list",
    };
    private static final String[] PHONE_DIRECTIONS_CONTAINER_IDS = {
        "bottom_sheet_placeholder",
        "expandingscrollview_container",
        "home_bottom_sheet_container",
        "trip_card_trip_summary",
    };
    private static volatile long lastHistoryFileMod = -1L;
    private static volatile long lastSavedFileMod = -1L;
    static final String PREF_INSTALL_PROMPT_DISMISSED = "byd_install_prompt_dismissed";
    static final String BYD_APP_DOWNLOAD_URL = "https://github.com/kennyric/byd-open-remote/releases/latest";
    private static volatile boolean installPromptShownThisSession;
    /** Null in production; tests pin whether byd-open-remote is detected. */
    static volatile Boolean bydAppInstalledOverrideForTesting;
    private static final java.util.WeakHashMap<TextView, Boolean> SEARCH_WATCHED = new java.util.WeakHashMap<>();
    /** Null in production; tests pin the device coordinates without Android location services. */
    static volatile double[] locationOverrideForTesting;

    /** Span marking a badge we injected into a search result TextView so it can be replaced/stripped cleanly. */
    private static final class BatteryBadgeSpan extends android.text.style.ForegroundColorSpan {
        BatteryBadgeSpan(int color) { super(color); }
    }

    static final class DistanceMatch {
        final int start;
        final int end;
        final double km;
        DistanceMatch(int start, int end, double km) {
            this.start = start;
            this.end = end;
            this.km = km;
        }
    }

    /** Finds the first valid distance token in a search result string, or null when none exists. */
    static DistanceMatch findSearchDistance(String text) {
        if (text == null || text.isEmpty()) return null;
        java.util.regex.Matcher matcher = SEARCH_DISTANCE.matcher(text);
        while (matcher.find()) {
            String unitToken = matcher.group(2);
            // Reject uppercase single "M" (e.g. "100 M St", "$5M") while allowing "m", "km", "KM", "mi", "ft".
            if ("M".equals(unitToken)) continue;
            try {
                double km = BydEtaText.kilometres(parseDistanceNumber(matcher.group(1)), unitToken);
                if (km >= 0 && km <= MAX_SEARCH_DISTANCE_KM) {
                    return new DistanceMatch(matcher.start(), matcher.end(), km);
                }
            } catch (NumberFormatException unreadable) {
                // Continue looking for another valid distance in the same string.
            }
        }
        return null;
    }

    /** Distance in kilometres from a search result string, or -1 when unreadable. */
    static double parseSearchDistanceKm(CharSequence text) {
        if (text == null) return -1;
        DistanceMatch match = findSearchDistance(text.toString());
        return match == null ? -1 : match.km;
    }

    /** Estimated arrival charge for a candidate destination distance; does not mutate active trip state. */
    static int arrivalPercentForDistanceKm(double distanceKm) {
        if (!showEstimate(appContext())) return -1;
        if (!DEMO && !fresh(timestamp, System.currentTimeMillis())) return -1;
        if (!Double.isFinite(distanceKm) || distanceKm < 0) return -1;
        int charge = DEMO ? 62 : soc;
        int range = DEMO ? 310 : rangeKm;
        String rangeUnit = DEMO ? "km" : unit;
        double rangeInKm = BydEtaText.kilometres(range, rangeUnit);
        if (rangeInKm <= 0) return -1;
        return BydEtaText.arrivalPercent(charge, (int) Math.round(rangeInKm), distanceKm);
    }

    /** Freshest last-known device location as {lat, lng}, or null when unavailable. */
    static double[] currentLocation(Context context) {
        double[] override = locationOverrideForTesting;
        if (override != null) return override;
        if (context == null) context = appContext();
        if (context == null) return null;
        try {
            Object raw = context.getSystemService(Context.LOCATION_SERVICE);
            if (!(raw instanceof android.location.LocationManager)) return null;
            android.location.LocationManager manager = (android.location.LocationManager) raw;
            java.util.List<String> providers = new java.util.ArrayList<>();
            providers.add(android.location.LocationManager.GPS_PROVIDER);
            if (Build.VERSION.SDK_INT >= 31) providers.add("fused");
            providers.add(android.location.LocationManager.NETWORK_PROVIDER);
            providers.add(android.location.LocationManager.PASSIVE_PROVIDER);
            try {
                java.util.List<String> allProviders = manager.getProviders(false);
                if (allProviders != null) {
                    for (String p : allProviders) {
                        if (p != null && !providers.contains(p)) providers.add(p);
                    }
                }
            } catch (RuntimeException ignored) {
                // Fall back to the standard provider list.
            }
            long now = System.currentTimeMillis();
            android.location.Location bestFresh = null;
            android.location.Location bestAny = null;
            for (String provider : providers) {
                try {
                    android.location.Location loc = manager.getLastKnownLocation(provider);
                    if (loc == null) continue;
                    if (bestAny == null || loc.getTime() > bestAny.getTime()) bestAny = loc;
                    if (now - loc.getTime() <= MAX_AGE_MS) {
                        if (bestFresh == null || loc.getTime() > bestFresh.getTime()) bestFresh = loc;
                    }
                } catch (RuntimeException ignored) {
                    // Provider unavailable or permission denied; try the next one.
                }
            }
            android.location.Location chosen = bestFresh != null ? bestFresh : bestAny;
            if (chosen == null) return null;
            return new double[]{chosen.getLatitude(), chosen.getLongitude()};
        } catch (RuntimeException unavailable) {
            return null;
        }
    }

    /** Approximate arrival charge using straight-line distance × road detour factor; -1 when unavailable. */
    static int arrivalPercentForLatLng(Context context, double destLat, double destLng) {
        double[] origin = currentLocation(context);
        if (origin == null || origin.length < 2) return -1;
        double straightKm = BydEtaText.haversineKm(origin[0], origin[1], destLat, destLng);
        if (straightKm < 0) return -1;
        return arrivalPercentForDistanceKm(straightKm * ROAD_DETOUR_FACTOR);
    }

    /**
     * Decorates one Android Auto SearchTemplate row's secondary text lines with the estimated
     * destination battery percentage. Falls back to coordinates when no text line states a distance.
     */
    static java.util.List<String> decorateSearchRowTexts(
            Context context, java.util.List<String> texts, Double destLat, Double destLng) {
        if (!showEstimate(context)) return texts;
        if (!DEMO && !fresh(timestamp, System.currentTimeMillis())) {
            refresh(context);
            return texts;
        }
        if (texts != null) {
            for (int i = 0; i < texts.size(); i++) {
                String line = texts.get(i);
                DistanceMatch match = findSearchDistance(line);
                if (match == null) continue;
                int arrival = arrivalPercentForDistanceKm(match.km);
                if (arrival < 0) continue;
                String inserted = SUFFIX_TAIL + badgeText(arrival);
                java.util.List<String> copy = new java.util.ArrayList<>(texts);
                copy.set(i, line.substring(0, match.end) + inserted + line.substring(match.end));
                return copy;
            }
        }
        if (destLat != null && destLng != null) {
            int arrival = arrivalPercentForLatLng(context, destLat, destLng);
            if (arrival >= 0) {
                String badge = BydEtaText.formatSearchBattery(arrival, true);
                if (texts == null || texts.isEmpty()) return java.util.Collections.singletonList(badge);
                java.util.List<String> copy = new java.util.ArrayList<>(texts);
                copy.set(0, badge + SUFFIX_TAIL + texts.get(0));
                return copy;
            }
        }
        return texts;
    }

    /** Removes any {@link BatteryBadgeSpan} ranges inserted by this patch, preserving original text and spans. */
    static CharSequence stripBadgeSpans(CharSequence text) {
        if (!(text instanceof android.text.Spanned)) return text;
        android.text.Spanned spanned = (android.text.Spanned) text;
        BatteryBadgeSpan[] spans = spanned.getSpans(0, text.length(), BatteryBadgeSpan.class);
        if (spans == null || spans.length == 0) return text;
        java.util.List<int[]> ranges = new java.util.ArrayList<>(spans.length);
        for (BatteryBadgeSpan span : spans) {
            int start = spanned.getSpanStart(span);
            int end = spanned.getSpanEnd(span);
            if (start >= 0 && end > start) ranges.add(new int[]{start, end});
        }
        if (ranges.isEmpty()) return text;
        ranges.sort((a, b) -> Integer.compare(b[0], a[0]));
        android.text.SpannableStringBuilder ssb = new android.text.SpannableStringBuilder(text);
        int lastStart = ssb.length();
        for (int[] range : ranges) {
            int start = range[0];
            int end = Math.min(range[1], lastStart);
            if (start < end) {
                ssb.delete(start, end);
                lastStart = start;
            }
        }
        return ssb;
    }

    private static boolean isAbsOrRecyclerView(View view) {
        if (view instanceof android.widget.AbsListView || view instanceof android.widget.ScrollView) return true;
        for (Class<?> type = view.getClass(); type != null && type != View.class; type = type.getSuperclass()) {
            String name = type.getName();
            if (name.endsWith("RecyclerView") || name.endsWith("NestedScrollView")) return true;
        }
        return false;
    }

    private static boolean hasOtherMatchingRowMetric(
            android.view.ViewGroup group, View exclude, boolean lookingForDistance) {
        for (int i = 0; i < group.getChildCount(); i++) {
            View child = group.getChildAt(i);
            if (child == exclude || !child.isShown()) continue;
            if (child instanceof TextView
                    && !(child instanceof android.widget.EditText)
                    && !(child instanceof android.widget.Button)) {
                CharSequence cleaned = stripBadgeSpans(((TextView) child).getText());
                if (cleaned != null) {
                    String s = cleaned.toString().trim();
                    if (!s.isEmpty()) {
                        if (lookingForDistance ? findSearchDistance(s) != null : looksLikeDuration(s)) {
                            return true;
                        }
                    }
                }
            } else if (child instanceof android.view.ViewGroup) {
                if (hasOtherMatchingRowMetric((android.view.ViewGroup) child, exclude, lookingForDistance)) {
                    return true;
                }
            }
        }
        return false;
    }

    private static java.util.List<String> collectRowSiblingTexts(TextView tv, boolean lookingForDistance) {
        android.view.View row = null;
        android.view.ViewParent current = tv.getParent();
        for (int level = 0; level < 4 && current instanceof android.view.ViewGroup; level++) {
            android.view.ViewGroup parent = (android.view.ViewGroup) current;
            if (isAbsOrRecyclerView(parent) || isCarSearchList(parent)
                    || hasOtherMatchingRowMetric(parent, tv, lookingForDistance)) {
                break;
            }
            row = parent;
            current = parent.getParent();
        }
        if (!(row instanceof android.view.ViewGroup)) return java.util.Collections.emptyList();
        java.util.List<String> siblings = new java.util.ArrayList<>();
        collectVisibleTexts((android.view.ViewGroup) row, tv, siblings);
        return siblings;
    }

    private static void collectVisibleTexts(
            android.view.ViewGroup group, View exclude, java.util.List<String> out) {
        for (int i = 0; i < group.getChildCount(); i++) {
            View child = group.getChildAt(i);
            if (child == exclude || !child.isShown()) continue;
            if (child instanceof TextView
                    && !(child instanceof android.widget.EditText)
                    && !(child instanceof android.widget.Button)) {
                CharSequence cleaned = stripBadgeSpans(((TextView) child).getText());
                if (cleaned != null) {
                    String s = cleaned.toString().trim();
                    if (!s.isEmpty()) out.add(s);
                }
            } else if (child instanceof android.view.ViewGroup) {
                collectVisibleTexts((android.view.ViewGroup) child, exclude, out);
            }
        }
    }

    private static android.view.ViewGroup findEnclosingNamedContainer(View view, String targetName, int maxLevels) {
        if (view == null || targetName == null) return null;
        android.view.ViewParent current = view.getParent();
        for (int i = 0; i < maxLevels && current instanceof android.view.ViewGroup; i++) {
            android.view.ViewGroup group = (android.view.ViewGroup) current;
            if (targetName.equals(NativeOccupiedAreas.name(group))) return group;
            current = group.getParent();
        }
        return null;
    }

    private static int resolveArrivalForSiblings(
            Context context, java.util.List<String> siblings, boolean[] approxOut) {
        for (String sibling : siblings) {
            if (looksLikeDuration(sibling) || findSearchDistance(sibling) != null) continue;
            Double cachedKm = lookupPlaceDistanceKm(sibling);
            if (cachedKm != null) {
                int candidate = arrivalPercentForDistanceKm(cachedKm);
                if (candidate >= 0) {
                    approxOut[0] = false;
                    return candidate;
                }
            }
            double[] coords = lookupPlaceCoordinates(sibling);
            if (coords != null) {
                int candidate = arrivalPercentForLatLng(context, coords[0], coords[1]);
                if (candidate >= 0) {
                    approxOut[0] = true;
                    return candidate;
                }
            }
        }
        return -1;
    }

    private static int countLines(String value) {
        if (value == null || value.isEmpty()) return 1;
        int lines = 1;
        for (int i = 0; i < value.length(); i++) {
            if (value.charAt(i) == '\n') lines++;
        }
        return lines;
    }

    private static boolean shouldWrapDurationBadge(TextView tv, String baseStr, String badge) {
        int lastNl = baseStr.lastIndexOf('\n');
        String lastLine = lastNl >= 0 ? baseStr.substring(lastNl + 1) : baseStr;
        String candidate = lastLine + SUFFIX_TAIL + badge;
        int innerW = tv.getWidth() - tv.getPaddingLeft() - tv.getPaddingRight();
        android.view.ViewGroup.LayoutParams lp = tv.getLayoutParams();
        boolean hasArrivalTime = TIME_PATTERN.matcher(baseStr).find();
        if (hasArrivalTime) {
            int available = innerW;
            if (lp == null || lp.width == android.view.ViewGroup.LayoutParams.WRAP_CONTENT) {
                View surface = carSurface == null ? null : carSurface.get();
                View root = surface != null && surface.getWidth() > 0 ? surface : tv.getRootView();
                int rootW = root == null ? 0 : root.getWidth();
                View card = null;
                android.view.ViewParent parent = tv.getParent();
                for (int i = 0; i < 3 && parent instanceof android.view.ViewGroup; i++) {
                    android.view.ViewGroup pg = (android.view.ViewGroup) parent;
                    if (isCarSearchList(pg)) break;
                    if (rootW > 0 && pg.getWidth() > rootW * 0.85f) break;
                    if (pg.getWidth() > 0) card = pg;
                    parent = pg.getParent();
                }
                if (card != null) {
                    int[] cardAt = new int[2];
                    int[] tvAt = new int[2];
                    card.getLocationInWindow(cardAt);
                    tv.getLocationInWindow(tvAt);
                    int leftOffset = Math.max(0, tvAt[0] - cardAt[0]);
                    int cardAvailable = card.getWidth() - leftOffset - card.getPaddingRight()
                            - tv.getPaddingLeft() - tv.getPaddingRight();
                    available = Math.max(available, cardAvailable);
                }
            }
            return available > 0 && tv.getPaint().measureText(candidate) > available;
        }
        return lp != null && lp.width > 0 && innerW > 0 && tv.getPaint().measureText(candidate) > innerW;
    }

    /** Appends/updates a coloured destination battery badge after a distance or beneath a duration-only row. */
    static void decorateDistanceTextView(TextView tv, Context context) {
        if (tv == null || tv instanceof android.widget.EditText || !tv.isShown()) return;
        CharSequence raw = tv.getText();
        CharSequence base = stripBadgeSpans(raw);
        boolean hadBadge = base != raw;
        if (!showEstimate(context) || (!DEMO && !fresh(timestamp, System.currentTimeMillis()))) {
            if (hadBadge) {
                reapplying = true;
                try {
                    tv.setText(base, TextView.BufferType.SPANNABLE);
                } finally {
                    reapplying = false;
                }
            }
            return;
        }
        if (base == null || base.length() == 0) {
            if (hadBadge) {
                reapplying = true;
                try {
                    tv.setText("", TextView.BufferType.SPANNABLE);
                } finally {
                    reapplying = false;
                }
            }
            return;
        }
        String baseStr = base.toString();
        DistanceMatch match = findSearchDistance(baseStr);
        if (match == null) {
            if (looksLikeDuration(baseStr)) {
                java.util.List<String> siblings = collectRowSiblingTexts(tv, false);
                boolean[] approxOut = new boolean[1];
                int arrival = resolveArrivalForSiblings(context, siblings, approxOut);
                if (arrival < 0) {
                    android.view.ViewGroup menuFrame = findEnclosingNamedContainer(tv, "menu_frame_view", 10);
                    if (menuFrame != null && !hasOtherMatchingRowMetric(menuFrame, tv, false)) {
                        java.util.List<String> fallbackSiblings = new java.util.ArrayList<>();
                        collectVisibleTexts(menuFrame, tv, fallbackSiblings);
                        arrival = resolveArrivalForSiblings(context, fallbackSiblings, approxOut);
                    }
                }
                boolean approximate = approxOut[0];
                if (arrival >= 0) {
                    String badge = BydEtaText.formatSearchBattery(arrival, approximate);
                    String sep = shouldWrapDurationBadge(tv, baseStr, badge) ? "\n" : SUFFIX_TAIL;
                    String inserted = sep + badge;
                    int color = socColor(tv, arrival);
                    int insertAt = baseStr.length();
                    int spanEnd = insertAt + inserted.length();
                    if (hadBadge && raw instanceof android.text.Spanned) {
                        android.text.Spanned spanned = (android.text.Spanned) raw;
                        BatteryBadgeSpan[] existing = spanned.getSpans(0, raw.length(), BatteryBadgeSpan.class);
                        String expected = baseStr + inserted;
                        if (existing != null && existing.length == 1
                                && existing[0].getForegroundColor() == color
                                && spanned.getSpanStart(existing[0]) == insertAt
                                && spanned.getSpanEnd(existing[0]) == spanEnd
                                && expected.equals(raw.toString())) {
                            watchSearchTarget(tv);
                            return;
                        }
                    }
                    if ("\n".equals(sep)) {
                        int existingLines = countLines(baseStr);
                        if (!hadBadge && tv.getLayout() != null) {
                            existingLines = Math.max(existingLines, tv.getLayout().getLineCount());
                        }
                        int neededLines = Math.max(2, existingLines + 1);
                        int prevMaxLines = tv.getMaxLines();
                        tv.setSingleLine(false);
                        tv.setMaxLines(Math.max(prevMaxLines, neededLines));
                        android.view.ViewGroup.LayoutParams lp = tv.getLayoutParams();
                        if (lp != null && lp.height > 0 && tv.getLineHeight() > 0 && lp.height < tv.getLineHeight() * neededLines) {
                            lp.height = android.view.ViewGroup.LayoutParams.WRAP_CONTENT;
                            tv.setLayoutParams(lp);
                        }
                    }
                    android.text.SpannableStringBuilder ssb = new android.text.SpannableStringBuilder(base);
                    ssb.append(inserted);
                    ssb.setSpan(new BatteryBadgeSpan(color), insertAt, spanEnd, android.text.Spannable.SPAN_EXCLUSIVE_EXCLUSIVE);
                    reapplying = true;
                    try {
                        tv.setText(ssb, TextView.BufferType.SPANNABLE);
                    } finally {
                        reapplying = false;
                    }
                    watchSearchTarget(tv);
                    return;
                }
            }
            if (hadBadge) {
                reapplying = true;
                try {
                    tv.setText(base, TextView.BufferType.SPANNABLE);
                } finally {
                    reapplying = false;
                }
            }
            return;
        }
        // Cache exact road distance for the primary sibling title only so secondary subtitles
        // (e.g. "Bandar Lampung City") never poison unrelated destinations.
        for (String sibling : collectRowSiblingTexts(tv, true)) {
            if (looksLikeDuration(sibling) || findSearchDistance(sibling) != null) continue;
            recordPlaceDistanceKm(sibling, match.km);
            break;
        }
        int arrival = arrivalPercentForDistanceKm(match.km);
        if (arrival < 0) {
            if (hadBadge) {
                reapplying = true;
                try {
                    tv.setText(base, TextView.BufferType.SPANNABLE);
                } finally {
                    reapplying = false;
                }
            }
            return;
        }
        String badge = badgeText(arrival).toString();
        String sep = SUFFIX_TAIL;
        if (baseStr.trim().length() == match.end - match.start && tv.getWidth() > 0) {
            int innerW = tv.getWidth() - tv.getPaddingLeft() - tv.getPaddingRight();
            if (innerW > 0 && tv.getPaint().measureText(baseStr + sep + badge) > innerW) {
                if (tv.getMaxLines() == 1) {
                    tv.setSingleLine(false);
                    tv.setMaxLines(2);
                }
                sep = "\n";
            }
        }
        int insertAt = (match.end < baseStr.length() && baseStr.charAt(match.end) == ')')
                ? match.end + 1 : match.end;
        String inserted = sep + badge;
        int color = socColor(tv, arrival);
        int spanEnd = insertAt + inserted.length();
        if (hadBadge && raw instanceof android.text.Spanned) {
            android.text.Spanned spanned = (android.text.Spanned) raw;
            BatteryBadgeSpan[] existing = spanned.getSpans(0, raw.length(), BatteryBadgeSpan.class);
            String expected = baseStr.substring(0, insertAt) + inserted + baseStr.substring(insertAt);
            if (existing != null && existing.length == 1
                    && existing[0].getForegroundColor() == color
                    && spanned.getSpanStart(existing[0]) == insertAt
                    && spanned.getSpanEnd(existing[0]) == spanEnd
                    && expected.equals(raw.toString())) {
                watchSearchTarget(tv);
                return;
            }
        }
        android.text.SpannableStringBuilder ssb = new android.text.SpannableStringBuilder(base);
        ssb.insert(insertAt, inserted);
        ssb.setSpan(new BatteryBadgeSpan(color), insertAt, spanEnd, android.text.Spannable.SPAN_EXCLUSIVE_EXCLUSIVE);
        reapplying = true;
        try {
            tv.setText(ssb, TextView.BufferType.SPANNABLE);
        } finally {
            reapplying = false;
        }
        watchSearchTarget(tv);
    }

    private static void watchSearchTarget(final TextView target) {
        if (SEARCH_WATCHED.containsKey(target)) return;
        SEARCH_WATCHED.put(target, Boolean.TRUE);
        target.addTextChangedListener(new android.text.TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) { }
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) { }
            @Override public void afterTextChanged(android.text.Editable s) {
                if (reapplying || s == null || s.length() == 0) return;
                BatteryBadgeSpan[] existing = s.getSpans(0, s.length(), BatteryBadgeSpan.class);
                if (existing != null && existing.length > 0) return;
                decorateDistanceTextView(target, target.getContext());
            }
        });
    }

    private static boolean isCarSearchList(View view) {
        String name = NativeOccupiedAreas.name(view);
        if (name != null) {
            for (String id : CAR_SEARCH_LIST_IDS) {
                if (id.equals(name)) return true;
            }
        }
        return ProjectionRenderer.isList(view);
    }

    /** Walks car search/destination lists and decorates every visible distance TextView without touching turn cards or HUD chrome. */
    static void paintCarSearchResults(View root, View excludeDuration, View excludeArrival) {
        if (!(root instanceof android.view.ViewGroup)) return;
        Context context = root.getContext();
        TextView chip = carChip == null ? null : carChip.get();
        if (!showEstimate(context)) {
            stripSearchBadgesInTree(root, excludeDuration, excludeArrival, chip);
            return;
        }
        if (!DEMO && !fresh(timestamp, System.currentTimeMillis())) {
            refresh(context);
            return;
        }
        seedLocalPlaceCoordinates(context);
        walkCarSearch(root, context, excludeDuration, excludeArrival, chip, false);
    }

    private static void stripSearchBadgesInTree(View view, View excludeDuration, View excludeArrival, View chip) {
        if (view == null || view == excludeDuration || view == excludeArrival || view == chip) return;
        if (view instanceof TextView && !(view instanceof android.widget.EditText)) {
            TextView tv = (TextView) view;
            CharSequence raw = tv.getText();
            CharSequence base = stripBadgeSpans(raw);
            if (base != raw) {
                reapplying = true;
                try {
                    tv.setText(base, TextView.BufferType.SPANNABLE);
                } finally {
                    reapplying = false;
                }
            }
            return;
        }
        if (view instanceof android.view.ViewGroup) {
            android.view.ViewGroup group = (android.view.ViewGroup) view;
            for (int i = 0; i < group.getChildCount(); i++) {
                stripSearchBadgesInTree(group.getChildAt(i), excludeDuration, excludeArrival, chip);
            }
        }
    }

    private static void walkCarSearch(
            View view, Context context, View excludeDuration, View excludeArrival, View chip, boolean inSearch) {
        if (view == null || view == excludeDuration || view == excludeArrival || view == chip || !view.isShown()) return;
        if (ProjectionRenderer.isNonListContainer(view)) return;
        if (inSearch) {
            if (view instanceof TextView) {
                decorateDistanceTextView((TextView) view, context);
                return;
            }
            if (view instanceof android.view.ViewGroup) {
                android.view.ViewGroup group = (android.view.ViewGroup) view;
                for (int i = 0; i < group.getChildCount(); i++) {
                    walkCarSearch(group.getChildAt(i), context, excludeDuration, excludeArrival, chip, true);
                }
            }
            return;
        }
        boolean enter = isCarSearchList(view);
        if (view instanceof android.view.ViewGroup) {
            android.view.ViewGroup group = (android.view.ViewGroup) view;
            for (int i = 0; i < group.getChildCount(); i++) {
                walkCarSearch(group.getChildAt(i), context, excludeDuration, excludeArrival, chip, enter);
            }
        }
    }

    static void paint(android.app.Activity activity) {
        paintPhoneNavigation(activity);
        paintPhoneSearchResults(activity);
    }

    private static void paintPhoneNavigation(android.app.Activity activity) {
        if (!showEstimate(activity)) return;
        int id = activity.getResources().getIdentifier(
                "navigation_time_remaining_label", "id", activity.getPackageName());
        if (id == 0) return;
        TextView view = activity.findViewById(id);
        if (view == null) return;
        onNavigationFrame(activity.getApplicationContext());
        CharSequence current = view.getText();
        if (current == null || current.length() == 0) return;
        String text = current.toString();
        if (text.equals(lastApplied)) return;
        double distance = siblingDistanceKm(view);
        if (distance >= 0) setRemainingKm(distance);
        // Self-healing: if the cache is stale (never read, or a grant arrived later), re-query.
        // refresh() is debounced, so ticking once a second cannot flood the provider.
        if (!DEMO && !fresh(timestamp, System.currentTimeMillis())) refresh(activity.getApplicationContext());
        int level = chargeLevel();
        if (level < 0) return;
        // "19 min • 84%": keep Maps' own traffic-colour spans on the duration and append the
        // arrival charge only, matching the native automotive card.
        CharSequence badge = badgeText(level);
        String suffix = " • " + badge;
        String line = text + suffix;
        lastApplied = line;
        android.text.SpannableStringBuilder ssb = new android.text.SpannableStringBuilder(current);
        int start = ssb.length();
        ssb.append(" • ");
        ssb.append(badge);
        ssb.setSpan(new android.text.style.ForegroundColorSpan(socColor(view, level)),
                start, ssb.length(), android.text.Spannable.SPAN_EXCLUSIVE_EXCLUSIVE);
        view.setText(ssb, TextView.BufferType.SPANNABLE);
    }

    /** Reads ungoogled_history.json and ungoogled_saved.json when changed to seed place coordinates. */
    static void seedLocalPlaceCoordinates(Context context) {
        if (context == null) return;
        try {
            java.io.File filesDir = context.getFilesDir();
            if (filesDir == null) return;
            java.io.File historyFile = new java.io.File(filesDir, "ungoogled_history.json");
            if (historyFile.exists()) {
                long mod = historyFile.lastModified();
                if (mod != lastHistoryFileMod) {
                    lastHistoryFileMod = mod;
                    org.json.JSONObject root = new org.json.JSONObject(readFileUtf8(historyFile));
                    org.json.JSONArray places = root.optJSONArray("places");
                    if (places != null) {
                        for (int i = 0; i < places.length(); i++) {
                            recordJsonPlace(places.optJSONObject(i), null);
                        }
                    }
                }
            }
            java.io.File savedFile = new java.io.File(filesDir, "ungoogled_saved.json");
            if (savedFile.exists()) {
                long mod = savedFile.lastModified();
                if (mod != lastSavedFileMod) {
                    lastSavedFileMod = mod;
                    org.json.JSONObject root = new org.json.JSONObject(readFileUtf8(savedFile));
                    org.json.JSONArray places = root.optJSONArray("places");
                    if (places != null) {
                        for (int i = 0; i < places.length(); i++) {
                            recordJsonPlace(places.optJSONObject(i), null);
                        }
                    }
                    recordJsonPlace(root.optJSONObject("home"), "Home");
                    recordJsonPlace(root.optJSONObject("work"), "Work");
                    org.json.JSONArray labels = root.optJSONArray("labels");
                    if (labels != null) {
                        for (int i = 0; i < labels.length(); i++) {
                            org.json.JSONObject entry = labels.optJSONObject(i);
                            if (entry == null) continue;
                            String label = entry.optString("label", "").trim();
                            recordJsonPlace(entry.optJSONObject("place"), label.isEmpty() ? null : label);
                        }
                    }
                }
            }
        } catch (Exception ignored) {
            // Optional local stores; missing or malformed JSON must never affect Maps.
        }
    }

    private static void recordJsonPlace(org.json.JSONObject obj, String alias) {
        if (obj == null) return;
        double lat = obj.optDouble("lat", Double.NaN);
        double lng = obj.optDouble("lng", Double.NaN);
        if (!Double.isFinite(lat) || !Double.isFinite(lng) || (lat == 0.0 && lng == 0.0)) return;
        if (alias != null && !alias.isEmpty()) {
            recordPlaceCoordinates(alias, lat, lng);
        }
        String name = obj.optString("name", "").trim();
        if (!name.isEmpty()) {
            recordPlaceCoordinates(name, lat, lng);
        }
    }

    private static String readFileUtf8(java.io.File file) throws java.io.IOException {
        java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
        try (java.io.FileInputStream in = new java.io.FileInputStream(file)) {
            byte[] buf = new byte[4096];
            int n;
            while ((n = in.read(buf)) >= 0) {
                out.write(buf, 0, n);
            }
        }
        return new String(out.toByteArray(), java.nio.charset.StandardCharsets.UTF_8);
    }

    private static boolean hasBadgeSpan(CharSequence text) {
        if (!(text instanceof android.text.Spanned)) return false;
        BatteryBadgeSpan[] spans = ((android.text.Spanned) text).getSpans(0, text.length(), BatteryBadgeSpan.class);
        return spans != null && spans.length > 0;
    }

    private static int countVisibleTextViews(android.view.ViewGroup group) {
        int count = 0;
        for (int i = 0; i < group.getChildCount(); i++) {
            View child = group.getChildAt(i);
            if (!child.isShown()) continue;
            if (child instanceof TextView
                    && !(child instanceof android.widget.EditText)
                    && !(child instanceof android.widget.Button)) {
                count++;
            } else if (child instanceof android.view.ViewGroup) {
                count += countVisibleTextViews((android.view.ViewGroup) child);
            }
        }
        return count;
    }

    private static boolean isMultiRowContainer(android.view.ViewGroup group) {
        int rowGroups = 0;
        for (int i = 0; i < group.getChildCount(); i++) {
            View child = group.getChildAt(i);
            if (!child.isShown() || !(child instanceof android.view.ViewGroup)) continue;
            android.view.ViewGroup childGroup = (android.view.ViewGroup) child;
            int tvCount = countVisibleTextViews(childGroup);
            if (tvCount == 0) continue;
            if (tvCount == 1 && isSingleMetricGroup(childGroup)) continue;
            rowGroups++;
            if (rowGroups >= 2) return true;
        }
        return false;
    }

    private static boolean isSingleMetricGroup(android.view.ViewGroup group) {
        for (int i = 0; i < group.getChildCount(); i++) {
            View child = group.getChildAt(i);
            if (!child.isShown()) continue;
            if (child instanceof TextView
                    && !(child instanceof android.widget.EditText)
                    && !(child instanceof android.widget.Button)) {
                CharSequence cleaned = stripBadgeSpans(((TextView) child).getText());
                if (cleaned != null) {
                    String s = cleaned.toString().trim();
                    return looksLikeDuration(s) || findSearchDistance(s) != null;
                }
            } else if (child instanceof android.view.ViewGroup) {
                if (isSingleMetricGroup((android.view.ViewGroup) child)) return true;
            }
        }
        return false;
    }

    private static boolean hasOtherBadgeInRow(android.view.ViewGroup group, View exclude) {
        for (int i = 0; i < group.getChildCount(); i++) {
            View child = group.getChildAt(i);
            if (child == exclude || !child.isShown()) continue;
            if (child instanceof TextView
                    && !(child instanceof android.widget.EditText)
                    && !(child instanceof android.widget.Button)) {
                if (hasBadgeSpan(((TextView) child).getText())) return true;
            } else if (child instanceof android.view.ViewGroup) {
                if (hasOtherBadgeInRow((android.view.ViewGroup) child, exclude)) return true;
            }
        }
        return false;
    }

    /** Fallback badge for phone Recent / zero-suggest rows that show only a place title (no km/min). */
    static void decorateTitleTextView(TextView tv, Context context) {
        if (tv == null || tv instanceof android.widget.EditText
                || tv instanceof android.widget.Button || !tv.isShown()) return;
        CharSequence raw = tv.getText();
        CharSequence base = stripBadgeSpans(raw);
        boolean hadBadge = base != raw;
        if (!showEstimate(context) || (!DEMO && !fresh(timestamp, System.currentTimeMillis()))) {
            if (hadBadge && base != null) {
                reapplying = true;
                try {
                    tv.setText(base, TextView.BufferType.SPANNABLE);
                } finally {
                    reapplying = false;
                }
            }
            return;
        }
        if (base == null || base.length() == 0) return;
        String baseStr = base.toString().trim();
        if (baseStr.isEmpty() || baseStr.contains(SUFFIX_TAIL)
                || looksLikeDuration(baseStr) || findSearchDistance(baseStr) != null) {
            return;
        }
        if (!"home".equalsIgnoreCase(baseStr) && !"work".equalsIgnoreCase(baseStr) && baseStr.length() < 4) {
            return;
        }
        String lower = baseStr.toLowerCase(java.util.Locale.ROOT);
        if (lower.startsWith("open") || lower.startsWith("closed")) return;
        android.view.ViewGroup row = null;
        android.view.ViewParent current = tv.getParent();
        for (int level = 0; level < 3 && current instanceof android.view.ViewGroup; level++) {
            android.view.ViewGroup parent = (android.view.ViewGroup) current;
            if (isAbsOrRecyclerView(parent) || isCarSearchList(parent)
                    || countVisibleTextViews(parent) > 4 || isMultiRowContainer(parent)) {
                break;
            }
            row = parent;
            current = parent.getParent();
        }
        if (row != null) {
            if (hasOtherMatchingRowMetric(row, tv, true)
                    || hasOtherMatchingRowMetric(row, tv, false)
                    || hasOtherBadgeInRow(row, tv)) {
                return;
            }
        }
        int arrival = -1;
        boolean approximate = false;
        Double cachedKm = lookupPlaceDistanceKm(baseStr);
        if (cachedKm != null) {
            arrival = arrivalPercentForDistanceKm(cachedKm);
        }
        if (arrival < 0) {
            double[] coords = lookupPlaceCoordinates(baseStr);
            if (coords != null) {
                arrival = arrivalPercentForLatLng(context, coords[0], coords[1]);
                approximate = true;
            }
        }
        if (arrival < 0) return;
        String inserted = SUFFIX_TAIL + BydEtaText.formatSearchBattery(arrival, approximate);
        int color = socColor(tv, arrival);
        int insertAt = base.length();
        int spanEnd = insertAt + inserted.length();
        if (hadBadge && raw instanceof android.text.Spanned) {
            android.text.Spanned spanned = (android.text.Spanned) raw;
            BatteryBadgeSpan[] existing = spanned.getSpans(0, raw.length(), BatteryBadgeSpan.class);
            String expected = base.toString() + inserted;
            if (existing != null && existing.length == 1
                    && existing[0].getForegroundColor() == color
                    && spanned.getSpanStart(existing[0]) == insertAt
                    && spanned.getSpanEnd(existing[0]) == spanEnd
                    && expected.equals(raw.toString())) {
                return;
            }
        }
        android.text.SpannableStringBuilder ssb = new android.text.SpannableStringBuilder(base);
        ssb.append(inserted);
        ssb.setSpan(new BatteryBadgeSpan(color), insertAt, spanEnd, android.text.Spannable.SPAN_EXCLUSIVE_EXCLUSIVE);
        reapplying = true;
        try {
            tv.setText(ssb, TextView.BufferType.SPANNABLE);
        } finally {
            reapplying = false;
        }
    }

    /** Decorates phone search bar autocomplete suggestions and search result lists with destination battery. */
    static void paintPhoneSearchResults(android.app.Activity activity) {
        if (activity == null) return;
        int navLabelId = activity.getResources().getIdentifier(
                "navigation_time_remaining_label", "id", activity.getPackageName());
        View navLabel = navLabelId == 0 ? null : activity.findViewById(navLabelId);
        int omniboxEditId = activity.getResources().getIdentifier(
                "search_omnibox_edit_text", "id", activity.getPackageName());
        View omniboxEdit = omniboxEditId == 0 ? null : activity.findViewById(omniboxEditId);
        int omniboxTextBoxId = activity.getResources().getIdentifier(
                "search_omnibox_text_box", "id", activity.getPackageName());
        View omniboxTextBox = omniboxTextBoxId == 0 ? null : activity.findViewById(omniboxTextBoxId);
        int omniboxContainerId = activity.getResources().getIdentifier(
                "search_omnibox_container", "id", activity.getPackageName());
        View omniboxContainer = omniboxContainerId == 0 ? null : activity.findViewById(omniboxContainerId);
        int fullscreensId = activity.getResources().getIdentifier(
                "fullscreens_group", "id", activity.getPackageName());
        View fullscreens = fullscreensId == 0 ? null : activity.findViewById(fullscreensId);
        View contentRoot = activity.findViewById(android.R.id.content);
        boolean searchBarOpen = (omniboxEdit != null && omniboxEdit.isShown())
                || (omniboxTextBox != null && omniboxTextBox.isShown());
        if (!showEstimate(activity)) {
            if (contentRoot != null) {
                stripSearchBadgesInTree(contentRoot, navLabel, omniboxContainer, null);
                return;
            }
            for (String name : PHONE_SEARCH_CONTAINER_IDS) {
                int id = activity.getResources().getIdentifier(name, "id", activity.getPackageName());
                if (id == 0) continue;
                View container = activity.findViewById(id);
                if (container != null) stripSearchBadgesInTree(container, navLabel, omniboxContainer, null);
            }
            for (String name : PHONE_DIRECTIONS_CONTAINER_IDS) {
                int id = activity.getResources().getIdentifier(name, "id", activity.getPackageName());
                if (id == 0) continue;
                View container = activity.findViewById(id);
                if (container != null) stripSearchBadgesInTree(container, navLabel, omniboxContainer, null);
            }
            if (fullscreens != null) stripSearchBadgesInTree(fullscreens, navLabel, omniboxContainer, null);
            return;
        }
        if (!DEMO && !fresh(timestamp, System.currentTimeMillis())) {
            refresh(activity.getApplicationContext());
            return;
        }
        seedLocalPlaceCoordinates(activity);
        if (searchBarOpen) {
            if (contentRoot != null && contentRoot.isShown()) {
                walkPhoneSearch(contentRoot, activity, navLabel, omniboxContainer, true);
                return;
            }
            for (String name : PHONE_SEARCH_CONTAINER_IDS) {
                int id = activity.getResources().getIdentifier(name, "id", activity.getPackageName());
                if (id == 0) continue;
                View container = activity.findViewById(id);
                if (container == null || !container.isShown()) continue;
                walkPhoneSearch(container, activity, navLabel, omniboxContainer, true);
            }
            if (fullscreens != null && fullscreens.isShown()) {
                walkPhoneSearch(fullscreens, activity, navLabel, omniboxContainer, true);
            }
            return;
        }
        for (String name : PHONE_SEARCH_CONTAINER_IDS) {
            int id = activity.getResources().getIdentifier(name, "id", activity.getPackageName());
            if (id == 0) continue;
            View container = activity.findViewById(id);
            if (container == null || !container.isShown()) continue;
            walkPhoneSearch(container, activity, navLabel, omniboxContainer, false);
        }
        if (contentRoot != null && contentRoot.isShown()) {
            walkPhoneDirections(contentRoot, activity, navLabel, omniboxContainer);
            return;
        }
        for (String name : PHONE_DIRECTIONS_CONTAINER_IDS) {
            int id = activity.getResources().getIdentifier(name, "id", activity.getPackageName());
            if (id == 0) continue;
            View container = activity.findViewById(id);
            if (container == null || !container.isShown()) continue;
            walkPhoneDirections(container, activity, navLabel, omniboxContainer);
        }
    }

    private static void walkPhoneDirections(View view, Context context, View navLabel, View excludeContainer) {
        if (view == null || view == navLabel || view == excludeContainer || !view.isShown()) return;
        if (view instanceof TextView) {
            if (view instanceof android.widget.EditText || view instanceof android.widget.Button) return;
            TextView tv = (TextView) view;
            CharSequence base = stripBadgeSpans(tv.getText());
            if (base != null && findSearchDistance(base.toString()) != null) {
                decorateDistanceTextView(tv, context);
            }
            return;
        }
        if (view instanceof android.view.ViewGroup) {
            android.view.ViewGroup group = (android.view.ViewGroup) view;
            for (int i = 0; i < group.getChildCount(); i++) {
                walkPhoneDirections(group.getChildAt(i), context, navLabel, excludeContainer);
            }
        }
    }

    private static void walkPhoneSearch(
            View view, Context context, View navLabel, View excludeContainer, boolean allowTitleFallback) {
        if (view == null || view == navLabel || view == excludeContainer || !view.isShown()) return;
        if (view instanceof TextView) {
            TextView tv = (TextView) view;
            decorateDistanceTextView(tv, context);
            if (allowTitleFallback && !hasBadgeSpan(tv.getText())) {
                decorateTitleTextView(tv, context);
            }
            return;
        }
        if (view instanceof android.view.ViewGroup) {
            android.view.ViewGroup group = (android.view.ViewGroup) view;
            for (int i = 0; i < group.getChildCount(); i++) {
                walkPhoneSearch(group.getChildAt(i), context, navLabel, excludeContainer, allowTitleFallback);
            }
        }
    }

    static boolean isBydAppInstalled(Context context) {
        Boolean override = bydAppInstalledOverrideForTesting;
        if (override != null) return override;
        if (context == null) return true;
        try {
            android.content.pm.PackageManager pm = context.getPackageManager();
            if (pm == null) return true;
            try {
                return pm.getPackageInfo(AUTHORITY_PACKAGE, 0) != null;
            } catch (android.content.pm.PackageManager.NameNotFoundException missing) {
                return pm.resolveContentProvider(AUTHORITY, 0) != null;
            }
        } catch (RuntimeException unavailable) {
            return true;
        }
    }

    static boolean isInstallPromptDismissed(Context context) {
        if (context == null) return false;
        try {
            return context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                    .getBoolean(PREF_INSTALL_PROMPT_DISMISSED, false);
        } catch (RuntimeException unreadable) {
            return false;
        }
    }

    static void setInstallPromptDismissed(Context context, boolean dismissed) {
        if (context == null) return;
        try {
            context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                    .edit()
                    .putBoolean(PREF_INSTALL_PROMPT_DISMISSED, dismissed)
                    .apply();
        } catch (RuntimeException ignored) {
            // Non-critical preference write.
        }
    }

    /** Prompts the user on startup when BYD Open Remote is missing, unless dismissed. */
    static android.app.AlertDialog maybeShowBydInstallPrompt(android.app.Activity activity) {
        if (activity == null || activity.isFinishing() || activity.isDestroyed()
                || DEMO || installPromptShownThisSession
                || isInstallPromptDismissed(activity)
                || isBydAppInstalled(activity)) {
            return null;
        }
        installPromptShownThisSession = true;
        android.app.AlertDialog.Builder builder;
        try {
            builder = new android.app.AlertDialog.Builder(
                    activity, android.R.style.Theme_DeviceDefault_Dialog_Alert);
        } catch (RuntimeException fallback) {
            builder = new android.app.AlertDialog.Builder(activity);
        }
        android.app.AlertDialog dialog = builder
                .setTitle("BYD Open Remote not installed")
                .setMessage("BYD Open Remote is required to show live BYD battery estimates "
                        + "in Google Maps and Android Auto.\n\nDownload the APK from GitHub:\n"
                        + BYD_APP_DOWNLOAD_URL)
                .setPositiveButton("Download", (d, which) -> {
                    try {
                        activity.startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(BYD_APP_DOWNLOAD_URL)));
                    } catch (RuntimeException ignored) {
                        // No browser installed or intent refused.
                    }
                })
                .setNeutralButton("Never show again", (d, which) -> setInstallPromptDismissed(activity, true))
                .setNegativeButton("Dismiss", (d, which) -> { })
                .create();
        try {
            dialog.show();
        } catch (RuntimeException ignored) {
            return null;
        }
        return dialog;
    }

    private static int socColor(TextView card, int level) {
        int cardText = card.getCurrentTextColor();
        double lum = (0.299 * ((cardText >> 16) & 0xFF)
                + 0.587 * ((cardText >> 8) & 0xFF)
                + 0.114 * (cardText & 0xFF)) / 255.0;
        boolean darkCard = lum > 0.5;
        if (darkCard) return level >= 30 ? 0xFFA8DAB5 : level >= 15 ? 0xFFFDD663 : 0xFFF28B82;
        return level >= 30 ? 0xFF137333 : level >= 15 ? 0xFFB06000 : 0xFFC5221F;
    }

    /** Expected charge on arrival, or the current charge when the distance is unknown; -1 for none. */
    static int chargeLevel() {
        if (!DEMO && !fresh(timestamp, System.currentTimeMillis())) return -1;
        int charge = DEMO ? 62 : soc;
        String rangeUnit = DEMO ? "km" : unit;
        int range = DEMO ? 310 : rangeKm;
        double rangeInKm = BydEtaText.kilometres(range, rangeUnit);
        if (rangeInKm > 0) {
            int arrival = BydEtaText.arrivalPercent(charge, (int) Math.round(rangeInKm), remainingKm);
            if (arrival >= 0) return arrival;
        }
        return charge;
    }

    /** The decorated line we last wrote, so Maps' own repaint can be told apart from ours. */
    private static volatile String lastApplied = "";

    /** Queries the provider off the UI thread; the answer lands in the cache for the next bind. */
    public static void refresh(Context context) {
        if (context == null) return;
        // Hidden estimate: no provider query, so no consumer-triggered cloud refresh either.
        if (!showEstimate(context)) return;
        long now = System.currentTimeMillis();
        if (now < nextQueryAt) return;
        if (now - lastQueryAt < 2000L) return;
        lastQueryAt = now;
        Context app = context.getApplicationContext();
        if (app == null) app = context;
        final Context target = app;
        try {
            QUERIES.execute(() -> query(target));
        } catch (RuntimeException rejected) {
            Log.w(TAG, "Vehicle status query rejected", rejected);
        }
    }

    private static void query(Context context) {
        Cursor cursor = null;
        try {
            cursor = context.getContentResolver().query(statusUri(), null, null, null, null);
            if (cursor == null || !cursor.moveToFirst()) {
                // The app is installed but has no reading yet: retry at the user's interval.
                nextQueryAt = System.currentTimeMillis() + failureBackoffMs(context);
                return;
            }
            onStatus(
                    value(cursor, COLUMN_SOC, -1),
                    value(cursor, COLUMN_RANGE, -1),
                    cursor.getLong(cursor.getColumnIndexOrThrow(COLUMN_TS)),
                    cursor.getString(cursor.getColumnIndexOrThrow(COLUMN_UNIT)));
            nextQueryAt = 0L;
        } catch (RuntimeException unavailable) {
            // No provider, no permission, or a malformed row: keep whatever the broadcast gave us
            // and back off instead of probing every two seconds.
            nextQueryAt = System.currentTimeMillis() + failureBackoffMs(context);
            Log.w(TAG, "Vehicle status unavailable", unavailable);
        } finally {
            if (cursor != null) cursor.close();
        }
    }

    /** Retry a failed/empty read at the Customization refresh interval (default 5 min). */
    static long failureBackoffMs(Context context) {
        int minutes = POKE_DEFAULT_MINUTES;
        try {
            if (context != null) {
                minutes = context.getSharedPreferences(PREFS, android.content.Context.MODE_PRIVATE)
                        .getInt(PREF_REFRESH_MINUTES, POKE_DEFAULT_MINUTES);
            }
        } catch (RuntimeException unreadable) {
            minutes = POKE_DEFAULT_MINUTES;
        }
        if (minutes <= 0) minutes = POKE_DEFAULT_MINUTES;
        return Math.max(60_000L, minutes * 60_000L);
    }

    private static int value(Cursor cursor, String column, int fallback) {
        int index = cursor.getColumnIndex(column);
        return index < 0 || cursor.isNull(index) ? fallback : cursor.getInt(index);
    }

    private static final BroadcastReceiver RECEIVER = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            refresh(context);
        }
    };

    /** Clears the cache; used by tests and when the feature is switched off. */
    static void reset() {
        soc = -1;
        rangeKm = -1;
        timestamp = 0;
        unit = "km";
        lastQueryAt = 0;
        nextQueryAt = 0;
        remainingKm = -1;
        travelledKm = 0;
        lastRemainingForTrip = -1;
        showEstimateOverride = null;
        locationOverrideForTesting = null;
        contextOverrideForTesting = null;
        installPromptShownThisSession = false;
        bydAppInstalledOverrideForTesting = null;
        lastHistoryFileMod = -1L;
        lastSavedFileMod = -1L;
        PLACE_COORDS.clear();
        PLACE_DISTANCES_KM.clear();
        PHONE_VM_COORDS.clear();
    }

    /** Tests pin the toggle without Android prefs. */
    static void setShowEstimateForTesting(Boolean value) {
        showEstimateOverride = value;
    }
}
