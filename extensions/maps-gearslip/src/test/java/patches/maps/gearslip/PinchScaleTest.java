package patches.maps.gearslip;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;
import static org.robolectric.Shadows.shadowOf;

import android.app.Activity;
import android.os.Looper;
import android.view.MotionEvent;
import android.widget.FrameLayout;

import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 32)
public final class PinchScaleTest {

    private static final class RecordedEvent {
        final int action;
        final int pointerCount;
        final float span;
        RecordedEvent(MotionEvent event) {
            this.action = event.getActionMasked();
            this.pointerCount = event.getPointerCount();
            this.span = event.getPointerCount() >= 2
                    ? Math.abs(event.getX(1) - event.getX(0)) : 0f;
        }
    }

    private ProjectionRenderer renderer;
    private List<RecordedEvent> events;

    @Before
    public void setUp() {
        Activity activity = Robolectric.buildActivity(Activity.class).setup().get();
        events = new ArrayList<>();
        FrameLayout decor = new FrameLayout(activity) {
            @Override public boolean dispatchTouchEvent(MotionEvent ev) {
                events.add(new RecordedEvent(ev));
                return true;
            }
        };
        decor.measure(
                android.view.View.MeasureSpec.makeMeasureSpec(1200, android.view.View.MeasureSpec.EXACTLY),
                android.view.View.MeasureSpec.makeMeasureSpec(480, android.view.View.MeasureSpec.EXACTLY));
        decor.layout(0, 0, 1200, 480);
        renderer = new ProjectionRenderer(new NativeCarService(), error -> { throw new AssertionError(error); });
        renderer.setTestDecor(decor, 1200, 480);
    }

    @Test
    public void continuousPinchZoomInEmitsSingleGestureWithGrowingSpan() {
        for (int i = 0; i < 8; i++) {
            renderer.scale(600f, 240f, 1.04f);
        }
        long downs = events.stream().filter(e -> e.action == MotionEvent.ACTION_DOWN).count();
        long pointerDowns = events.stream().filter(e -> e.action == MotionEvent.ACTION_POINTER_DOWN).count();
        long ups = events.stream().filter(e -> e.action == MotionEvent.ACTION_UP || e.action == MotionEvent.ACTION_POINTER_UP).count();
        assertEquals(1, downs);
        assertEquals(1, pointerDowns);
        assertEquals("Gesture must remain open during continuous pinch", 0, ups);

        List<RecordedEvent> moves = new ArrayList<>();
        for (RecordedEvent e : events) {
            if (e.action == MotionEvent.ACTION_MOVE) moves.add(e);
        }
        assertEquals(8, moves.size());
        assertTrue("Initial pointer span must clear ScaleGestureDetector mMinSpan", events.get(1).span >= 240f);
        for (int i = 1; i < moves.size(); i++) {
            assertTrue("Span must grow monotonically", moves.get(i).span > moves.get(i - 1).span);
        }

        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ProjectionRenderer.END_SCALE_MS + 20));
        assertEquals(MotionEvent.ACTION_POINTER_UP, events.get(events.size() - 2).action);
        assertEquals(MotionEvent.ACTION_UP, events.get(events.size() - 1).action);
    }

    @Test
    public void tinyJitterFrameCancelsInsteadOfTriggeringTwoFingerTapZoomOut() {
        renderer.scale(600f, 240f, 1.005f);
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ProjectionRenderer.END_SCALE_MS + 20));

        long ups = events.stream().filter(e -> e.action == MotionEvent.ACTION_UP || e.action == MotionEvent.ACTION_POINTER_UP).count();
        assertEquals("Sub-slop gesture must never emit UP (which triggers two-finger tap zoom-out)", 0, ups);
        assertEquals(MotionEvent.ACTION_CANCEL, events.get(events.size() - 1).action);
    }

    @Test
    public void singleShotDoubleTapZoomCrossesSlopAndReachesTargetSpan() {
        renderer.scale(600f, 240f, 2.0f);
        List<RecordedEvent> moves = new ArrayList<>();
        for (RecordedEvent e : events) {
            if (e.action == MotionEvent.ACTION_MOVE) moves.add(e);
        }
        assertEquals("Expected slop-crossing MOVE plus target MOVE", 2, moves.size());
        assertTrue(moves.get(1).span > moves.get(0).span);
        assertEquals(events.get(1).span * 2.0f, moves.get(1).span, 1.0f);

        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ProjectionRenderer.END_SCALE_MS + 20));
        assertEquals(MotionEvent.ACTION_POINTER_UP, events.get(events.size() - 2).action);
        assertEquals(MotionEvent.ACTION_UP, events.get(events.size() - 1).action);
    }
}
