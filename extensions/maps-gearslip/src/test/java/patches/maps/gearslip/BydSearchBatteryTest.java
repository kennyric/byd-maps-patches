package patches.maps.gearslip;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.robolectric.Shadows.shadowOf;

import android.app.Activity;
import android.content.Context;
import android.content.ContextWrapper;
import android.content.res.Resources;
import android.os.Looper;
import android.view.View;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.GraphicsMode;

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
        assertTrue("Expected approximate battery prefix, got: " + decorated.get(0),
                decorated.get(0).matches("~[0-9]+% • Jl\\. Sudirman, Jakarta"));
        assertTrue(decorated.get(0).startsWith("~58% • "));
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
            dur.setText(rows[i][2]);
            row.addView(labels, new LinearLayout.LayoutParams(500, 120));
            row.addView(dur, new LinearLayout.LayoutParams(120, 120));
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
            assertTrue("Expected duration + newline + ~XX% for " + rows[i][0] + ", got: " + rendered,
                    rendered.matches(rows[i][2] + "\\n~[0-9]+%"));
        }
        assertEquals("62% with 310km => 40km costs 8% => ~54%", "27 min\n~54%", durations[0].getText().toString());
        assertEquals("62% with 310km => 2km costs ~0% => ~62%", "1 min\n~62%", durations[3].getText().toString());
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
}
