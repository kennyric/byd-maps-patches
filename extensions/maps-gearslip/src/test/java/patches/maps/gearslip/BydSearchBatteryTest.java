package patches.maps.gearslip;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.robolectric.Shadows.shadowOf;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.content.ContextWrapper;
import android.content.Intent;
import android.content.res.Resources;
import android.os.Looper;
import android.view.View;
import android.widget.Button;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.GraphicsMode;

import java.io.File;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

@RunWith(RobolectricTestRunner.class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = 32)
public final class BydSearchBatteryTest {

    private Context context;

    @Before
    public void setUp() {
        BydVehicle.reset();
        BydVehicle.DEMO = false;
        BydVehicle.setShowEstimateForTesting(true);
        // 62% with 310 km range => 5 km per 1%.
        BydVehicle.onStatus(62, 310, System.currentTimeMillis(), "km");
        context = Robolectric.buildActivity(Activity.class).setup().get();
    }

    @After
    public void tearDown() {
        shadowOf(Looper.getMainLooper()).idle();
        BydVehicle.clearCarSurface();
        if (context != null) {
            new File(context.getFilesDir(), "ungoogled_history.json").delete();
            new File(context.getFilesDir(), "ungoogled_saved.json").delete();
            BydVehicle.setInstallPromptDismissed(context, false);
        }
        BydVehicle.reset();
    }

    @Test
    public void parsesValidSearchDistancesAndRejectsNonDistances() {
        assertEquals(4.2, BydVehicle.parseSearchDistanceKm("4.2 km"), 0.001);
        assertEquals(0.85, BydVehicle.parseSearchDistanceKm("850 m"), 0.001);
        assertEquals(4.9889664, BydVehicle.parseSearchDistanceKm("3.1 mi"), 0.001);
        assertEquals(1250.0, BydVehicle.parseSearchDistanceKm("1,250 km"), 0.001);
        assertEquals(5.2, BydVehicle.parseSearchDistanceKm("5.2 km · Jl. Sudirman"), 0.001);

        assertEquals(-1, BydVehicle.parseSearchDistanceKm("50 km/h"), 0.001);
        assertEquals(-1, BydVehicle.parseSearchDistanceKm("100 M St"), 0.001);
        assertEquals(-1, BydVehicle.parseSearchDistanceKm("$5M"), 0.001);
        assertEquals(-1, BydVehicle.parseSearchDistanceKm("12 min"), 0.001);
    }

    @Test
    public void decoratesAllFiveSearchTemplateRowsWithDistinctPercentages() {
        List<List<String>> rows = Arrays.asList(
                Collections.singletonList("2.5 km · Near"),
                Collections.singletonList("15 km · City"),
                Collections.singletonList("42 km · Mall"),
                Collections.singletonList("110 km · Airport"),
                Collections.singletonList("350 km · Far")
        );
        List<String> expected = Arrays.asList(
                "2.5 km • 62% · Near",
                "15 km • 59% · City",
                "42 km • 54% · Mall",
                "110 km • 40% · Airport",
                "350 km • 0% · Far"
        );
        for (int i = 0; i < rows.size(); i++) {
            List<String> decorated = BydVehicle.decorateSearchRowTexts(context, rows.get(i), null, null);
            assertEquals(expected.get(i), decorated.get(0));
        }
        assertEquals(0.0, BydVehicle.travelledKm(), 0.0001);
    }

    @Test
    public void autocompleteSuggestionWithoutDistanceFallsBackToCoordinates() {
        BydVehicle.locationOverrideForTesting = new double[]{0.0, 0.0};
        // ~0.135 deg latitude ≈ 15 km straight line; × 1.25 detour ≈ 18.75 km => ~58%
        double destLat = 15.0 / 111.195;
        List<String> decorated = BydVehicle.decorateSearchRowTexts(
                context, Collections.singletonList("Jl. Sudirman, Jakarta"), destLat, 0.0);
        assertTrue("Expected battery prefix without tilde, got: " + decorated.get(0),
                decorated.get(0).matches("[0-9]+% • Jl\\. Sudirman, Jakarta"));
        assertTrue(decorated.get(0).startsWith("58% • "));
    }

    @Test
    public void disabledOrStaleEstimateLeavesSearchRowsUntouched() {
        List<String> row = Collections.singletonList("15 km · City");
        BydVehicle.setShowEstimateForTesting(false);
        assertEquals(row, BydVehicle.decorateSearchRowTexts(context, row, null, null));

        BydVehicle.setShowEstimateForTesting(true);
        BydVehicle.reset();
        BydVehicle.setShowEstimateForTesting(true);
        BydVehicle.onStatus(62, 310, System.currentTimeMillis() - BydVehicle.MAX_AGE_MS - 10_000L, "km");
        assertEquals(row, BydVehicle.decorateSearchRowTexts(context, row, null, null));
    }

    @Test
    public void carSurfaceDecoratesAllFiveSearchResultsAndSkipsTurnCard() {
        Activity activity = Robolectric.buildActivity(Activity.class).setup().get();
        Map<Integer, String> names = new HashMap<>();
        int navId = 0x7f990401;
        int listId = 0x7f990402;
        names.put(navId, "nav_card_view");
        names.put(listId, "navigation_search_results_list");
        Resources orig = activity.getResources();
        Resources res = new Resources(activity.getAssets(), orig.getDisplayMetrics(), orig.getConfiguration()) {
            @Override public String getResourceEntryName(int id) {
                return names.containsKey(id) ? names.get(id) : super.getResourceEntryName(id);
            }
        };
        Context wrapped = new ContextWrapper(activity) {
            @Override public Resources getResources() { return res; }
        };

        FrameLayout root = new FrameLayout(wrapped);
        LinearLayout navCard = new LinearLayout(wrapped);
        navCard.setId(navId);
        TextView turnStepDistance = new TextView(wrapped);
        turnStepDistance.setText("200 m");
        navCard.addView(turnStepDistance);
        root.addView(navCard);

        LinearLayout results = new LinearLayout(wrapped);
        results.setId(listId);
        results.setOrientation(LinearLayout.VERTICAL);
        String[] distances = {"5 km", "15 km", "50 km", "120 km", "350 km"};
        String[] firstPass = {"5 km • 61%", "15 km • 59%", "50 km • 52%", "120 km • 38%", "350 km • 0%"};
        TextView[] rowViews = new TextView[distances.length];
        for (int i = 0; i < distances.length; i++) {
            TextView tv = new TextView(wrapped);
            tv.setText(distances[i]);
            results.addView(tv);
            rowViews[i] = tv;
        }
        root.addView(results);
        activity.setContentView(root, new FrameLayout.LayoutParams(1200, 600));
        root.measure(
                View.MeasureSpec.makeMeasureSpec(1200, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(600, View.MeasureSpec.EXACTLY));
        root.layout(0, 0, 1200, 600);
        shadowOf(Looper.getMainLooper()).idle();

        BydVehicle.paintCar(root);
        for (int i = 0; i < rowViews.length; i++) {
            assertEquals(firstPass[i], rowViews[i].getText().toString());
        }
        assertEquals("Turn card step distance must never be decorated", "200 m", turnStepDistance.getText().toString());
        assertEquals("Search results must not affect trip progress", 0.0, BydVehicle.travelledKm(), 0.0001);

        // Second pass must not double the badge.
        BydVehicle.paintCar(root);
        for (int i = 0; i < rowViews.length; i++) {
            assertEquals(firstPass[i], rowViews[i].getText().toString());
        }

        // Updating vehicle status cleanly replaces every badge.
        BydVehicle.onStatus(50, 250, System.currentTimeMillis(), "km");
        BydVehicle.paintCar(root);
        String[] updatedPass = {"5 km • 49%", "15 km • 47%", "50 km • 40%", "120 km • 26%", "350 km • 0%"};
        for (int i = 0; i < rowViews.length; i++) {
            assertEquals(updatedPass[i], rowViews[i].getText().toString());
        }

        // Turning off the estimate strips all search badges cleanly.
        BydVehicle.setShowEstimateForTesting(false);
        BydVehicle.paintCar(root);
        for (int i = 0; i < rowViews.length; i++) {
            assertEquals(distances[i], rowViews[i].getText().toString());
        }
    }

    @Test
    public void phoneSearchBarDecoratesFiveResultsSkipsEditTextAndWrapsNarrowColumn() {
        Activity activity = Robolectric.buildActivity(Activity.class).setup().get();
        FrameLayout container = new FrameLayout(activity);
        LinearLayout list = new LinearLayout(activity);
        list.setOrientation(LinearLayout.VERTICAL);

        EditText searchBox = new EditText(activity);
        searchBox.setText("15 km");
        list.addView(searchBox);

        String[] distances = {"5 km", "15 km", "50 km", "120 km", "350 km"};
        String[] expected = {"5 km • 61%", "15 km • 59%", "50 km • 52%", "120 km • 38%", "350 km • 0%"};
        TextView[] rowViews = new TextView[distances.length];
        for (int i = 0; i < distances.length; i++) {
            TextView tv = new TextView(activity);
            tv.setText(distances[i]);
            list.addView(tv);
            rowViews[i] = tv;
        }
        container.addView(list);
        activity.setContentView(container, new FrameLayout.LayoutParams(600, 800));
        container.measure(
                View.MeasureSpec.makeMeasureSpec(600, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(800, View.MeasureSpec.EXACTLY));
        container.layout(0, 0, 600, 800);
        shadowOf(Looper.getMainLooper()).idle();

        for (TextView tv : rowViews) {
            BydVehicle.decorateDistanceTextView(tv, activity);
        }
        BydVehicle.decorateDistanceTextView(searchBox, activity);

        assertEquals("EditText must stay untouched", "15 km", searchBox.getText().toString());
        for (int i = 0; i < rowViews.length; i++) {
            assertEquals(expected[i], rowViews[i].getText().toString());
        }

        // Narrow standalone distance column wraps onto 2 lines when inline text does not fit.
        TextView narrow = new TextView(activity);
        narrow.setSingleLine(true);
        narrow.setText("15 km");
        list.addView(narrow, new LinearLayout.LayoutParams(60, 80));
        narrow.measure(
                View.MeasureSpec.makeMeasureSpec(60, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(80, View.MeasureSpec.EXACTLY));
        narrow.layout(0, 0, 60, 80);
        narrow.getPaint().setTextSize(30f);
        float measured = narrow.getPaint().measureText("15 km • 59%");
        assertTrue("Expected narrow column to overflow 60px, measured=" + measured, measured > 60f);
        BydVehicle.decorateDistanceTextView(narrow, activity);
        assertEquals("15 km\n59%", narrow.getText().toString());
        assertFalse(narrow.getMaxLines() == 1);
    }

    public static final class FakeLatLng {
        public final double a;
        public final double b;
        public FakeLatLng(double lat, double lng) { this.a = lat; this.b = lng; }
    }

    public static final class FakeRfz {
        public final String a;
        public final String b;
        public final String c;
        private final FakeLatLng coords;
        public FakeRfz(String a, String b, String c, double lat, double lng) {
            this.a = a; this.b = b; this.c = c; this.coords = new FakeLatLng(lat, lng);
        }
        public FakeLatLng j() { return coords; }
    }

    @Test
    public void recentTabShowsBatteryOnDurationOnlyRowsAndNeverFloatsMisplacedChip() {
        BydVehicle.locationOverrideForTesting = new double[]{0.0, 0.0};
        Activity activity = Robolectric.buildActivity(Activity.class).setup().get();
        Map<Integer, String> names = new HashMap<>();
        int statusId = 0x7f990601;
        int listId = 0x7f990602;
        names.put(statusId, "status_card_view");
        names.put(listId, "destination_input_recent_place_list_view");
        Resources orig = activity.getResources();
        Resources res = new Resources(activity.getAssets(), orig.getDisplayMetrics(), orig.getConfiguration()) {
            @Override public String getResourceEntryName(int id) {
                return names.containsKey(id) ? names.get(id) : super.getResourceEntryName(id);
            }
        };
        Context wrapped = new ContextWrapper(activity) {
            @Override public Resources getResources() { return res; }
        };

        FrameLayout root = new FrameLayout(wrapped);
        FrameLayout statusCard = new FrameLayout(wrapped);
        statusCard.setId(statusId);
        statusCard.setVisibility(View.GONE);
        TextView hiddenEta = new TextView(wrapped);
        hiddenEta.setText("19 min");
        statusCard.addView(hiddenEta);
        root.addView(statusCard);

        LinearLayout recentList = new LinearLayout(wrapped);
        recentList.setId(listId);
        recentList.setOrientation(LinearLayout.VERTICAL);

        String[][] rows = {
            {"Work", "Gereja Kristen Tritunggal", "27 min", "40"},
            {"Mall Boemi Kedaton", "Jalan Teuku Umar", "21 min", "25"},
            {"Mall Kartini", "Jalan Kartini", "22 min", "30"},
            {"Campang Raya, Bandar Lampung City, Lampung", "", "1 min", "2"},
            {"Bakmi B2 ko Gendut", "Jalan Wage Rudolf Supratman", "24 min", "35"},
        };
        TextView[] durations = new TextView[rows.length];
        for (int i = 0; i < rows.length; i++) {
            double km = Double.parseDouble(rows[i][3]);
            // Use straight-line distance divided by 1.25 detour factor so arrival is exact.
            double lat = (km / 1.25) / 111.195;
            BydVehicle.recordCarPlace(new FakeRfz(rows[i][0], rows[i][1], "", lat, 0.0));

            LinearLayout row = new LinearLayout(wrapped);
            row.setOrientation(LinearLayout.HORIZONTAL);
            LinearLayout labels = new LinearLayout(wrapped);
            labels.setOrientation(LinearLayout.VERTICAL);
            TextView title = new TextView(wrapped);
            title.setText(rows[i][0]);
            labels.addView(title);
            if (!rows[i][1].isEmpty()) {
                TextView sub = new TextView(wrapped);
                sub.setText(rows[i][1]);
                labels.addView(sub);
            }
            TextView dur = new TextView(wrapped);
            dur.setSingleLine(true);
            dur.setMaxLines(1);
            dur.setText(rows[i][2]);
            row.addView(labels, new LinearLayout.LayoutParams(500, 120));
            row.addView(dur, new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT, 120));
            recentList.addView(row, new LinearLayout.LayoutParams(620, 120));
            durations[i] = dur;
        }
        root.addView(recentList, new FrameLayout.LayoutParams(620, 600));
        activity.setContentView(root, new FrameLayout.LayoutParams(1200, 600));
        root.measure(
                View.MeasureSpec.makeMeasureSpec(1200, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(600, View.MeasureSpec.EXACTLY));
        root.layout(0, 0, 1200, 600);
        shadowOf(Looper.getMainLooper()).idle();

        BydVehicle.paintCar(root);
        assertFalse("Misplaced floating battery chip must never appear on Recent screen", BydVehicle.isCarChipVisible());
        for (int i = 0; i < durations.length; i++) {
            String rendered = durations[i].getText().toString();
            assertTrue("Expected inline duration + bullet + XX% for " + rows[i][0] + ", got: " + rendered,
                    rendered.matches(rows[i][2] + " • [0-9]+%"));
            assertEquals("Recent row duration must stay single-line for " + rows[i][0],
                    1, durations[i].getMaxLines());
        }
        assertEquals("62% with 310km => 40km costs 8% => 54%", "27 min • 54%", durations[0].getText().toString());
        assertEquals("62% with 310km => 2km costs ~0% => 62%", "1 min • 62%", durations[3].getText().toString());
        assertEquals(0.0, BydVehicle.travelledKm(), 0.0001);

        // When navigation status_card_view becomes visible, the ETA badge still renders.
        statusCard.setVisibility(View.VISIBLE);
        root.layout(0, 0, 1200, 600);
        BydVehicle.paintCar(root);
        assertTrue("Expected car chip when status_card_view is visible", BydVehicle.isCarChipVisible());
    }

    @Test
    public void recordCarPlaceIndexesAllLabelsFromRfz() {
        FakeRfz place = new FakeRfz("Work", "Jl. Sudirman", "Bandar Lampung", -5.42, 105.26);
        BydVehicle.recordCarPlace(place);
        assertEquals(-5.42, BydVehicle.lookupPlaceCoordinates("work")[0], 0.0001);
        assertEquals(105.26, BydVehicle.lookupPlaceCoordinates("jl. sudirman")[1], 0.0001);
        assertEquals(-5.42, BydVehicle.lookupPlaceCoordinates("bandar lampung")[0], 0.0001);
        assertEquals(-5.42, BydVehicle.lookupPlaceCoordinates("Jl. Sudirm...")[0], 0.0001);
    }

    @Test
    public void routePreviewCardUsesPlaceTitleNotPoisonedCityOrButtonDistance() {
        BydVehicle.locationOverrideForTesting = new double[]{0.0, 0.0};
        // 40 km road equivalent => ~54% at 62% / 310 km.
        double lat = (40.0 / 1.25) / 111.195;
        BydVehicle.recordCarPlace(new FakeRfz("Work", "Bandar Lampung City", "", lat, 0.0));

        Activity activity = Robolectric.buildActivity(Activity.class).setup().get();
        Map<Integer, String> names = new HashMap<>();
        int menuFrameId = 0x7f990701;
        names.put(menuFrameId, "menu_frame_view");
        Resources orig = activity.getResources();
        Resources res = new Resources(activity.getAssets(), orig.getDisplayMetrics(), orig.getConfiguration()) {
            @Override public String getResourceEntryName(int id) {
                return names.containsKey(id) ? names.get(id) : super.getResourceEntryName(id);
            }
        };
        Context wrapped = new ContextWrapper(activity) {
            @Override public Resources getResources() { return res; }
        };

        // First, decorate a nearby row with a generic city subtitle and a Start button.
        LinearLayout nearbyRow = new LinearLayout(wrapped);
        nearbyRow.setOrientation(LinearLayout.VERTICAL);
        TextView nearbyTitle = new TextView(wrapped);
        nearbyTitle.setText("Nearby Shop");
        TextView nearbyCity = new TextView(wrapped);
        nearbyCity.setText("Bandar Lampung City");
        Button nearbyStart = new Button(wrapped);
        nearbyStart.setText("Start");
        TextView nearbyDist = new TextView(wrapped);
        nearbyDist.setText("0.5 km");
        nearbyRow.addView(nearbyTitle);
        nearbyRow.addView(nearbyCity);
        nearbyRow.addView(nearbyStart);
        nearbyRow.addView(nearbyDist);
        FrameLayout nearbyRoot = new FrameLayout(wrapped);
        nearbyRoot.addView(nearbyRow);
        activity.setContentView(nearbyRoot, new FrameLayout.LayoutParams(600, 300));
        nearbyRoot.measure(
                View.MeasureSpec.makeMeasureSpec(600, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(300, View.MeasureSpec.EXACTLY));
        nearbyRoot.layout(0, 0, 600, 300);
        shadowOf(Looper.getMainLooper()).idle();

        BydVehicle.decorateDistanceTextView(nearbyDist, wrapped);
        assertEquals(0.5, BydVehicle.lookupPlaceDistanceKm("Nearby Shop"), 0.001);
        assertNull("City subtitle must not be cached as a destination distance",
                BydVehicle.lookupPlaceDistanceKm("Bandar Lampung City"));
        assertNull("Button label must not be cached as a destination distance",
                BydVehicle.lookupPlaceDistanceKm("Start"));

        // Even if a city distance is explicitly poisoned, Work (primary title) wins over it.
        BydVehicle.recordPlaceDistanceKm("Bandar Lampung City", 0.5);

        // Narrow card: "28 min · 8:58 am • ~54%" overflows card width and wraps cleanly.
        FrameLayout narrowRoot = new FrameLayout(wrapped);
        FrameLayout narrowMenu = new FrameLayout(wrapped);
        narrowMenu.setId(menuFrameId);
        LinearLayout narrowCard = new LinearLayout(wrapped);
        narrowCard.setOrientation(LinearLayout.VERTICAL);
        TextView nTitle = new TextView(wrapped);
        nTitle.setText("Work");
        TextView nCity = new TextView(wrapped);
        nCity.setText("Bandar Lampung City");
        TextView nEta = new TextView(wrapped);
        nEta.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, 32f);
        nEta.setSingleLine(true);
        nEta.setMaxLines(1);
        nEta.setText("28 min · 8:58 am");
        Button nStart = new Button(wrapped);
        nStart.setText("Start");
        narrowCard.addView(nTitle, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT));
        narrowCard.addView(nCity, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT));
        narrowCard.addView(nEta, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT));
        narrowCard.addView(nStart, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT));
        narrowMenu.addView(narrowCard, new FrameLayout.LayoutParams(260, 260));
        narrowRoot.addView(narrowMenu, new FrameLayout.LayoutParams(260, 260));
        activity.setContentView(narrowRoot, new FrameLayout.LayoutParams(1200, 600));
        narrowRoot.measure(
                View.MeasureSpec.makeMeasureSpec(1200, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(600, View.MeasureSpec.EXACTLY));
        narrowRoot.layout(0, 0, 1200, 600);
        shadowOf(Looper.getMainLooper()).idle();

        float candidateW = nEta.getPaint().measureText("28 min · 8:58 am • 54%");
        assertTrue("Expected candidate to overflow 260px card, measured=" + candidateW, candidateW > 260f);
        BydVehicle.setCarSurface(narrowRoot);
        assertEquals("28 min · 8:58 am\n54%", nEta.getText().toString());
        assertEquals(2, nEta.getMaxLines());

        // Wide card: "28 min · 8:58 am • 54%" fits inline on a single line.
        FrameLayout wideRoot = new FrameLayout(wrapped);
        FrameLayout wideMenu = new FrameLayout(wrapped);
        wideMenu.setId(menuFrameId);
        LinearLayout wideCard = new LinearLayout(wrapped);
        wideCard.setOrientation(LinearLayout.VERTICAL);
        TextView wTitle = new TextView(wrapped);
        wTitle.setText("Work");
        TextView wCity = new TextView(wrapped);
        wCity.setText("Bandar Lampung City");
        TextView wEta = new TextView(wrapped);
        wEta.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, 24f);
        wEta.setSingleLine(true);
        wEta.setMaxLines(1);
        wEta.setText("28 min · 8:58 am");
        Button wStart = new Button(wrapped);
        wStart.setText("Start");
        wideCard.addView(wTitle, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT));
        wideCard.addView(wCity, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT));
        wideCard.addView(wEta, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT));
        wideCard.addView(wStart, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT));
        wideMenu.addView(wideCard, new FrameLayout.LayoutParams(600, 260));
        wideRoot.addView(wideMenu, new FrameLayout.LayoutParams(600, 260));
        activity.setContentView(wideRoot, new FrameLayout.LayoutParams(1200, 600));
        wideRoot.measure(
                View.MeasureSpec.makeMeasureSpec(1200, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(600, View.MeasureSpec.EXACTLY));
        wideRoot.layout(0, 0, 1200, 600);
        shadowOf(Looper.getMainLooper()).idle();

        BydVehicle.setCarSurface(wideRoot);
        assertEquals("28 min · 8:58 am • 54%", wEta.getText().toString());
        assertEquals(1, wEta.getMaxLines());
    }

    @Test
    public void multiRowLinearLayoutDoesNotLeakDistanceAcrossRows() {
        Activity activity = Robolectric.buildActivity(Activity.class).setup().get();
        Map<Integer, String> names = new HashMap<>();
        int cardId = 0x7f990801;
        names.put(cardId, "main_suggested_destinations_card");
        Resources orig = activity.getResources();
        Resources res = new Resources(activity.getAssets(), orig.getDisplayMetrics(), orig.getConfiguration()) {
            @Override public String getResourceEntryName(int id) {
                return names.containsKey(id) ? names.get(id) : super.getResourceEntryName(id);
            }
        };
        Context wrapped = new ContextWrapper(activity) {
            @Override public Resources getResources() { return res; }
        };

        FrameLayout root = new FrameLayout(wrapped);
        FrameLayout suggestedCard = new FrameLayout(wrapped);
        suggestedCard.setId(cardId);
        LinearLayout container = new LinearLayout(wrapped);
        container.setOrientation(LinearLayout.VERTICAL);

        LinearLayout row1 = new LinearLayout(wrapped);
        row1.setOrientation(LinearLayout.VERTICAL);
        TextView r1Title = new TextView(wrapped);
        r1Title.setText("Near Cafe");
        TextView r1Sub = new TextView(wrapped);
        r1Sub.setText("5 min · 1.0 km");
        row1.addView(r1Title);
        row1.addView(r1Sub);

        LinearLayout row2 = new LinearLayout(wrapped);
        row2.setOrientation(LinearLayout.VERTICAL);
        TextView r2Title = new TextView(wrapped);
        r2Title.setText("Far Mall");
        TextView r2Sub = new TextView(wrapped);
        r2Sub.setText("25 min · 40 km");
        row2.addView(r2Title);
        row2.addView(r2Sub);

        container.addView(row1);
        container.addView(row2);
        suggestedCard.addView(container);
        root.addView(suggestedCard);
        activity.setContentView(root, new FrameLayout.LayoutParams(600, 400));
        root.measure(
                View.MeasureSpec.makeMeasureSpec(600, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(400, View.MeasureSpec.EXACTLY));
        root.layout(0, 0, 600, 400);
        shadowOf(Looper.getMainLooper()).idle();

        BydVehicle.paintCar(root);
        assertEquals(1.0, BydVehicle.lookupPlaceDistanceKm("Near Cafe"), 0.001);
        assertEquals(40.0, BydVehicle.lookupPlaceDistanceKm("Far Mall"), 0.001);
    }

    @Test
    public void multilineRoutePreviewAppendsInlineOnArrivalLineWithoutClipping() {
        BydVehicle.locationOverrideForTesting = new double[]{0.0, 0.0};
        // 40 km road equivalent => 54% at 62% / 310 km.
        double lat = (40.0 / 1.25) / 111.195;
        BydVehicle.recordCarPlace(new FakeRfz("Bakmi B2 ko Gendut", "Bandar Lampung", "", lat, 0.0));

        Activity activity = Robolectric.buildActivity(Activity.class).setup().get();
        Map<Integer, String> names = new HashMap<>();
        int menuFrameId = 0x7f990901;
        names.put(menuFrameId, "menu_frame_view");
        Resources orig = activity.getResources();
        Resources res = new Resources(activity.getAssets(), orig.getDisplayMetrics(), orig.getConfiguration()) {
            @Override public String getResourceEntryName(int id) {
                return names.containsKey(id) ? names.get(id) : super.getResourceEntryName(id);
            }
        };
        Context wrapped = new ContextWrapper(activity) {
            @Override public Resources getResources() { return res; }
        };

        // Normal split-screen card: "9:16 am • 54%" fits on line 2 even though "24 min\n9:16 am" is multi-line.
        FrameLayout root = new FrameLayout(wrapped);
        FrameLayout menu = new FrameLayout(wrapped);
        menu.setId(menuFrameId);
        LinearLayout card = new LinearLayout(wrapped);
        card.setOrientation(LinearLayout.VERTICAL);
        TextView title = new TextView(wrapped);
        title.setText("Bakmi B2 ko Gendut");
        TextView hours = new TextView(wrapped);
        hours.setText("Closes at 10:00 am");
        TextView eta = new TextView(wrapped);
        eta.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, 24f);
        eta.setMaxLines(2);
        eta.setText("24 min\n9:16 am");
        Button start = new Button(wrapped);
        start.setText("Start");
        card.addView(title, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT));
        card.addView(hours, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT));
        card.addView(eta, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT));
        card.addView(start, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT));
        menu.addView(card, new FrameLayout.LayoutParams(320, 320));
        root.addView(menu, new FrameLayout.LayoutParams(320, 320));
        activity.setContentView(root, new FrameLayout.LayoutParams(1200, 600));
        root.measure(
                View.MeasureSpec.makeMeasureSpec(1200, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(600, View.MeasureSpec.EXACTLY));
        root.layout(0, 0, 1200, 600);
        shadowOf(Looper.getMainLooper()).idle();

        float lastLineCandidate = eta.getPaint().measureText("9:16 am • 54%");
        assertTrue("Expected last-line candidate to fit 320px card, measured=" + lastLineCandidate,
                lastLineCandidate <= 320f);
        BydVehicle.setCarSurface(root);
        assertEquals("24 min\n9:16 am • 54%", eta.getText().toString());
        assertEquals(2, eta.getMaxLines());

        // Super-narrow card: "9:16 am • 54%" overflows line 2, wraps to line 3, and raises maxLines >= 3.
        FrameLayout tightRoot = new FrameLayout(wrapped);
        FrameLayout tightMenu = new FrameLayout(wrapped);
        tightMenu.setId(menuFrameId);
        LinearLayout tightCard = new LinearLayout(wrapped);
        tightCard.setOrientation(LinearLayout.VERTICAL);
        TextView tTitle = new TextView(wrapped);
        tTitle.setText("Bakmi B2 ko Gendut");
        TextView tHours = new TextView(wrapped);
        tHours.setText("Closes at 10:00 am");
        TextView tEta = new TextView(wrapped);
        tEta.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, 32f);
        tEta.setMaxLines(2);
        tEta.setText("24 min\n9:16 am");
        Button tStart = new Button(wrapped);
        tStart.setText("Start");
        tightCard.addView(tTitle, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT));
        tightCard.addView(tHours, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT));
        tightCard.addView(tEta, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT));
        tightCard.addView(tStart, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT));
        tightMenu.addView(tightCard, new FrameLayout.LayoutParams(150, 320));
        tightRoot.addView(tightMenu, new FrameLayout.LayoutParams(150, 320));
        activity.setContentView(tightRoot, new FrameLayout.LayoutParams(1200, 600));
        tightRoot.measure(
                View.MeasureSpec.makeMeasureSpec(1200, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(600, View.MeasureSpec.EXACTLY));
        tightRoot.layout(0, 0, 1200, 600);
        shadowOf(Looper.getMainLooper()).idle();

        float tightCandidate = tEta.getPaint().measureText("9:16 am • 54%");
        assertTrue("Expected last-line candidate to overflow 150px card, measured=" + tightCandidate,
                tightCandidate > 150f);
        BydVehicle.setCarSurface(tightRoot);
        assertEquals("24 min\n9:16 am\n54%", tEta.getText().toString());
        assertTrue("Expected maxLines >= 3 for wrapped multi-line route preview, got: " + tEta.getMaxLines(),
                tEta.getMaxLines() >= 3);
    }

    public static final class SearchHostActivity extends Activity {
        final Map<String, Integer> ids = new HashMap<>();
        private Resources customRes;

        @Override public Resources getResources() {
            if (customRes == null) {
                Resources orig = super.getResources();
                customRes = new Resources(getAssets(), orig.getDisplayMetrics(), orig.getConfiguration()) {
                    @Override public int getIdentifier(String name, String defType, String defPackage) {
                        Integer id = ids.get(name);
                        return id != null ? id : super.getIdentifier(name, defType, defPackage);
                    }
                    @Override public String getResourceEntryName(int id) {
                        for (Map.Entry<String, Integer> e : ids.entrySet()) {
                            if (e.getValue() == id) return e.getKey();
                        }
                        return super.getResourceEntryName(id);
                    }
                };
            }
            return customRes;
        }
    }

    private static void writeFile(File file, String content) throws Exception {
        try (FileOutputStream out = new FileOutputStream(file)) {
            out.write(content.getBytes(StandardCharsets.UTF_8));
        }
    }

    @Test
    public void phoneRecentSearchBarDecoratesTitlesFromLocalHistoryAndSavedFiles() throws Exception {
        BydVehicle.locationOverrideForTesting = new double[]{0.0, 0.0};
        // Home ≈ 0 km => 62%; Work & Mall Kartini = 40 km road (32 km straight) => 54%.
        double workLat = (40.0 / 1.25) / 111.195;
        SearchHostActivity host = Robolectric.buildActivity(SearchHostActivity.class).setup().get();
        int omniboxContainerId = 0x7f991001;
        int omniboxEditId = 0x7f991002;
        int fullscreensId = 0x7f991003;
        host.ids.put("search_omnibox_container", omniboxContainerId);
        host.ids.put("search_omnibox_edit_text", omniboxEditId);
        host.ids.put("fullscreens_group", fullscreensId);

        File historyFile = new File(host.getFilesDir(), "ungoogled_history.json");
        File savedFile = new File(host.getFilesDir(), "ungoogled_saved.json");
        try {
            writeFile(historyFile, "{\"places\":[{\"name\":\"Mall Kartini\",\"lat\":" + workLat + ",\"lng\":0.0}]}");
            writeFile(savedFile,
                    "{\"home\":{\"name\":\"Home Addr\",\"lat\":0.001,\"lng\":0.0},"
                    + "\"work\":{\"name\":\"Gereja Kristen\",\"lat\":" + workLat + ",\"lng\":0.0},"
                    + "\"places\":[]}");

            FrameLayout root = new FrameLayout(host);
            FrameLayout omniboxContainer = new FrameLayout(host);
            omniboxContainer.setId(omniboxContainerId);
            EditText searchEdit = new EditText(host);
            searchEdit.setId(omniboxEditId);
            searchEdit.setText("");
            omniboxContainer.addView(searchEdit);
            root.addView(omniboxContainer);

            LinearLayout fullscreens = new LinearLayout(host);
            fullscreens.setId(fullscreensId);
            fullscreens.setOrientation(LinearLayout.VERTICAL);

            LinearLayout chips = new LinearLayout(host);
            chips.setOrientation(LinearLayout.HORIZONTAL);
            LinearLayout homeChip = new LinearLayout(host);
            homeChip.setOrientation(LinearLayout.VERTICAL);
            TextView homeTitle = new TextView(host);
            homeTitle.setText("Home");
            TextView homeSub = new TextView(host);
            homeSub.setText("-5.40418...");
            homeChip.addView(homeTitle);
            homeChip.addView(homeSub);

            LinearLayout workChip = new LinearLayout(host);
            workChip.setOrientation(LinearLayout.VERTICAL);
            TextView workTitle = new TextView(host);
            workTitle.setText("Work");
            TextView workSub = new TextView(host);
            workSub.setText("Gereja Kri...");
            workChip.addView(workTitle);
            workChip.addView(workSub);

            LinearLayout jakartaChip = new LinearLayout(host);
            jakartaChip.setOrientation(LinearLayout.VERTICAL);
            TextView jakartaTitle = new TextView(host);
            jakartaTitle.setText("Jakarta");
            TextView jakartaSub = new TextView(host);
            jakartaSub.setText("51 plac...");
            jakartaChip.addView(jakartaTitle);
            jakartaChip.addView(jakartaSub);

            chips.addView(homeChip);
            chips.addView(workChip);
            chips.addView(jakartaChip);
            fullscreens.addView(chips);

            LinearLayout recentList = new LinearLayout(host);
            recentList.setOrientation(LinearLayout.VERTICAL);
            LinearLayout mkRow = new LinearLayout(host);
            mkRow.setOrientation(LinearLayout.VERTICAL);
            TextView mkTitle = new TextView(host);
            mkTitle.setText("Mall Kartini");
            TextView mkAddr = new TextView(host);
            mkAddr.setText("Jalan Kartini, Palapa, Bandar Lampun...");
            TextView mkHours = new TextView(host);
            mkHours.setText("Closed · Opens 10:00 am");
            mkRow.addView(mkTitle);
            mkRow.addView(mkAddr);
            mkRow.addView(mkHours);

            LinearLayout mbkRow = new LinearLayout(host);
            mbkRow.setOrientation(LinearLayout.VERTICAL);
            TextView mbkTitle = new TextView(host);
            mbkTitle.setText("Mall Boemi Kedaton");
            TextView mbkDist = new TextView(host);
            mbkDist.setText("8.7 km");
            mbkRow.addView(mbkTitle);
            mbkRow.addView(mbkDist);

            recentList.addView(mkRow);
            recentList.addView(mbkRow);
            fullscreens.addView(recentList);
            root.addView(fullscreens);

            host.setContentView(root, new FrameLayout.LayoutParams(1080, 1920));
            root.measure(
                    View.MeasureSpec.makeMeasureSpec(1080, View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(1920, View.MeasureSpec.EXACTLY));
            root.layout(0, 0, 1080, 1920);
            shadowOf(Looper.getMainLooper()).idle();

            BydVehicle.paintPhoneSearchResults(host);
            assertEquals("Home • 62%", homeTitle.getText().toString());
            assertEquals("-5.40418...", homeSub.getText().toString());
            assertEquals("Work • 54%", workTitle.getText().toString());
            assertEquals("Gereja Kri...", workSub.getText().toString());
            assertEquals("Mall Kartini • 54%", mkTitle.getText().toString());
            assertEquals("Jalan Kartini, Palapa, Bandar Lampun...", mkAddr.getText().toString());
            assertEquals("Closed · Opens 10:00 am", mkHours.getText().toString());
            assertEquals("Mall Boemi Kedaton", mbkTitle.getText().toString());
            assertEquals("8.7 km • 60%", mbkDist.getText().toString());
        } finally {
            historyFile.delete();
            savedFile.delete();
        }
    }

    @Test
    public void startupPopupShowsWhenBydAppMissingAndHonorsDismissAndNeverShowAgain() {
        Activity activity = Robolectric.buildActivity(Activity.class).setup().get();
        BydVehicle.setInstallPromptDismissed(activity, false);

        // Installed => no popup.
        BydVehicle.bydAppInstalledOverrideForTesting = true;
        assertNull(BydVehicle.maybeShowBydInstallPrompt(activity));

        // Missing => popup shows with Download / Dismiss / Never show again.
        BydVehicle.bydAppInstalledOverrideForTesting = false;
        AlertDialog dialog = BydVehicle.maybeShowBydInstallPrompt(activity);
        assertNotNull(dialog);
        assertTrue(dialog.isShowing());
        assertEquals("Download", dialog.getButton(AlertDialog.BUTTON_POSITIVE).getText().toString());
        assertEquals("Dismiss", dialog.getButton(AlertDialog.BUTTON_NEGATIVE).getText().toString());
        assertEquals("Never show again", dialog.getButton(AlertDialog.BUTTON_NEUTRAL).getText().toString());

        // Download opens the GitHub releases URL.
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).performClick();
        shadowOf(Looper.getMainLooper()).idle();
        Intent started = shadowOf(activity).getNextStartedActivity();
        assertNotNull(started);
        assertEquals(Intent.ACTION_VIEW, started.getAction());
        assertEquals(BydVehicle.BYD_APP_DOWNLOAD_URL, started.getDataString());

        // Second call in the same session does not re-show.
        assertNull(BydVehicle.maybeShowBydInstallPrompt(activity));

        // Fresh session, tap Dismiss => not permanently dismissed.
        BydVehicle.reset();
        BydVehicle.bydAppInstalledOverrideForTesting = false;
        AlertDialog dialog2 = BydVehicle.maybeShowBydInstallPrompt(activity);
        assertNotNull(dialog2);
        dialog2.getButton(AlertDialog.BUTTON_NEGATIVE).performClick();
        shadowOf(Looper.getMainLooper()).idle();
        assertFalse(BydVehicle.isInstallPromptDismissed(activity));

        // Fresh session, tap Never show again => permanently suppressed across sessions.
        BydVehicle.reset();
        BydVehicle.bydAppInstalledOverrideForTesting = false;
        AlertDialog dialog3 = BydVehicle.maybeShowBydInstallPrompt(activity);
        assertNotNull(dialog3);
        dialog3.getButton(AlertDialog.BUTTON_NEUTRAL).performClick();
        shadowOf(Looper.getMainLooper()).idle();
        assertTrue(BydVehicle.isInstallPromptDismissed(activity));

        BydVehicle.reset();
        BydVehicle.bydAppInstalledOverrideForTesting = false;
        assertNull(BydVehicle.maybeShowBydInstallPrompt(activity));

        BydVehicle.setInstallPromptDismissed(activity, false);
    }

    @Test
    public void routePreviewCardFindsTitleAcrossScrollViewAndMenuFrameAndMatchesTruncatedCache() {
        // Mirror Home card truncation: "Bakmi B2 ko Ge..." cached at 11.0 km (62% / 310 km => 60%).
        BydVehicle.recordPlaceDistanceKm("Bakmi B2 ko Ge...", 11.0);

        Activity activity = Robolectric.buildActivity(Activity.class).setup().get();
        Map<Integer, String> names = new HashMap<>();
        int menuFrameId = 0x7f991101;
        names.put(menuFrameId, "menu_frame_view");
        Resources orig = activity.getResources();
        Resources res = new Resources(activity.getAssets(), orig.getDisplayMetrics(), orig.getConfiguration()) {
            @Override public String getResourceEntryName(int id) {
                return names.containsKey(id) ? names.get(id) : super.getResourceEntryName(id);
            }
        };
        Context wrapped = new ContextWrapper(activity) {
            @Override public Resources getResources() { return res; }
        };

        FrameLayout root = new FrameLayout(wrapped);
        FrameLayout menu = new FrameLayout(wrapped);
        menu.setId(menuFrameId);
        LinearLayout card = new LinearLayout(wrapped);
        card.setOrientation(LinearLayout.VERTICAL);

        ScrollView scroll = new ScrollView(wrapped);
        LinearLayout headerBody = new LinearLayout(wrapped);
        headerBody.setOrientation(LinearLayout.VERTICAL);
        TextView title = new TextView(wrapped);
        title.setText("Bakmi B2 ko Gendut");
        TextView hours = new TextView(wrapped);
        hours.setText("Closes at 10:00 am");
        headerBody.addView(title);
        headerBody.addView(hours);
        scroll.addView(headerBody);

        LinearLayout footer = new LinearLayout(wrapped);
        footer.setOrientation(LinearLayout.VERTICAL);
        TextView eta = new TextView(wrapped);
        eta.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, 24f);
        eta.setMaxLines(2);
        eta.setText("25 min\n9:37 am");
        Button start = new Button(wrapped);
        start.setText("Start");
        footer.addView(eta, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT));
        footer.addView(start, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT));

        card.addView(scroll, new LinearLayout.LayoutParams(320, 180));
        card.addView(footer, new LinearLayout.LayoutParams(320, 160));
        menu.addView(card, new FrameLayout.LayoutParams(320, 340));
        root.addView(menu, new FrameLayout.LayoutParams(320, 340));
        activity.setContentView(root, new FrameLayout.LayoutParams(1200, 600));
        root.measure(
                View.MeasureSpec.makeMeasureSpec(1200, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(600, View.MeasureSpec.EXACTLY));
        root.layout(0, 0, 1200, 600);
        shadowOf(Looper.getMainLooper()).idle();

        BydVehicle.setCarSurface(root);
        assertEquals("25 min\n9:37 am • 60%", eta.getText().toString());
        assertEquals(2, eta.getMaxLines());
    }

    @Test
    public void phoneDirectionsBottomSheetDecoratesDistanceInsideParenthesesAndSkipsModeTabs() {
        SearchHostActivity host = Robolectric.buildActivity(SearchHostActivity.class).setup().get();
        int sheetId = 0x7f991201;
        host.ids.put("expandingscrollview_container", sheetId);

        FrameLayout root = new FrameLayout(host);
        LinearLayout sheet = new LinearLayout(host);
        sheet.setId(sheetId);
        sheet.setOrientation(LinearLayout.VERTICAL);

        LinearLayout modeTabs = new LinearLayout(host);
        modeTabs.setOrientation(LinearLayout.HORIZONTAL);
        TextView driveTab = new TextView(host);
        driveTab.setText("25 min");
        TextView motoTab = new TextView(host);
        motoTab.setText("22 min");
        TextView transitTab = new TextView(host);
        transitTab.setText("2 hr");
        modeTabs.addView(driveTab);
        modeTabs.addView(motoTab);
        modeTabs.addView(transitTab);

        TextView summary = new TextView(host);
        summary.setText("25 min (11 km)");
        sheet.addView(modeTabs);
        sheet.addView(summary);
        root.addView(sheet);

        host.setContentView(root, new FrameLayout.LayoutParams(1080, 1920));
        root.measure(
                View.MeasureSpec.makeMeasureSpec(1080, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(1920, View.MeasureSpec.EXACTLY));
        root.layout(0, 0, 1080, 1920);
        shadowOf(Looper.getMainLooper()).idle();

        BydVehicle.paintPhoneSearchResults(host);
        assertEquals("25 min (11 km) • 60%", summary.getText().toString());
        assertEquals("25 min", driveTab.getText().toString());
        assertEquals("22 min", motoTab.getText().toString());
        assertEquals("2 hr", transitTab.getText().toString());
    }

    @Test
    public void phoneRecentSearchScreenWorksInsideArbitraryContentContainerWhenOmniboxTextBoxShown() throws Exception {
        BydVehicle.locationOverrideForTesting = new double[]{0.0, 0.0};
        double workLat = (40.0 / 1.25) / 111.195;
        SearchHostActivity host = Robolectric.buildActivity(SearchHostActivity.class).setup().get();
        int omniboxContainerId = 0x7f991301;
        int omniboxTextBoxId = 0x7f991302;
        host.ids.put("search_omnibox_container", omniboxContainerId);
        host.ids.put("search_omnibox_text_box", omniboxTextBoxId);

        File historyFile = new File(host.getFilesDir(), "ungoogled_history.json");
        File savedFile = new File(host.getFilesDir(), "ungoogled_saved.json");
        try {
            writeFile(historyFile, "{\"places\":[{\"name\":\"Mall Kartini\",\"lat\":" + workLat + ",\"lng\":0.0}]}");
            writeFile(savedFile, "{\"home\":{\"name\":\"Home Addr\",\"lat\":0.001,\"lng\":0.0},\"places\":[]}");

            FrameLayout root = new FrameLayout(host);
            FrameLayout omniboxContainer = new FrameLayout(host);
            omniboxContainer.setId(omniboxContainerId);
            TextView textBox = new TextView(host);
            textBox.setId(omniboxTextBoxId);
            textBox.setText("Search here");
            omniboxContainer.addView(textBox);
            root.addView(omniboxContainer);

            // Unnamed container directly under android.R.id.content (not inside fullscreens_group).
            LinearLayout arbitrary = new LinearLayout(host);
            arbitrary.setOrientation(LinearLayout.VERTICAL);

            LinearLayout homeRow = new LinearLayout(host);
            homeRow.setOrientation(LinearLayout.VERTICAL);
            TextView homeTitle = new TextView(host);
            homeTitle.setText("Home");
            TextView homeSub = new TextView(host);
            homeSub.setText("-5.40418...");
            homeRow.addView(homeTitle);
            homeRow.addView(homeSub);

            LinearLayout mkRow = new LinearLayout(host);
            mkRow.setOrientation(LinearLayout.VERTICAL);
            TextView mkTitle = new TextView(host);
            mkTitle.setText("Mall Kartini");
            TextView mkAddr = new TextView(host);
            mkAddr.setText("Jalan Kartini, Palapa, Bandar Lampun...");
            mkRow.addView(mkTitle);
            mkRow.addView(mkAddr);

            arbitrary.addView(homeRow);
            arbitrary.addView(mkRow);
            root.addView(arbitrary);

            host.setContentView(root, new FrameLayout.LayoutParams(1080, 1920));
            root.measure(
                    View.MeasureSpec.makeMeasureSpec(1080, View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(1920, View.MeasureSpec.EXACTLY));
            root.layout(0, 0, 1080, 1920);
            shadowOf(Looper.getMainLooper()).idle();

            BydVehicle.paintPhoneSearchResults(host);
            assertEquals("Home • 62%", homeTitle.getText().toString());
            assertEquals("Mall Kartini • 54%", mkTitle.getText().toString());
            assertEquals("Search here", textBox.getText().toString());

            BydVehicle.setShowEstimateForTesting(false);
            BydVehicle.paintPhoneSearchResults(host);
            assertEquals("Home", homeTitle.getText().toString());
            assertEquals("Mall Kartini", mkTitle.getText().toString());
        } finally {
            historyFile.delete();
            savedFile.delete();
        }
    }

    public static final class FakeCjle {
        public final double c;
        public final double d;
        public FakeCjle(double lat, double lng) { this.c = lat; this.d = lng; }
    }

    public static final class FakeCjkz {
        public final FakeCjle h;
        public FakeCjkz(FakeCjle latLng) { this.h = latLng; }
    }

    public static final class FakeCjky {
        public final FakeCjkz d;
        public FakeCjky(FakeCjkz detail) { this.d = detail; }
    }

    public static final class FakeLayhe {
        public final FakeCjky b;
        public FakeLayhe(FakeCjky proto) { this.b = proto; }
    }

    public static final class FakeRecentVm {
        public final FakeLayhe c;
        public final String d;
        public final String g;
        public final CharSequence h;
        public FakeRecentVm(double lat, double lng, String d, String g, CharSequence h) {
            this.c = new FakeLayhe(new FakeCjky(new FakeCjkz(new FakeCjle(lat, lng))));
            this.d = d;
            this.g = g;
            this.h = h;
        }
    }

    public static final class FakeAqyb {
        public final FakeLatLng e;
        public FakeAqyb(double lat, double lng) { this.e = new FakeLatLng(lat, lng); }
    }

    public static final class FakeAliasVm {
        public final FakeAqyb e;
        public final String j;
        public final CharSequence k;
        public FakeAliasVm(double lat, double lng, String j, CharSequence k) {
            this.e = new FakeAqyb(lat, lng);
            this.j = j;
            this.k = k;
        }
    }

    @Test
    public void phoneRecentViewModelRecordsCoordsAndDecoratesShortAndLongTitles() {
        BydVehicle.contextOverrideForTesting = context;
        BydVehicle.locationOverrideForTesting = new double[]{0.0, 0.0};
        // 40 km road equivalent => 54% at 62% / 310 km; 2 km => 62%.
        double farLat = (40.0 / 1.25) / 111.195;
        double nearLat = (2.0 / 1.25) / 111.195;

        FakeRecentVm shortVm = new FakeRecentVm(farLat, 0.0, "Mall Kartini", "Mall Kartini", "Jalan Kartini");
        BydVehicle.recordPhoneRecentPlace(shortVm);
        CharSequence shortResult = BydVehicle.decoratePhoneRecentTitle(shortVm, "Mall Kartini");
        assertEquals("Mall Kartini • 54%", shortResult.toString());
        // Idempotent on second call.
        assertEquals("Mall Kartini • 54%",
                BydVehicle.decoratePhoneRecentTitle(shortVm, shortResult).toString());

        String longTitle = "Campang Raya, Bandar Lampung City, Lampung";
        FakeRecentVm longVm = new FakeRecentVm(nearLat, 0.0, "", "", longTitle);
        BydVehicle.recordPhoneRecentPlace(longVm);
        CharSequence longResult = BydVehicle.decoratePhoneRecentTitle(longVm, longTitle);
        assertEquals("62% • " + longTitle, longResult.toString());

        // Disabled estimate leaves title untouched.
        BydVehicle.setShowEstimateForTesting(false);
        assertEquals("Mall Kartini", BydVehicle.decoratePhoneRecentTitle(shortVm, "Mall Kartini").toString());
    }

    @Test
    public void phoneAliasViewModelRecordsCoordsAndPrependsBatteryOnSubtitle() {
        BydVehicle.contextOverrideForTesting = context;
        BydVehicle.locationOverrideForTesting = new double[]{0.0, 0.0};
        double farLat = (40.0 / 1.25) / 111.195;

        FakeAliasVm workVm = new FakeAliasVm(farLat, 0.0, "Work", "Gereja Kri...");
        BydVehicle.recordPhoneAliasPlace(workVm);
        assertEquals("54% • Gereja Kri...", BydVehicle.decoratePhoneAliasSubtitle(workVm).toString());

        // Exact road distance cached from typed search (7.0 km => 62 - round(7/5) = 61%) overrides coordinate estimate.
        BydVehicle.recordPlaceDistanceKm("Work", 7.0);
        assertEquals("61% • Gereja Kri...", BydVehicle.decoratePhoneAliasSubtitle(workVm).toString());
    }

    @Test
    public void phoneDirectionsDecoratesDistanceInsideCustomSliderContainer() {
        SearchHostActivity host = Robolectric.buildActivity(SearchHostActivity.class).setup().get();
        FrameLayout root = new FrameLayout(host);
        LinearLayout customSlider = new LinearLayout(host);
        customSlider.setOrientation(LinearLayout.VERTICAL);

        LinearLayout modeTabs = new LinearLayout(host);
        modeTabs.setOrientation(LinearLayout.HORIZONTAL);
        TextView driveTab = new TextView(host);
        driveTab.setText("26 min");
        TextView motoTab = new TextView(host);
        motoTab.setText("23 min");
        TextView transitTab = new TextView(host);
        transitTab.setText("2 hr 12");
        modeTabs.addView(driveTab);
        modeTabs.addView(motoTab);
        modeTabs.addView(transitTab);

        TextView combinedSummary = new TextView(host);
        combinedSummary.setText("26 min (13 km)");
        TextView splitDistance = new TextView(host);
        splitDistance.setText("(13 km)");
        Button startBtn = new Button(host);
        startBtn.setText("Start 13 km");

        customSlider.addView(modeTabs);
        customSlider.addView(combinedSummary);
        customSlider.addView(splitDistance);
        customSlider.addView(startBtn);
        root.addView(customSlider);

        host.setContentView(root, new FrameLayout.LayoutParams(1080, 1920));
        root.measure(
                View.MeasureSpec.makeMeasureSpec(1080, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(1920, View.MeasureSpec.EXACTLY));
        root.layout(0, 0, 1080, 1920);
        shadowOf(Looper.getMainLooper()).idle();

        BydVehicle.paintPhoneSearchResults(host);
        assertEquals("26 min (13 km) • 59%", combinedSummary.getText().toString());
        assertEquals("(13 km) • 59%", splitDistance.getText().toString());
        assertEquals("26 min", driveTab.getText().toString());
        assertEquals("23 min", motoTab.getText().toString());
        assertEquals("2 hr 12", transitTab.getText().toString());
        assertEquals("Start 13 km", startBtn.getText().toString());
    }
}
