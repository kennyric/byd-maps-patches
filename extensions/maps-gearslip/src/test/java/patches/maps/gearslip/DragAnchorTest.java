package patches.maps.gearslip;

import static org.junit.Assert.*;
import static org.robolectric.Shadows.shadowOf;
import android.app.Activity;
import android.os.Looper;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.ScrollView;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

/** The Car App Library reports a drag only as distances; this chooses where Maps feels it begin. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 32)
public final class DragAnchorTest {
    private FrameLayout root;
    private ScrollView list;

    @Before public void scene() {
        Activity activity = Robolectric.buildActivity(Activity.class).setup().get();
        root = new FrameLayout(activity);
        list = new ScrollView(activity);
        View rows = new View(activity); rows.setMinimumHeight(1000);
        list.addView(rows, new FrameLayout.LayoutParams(420, 1000));
        FrameLayout.LayoutParams panel = new FrameLayout.LayoutParams(420, 300);
        panel.leftMargin = 84; panel.topMargin = 16;
        root.addView(list, panel);
        activity.setContentView(root, new FrameLayout.LayoutParams(1216, 480));
        shadowOf(Looper.getMainLooper()).idle();
    }

    @Test public void aVerticalDragOverAScrollableMapsListScrollsThatList() {
        assertTrue(list.canScrollVertically(1));
        float[] anchor = ProjectionRenderer.dragAnchor(root, 0, 30, 1216, 480);
        assertTrue("Starts inside the list, not on the map: " + anchor[0], anchor[0] > 84 && anchor[0] < 504);
        assertEquals(166f, anchor[1], 1f);
    }

    @Test public void aSidewaysDragOrNoListPansTheMap() {
        assertArrayEquals(new float[]{608f, 240f}, ProjectionRenderer.dragAnchor(root, 40, 5, 1216, 480), 0f);
        list.setVisibility(View.GONE);
        assertArrayEquals(new float[]{608f, 240f}, ProjectionRenderer.dragAnchor(root, 0, 30, 1216, 480), 0f);
        assertArrayEquals(new float[]{608f, 240f}, ProjectionRenderer.dragAnchor(null, 0, 30, 1216, 480), 0f);
    }

    /** Stands in for Maps' paged CarRecyclerView, which does not report itself as scrollable. */
    public static final class PagedCarRecyclerView extends FrameLayout {
        public PagedCarRecyclerView(android.content.Context context) { super(context); }
    }

    @Test public void aPagedCarListThatDoesNotReportScrollingStillGetsTheDrag() {
        list.setVisibility(View.GONE);
        PagedCarRecyclerView paged = new PagedCarRecyclerView(root.getContext());
        FrameLayout.LayoutParams panel = new FrameLayout.LayoutParams(396, 334);
        panel.leftMargin = 16; panel.topMargin = 98;
        root.addView(paged, panel);
        shadowOf(Looper.getMainLooper()).idle();
        assertFalse(paged.canScrollVertically(1));
        float[] anchor = ProjectionRenderer.dragAnchor(root, 0, 30, 1216, 480);
        assertTrue("Starts inside the paged list: " + anchor[0] + "," + anchor[1], anchor[0] > 16 && anchor[0] < 412 && anchor[1] > 98 && anchor[1] < 432);
    }

    @Test public void theListOnTopWinsOverALargerOneHiddenBehindIt() {
        PagedCarRecyclerView front = new PagedCarRecyclerView(root.getContext());
        FrameLayout.LayoutParams small = new FrameLayout.LayoutParams(200, 120);
        small.leftMargin = 150; small.topMargin = 60;
        root.addView(front, small);
        shadowOf(Looper.getMainLooper()).idle();
        assertSame(front, ProjectionRenderer.topList(root));
    }

    @Test public void theDiagnosticNamesTheViewUnderTheDragStart() {
        assertEquals("View", NativeOccupiedAreas.describe(root, 294, 166));
        assertEquals("FrameLayout", NativeOccupiedAreas.describe(root, 1000, 400));
    }

    /** Stands in for Maps' turn-card ViewPager2 wrapper. */
    public static final class FakeViewPager2 extends FrameLayout {
        public FakeViewPager2(android.content.Context context) { super(context); }
    }

    /** Stands in for ViewPager2's internal horizontal RecyclerView. */
    public static final class HorizontalRecyclerView extends FrameLayout {
        public HorizontalRecyclerView(android.content.Context context) { super(context); }
        @Override public boolean canScrollHorizontally(int direction) { return true; }
        @Override public boolean canScrollVertically(int direction) { return false; }
    }

    /** Stands in for Maps' TurnCardContainerLayout. */
    public static final class FakeTurnCardContainerLayout extends FrameLayout {
        public FakeTurnCardContainerLayout(android.content.Context context) { super(context); }
    }

    @Test public void viewPager2AndTurnCardRecyclerViewsNeverAbsorbDrags() {
        list.setVisibility(View.GONE);
        FakeViewPager2 pager = new FakeViewPager2(root.getContext());
        PagedCarRecyclerView internalPagerList = new PagedCarRecyclerView(root.getContext());
        pager.addView(internalPagerList, new FrameLayout.LayoutParams(420, 120));
        FrameLayout.LayoutParams cardParams = new FrameLayout.LayoutParams(420, 120);
        cardParams.leftMargin = 84; cardParams.topMargin = 16;
        root.addView(pager, cardParams);

        FakeTurnCardContainerLayout turnCard = new FakeTurnCardContainerLayout(root.getContext());
        turnCard.addView(new PagedCarRecyclerView(root.getContext()), new FrameLayout.LayoutParams(420, 120));
        root.addView(turnCard, cardParams);
        shadowOf(Looper.getMainLooper()).idle();

        assertNull(ProjectionRenderer.topList(root));
        assertArrayEquals(new float[]{608f, 240f}, ProjectionRenderer.dragAnchor(root, 0, 30, 1216, 480), 0f);
    }

    @Test public void horizontalOnlyRecyclerViewNeverAbsorbsVerticalDrags() {
        list.setVisibility(View.GONE);
        HorizontalRecyclerView carousel = new HorizontalRecyclerView(root.getContext());
        FrameLayout.LayoutParams params = new FrameLayout.LayoutParams(500, 120);
        params.leftMargin = 100; params.topMargin = 40;
        root.addView(carousel, params);
        shadowOf(Looper.getMainLooper()).idle();

        assertNull(ProjectionRenderer.topList(root));
        assertArrayEquals(new float[]{608f, 240f}, ProjectionRenderer.dragAnchor(root, 0, 30, 1216, 480), 0f);
    }

    @Test public void mapAnchorAvoidsTurnCardCoveringCenterOnCompactDisplay() {
        Activity activity = Robolectric.buildActivity(Activity.class).setup().get();
        java.util.Map<Integer, String> names = new java.util.HashMap<>();
        int navId = 0x7f990301;
        names.put(navId, "nav_card_view");
        android.content.res.Resources orig = activity.getResources();
        android.content.res.Resources res = new android.content.res.Resources(
                activity.getAssets(), orig.getDisplayMetrics(), orig.getConfiguration()) {
            @Override public String getResourceEntryName(int id) {
                return names.containsKey(id) ? names.get(id) : super.getResourceEntryName(id);
            }
        };
        android.content.Context wrapped = new android.content.ContextWrapper(activity) {
            @Override public android.content.res.Resources getResources() { return res; }
        };
        FrameLayout compactRoot = new FrameLayout(wrapped);
        FrameLayout navCard = new FrameLayout(wrapped);
        navCard.setId(navId);
        navCard.addView(new View(wrapped), new FrameLayout.LayoutParams(420, 244));
        FrameLayout.LayoutParams navParams = new FrameLayout.LayoutParams(420, 244);
        navParams.leftMargin = 84; navParams.topMargin = 16;
        compactRoot.addView(navCard, navParams);
        activity.setContentView(compactRoot, new FrameLayout.LayoutParams(700, 480));
        compactRoot.measure(
                View.MeasureSpec.makeMeasureSpec(700, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(480, View.MeasureSpec.EXACTLY));
        compactRoot.layout(0, 0, 700, 480);
        shadowOf(Looper.getMainLooper()).idle();

        float[] anchor = ProjectionRenderer.dragAnchor(compactRoot, 40, 0, 700, 480);
        assertTrue("Expected open map anchor to the right of nav_card_view (x > 504), got " + anchor[0], anchor[0] > 504f);
        assertTrue("Expected anchor within surface bounds, got " + anchor[0] + "," + anchor[1],
                anchor[0] < 700f && anchor[1] > 0f && anchor[1] < 480f);
    }
}
