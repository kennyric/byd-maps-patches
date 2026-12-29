package patches.maps.gearslip;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;
import static org.robolectric.Shadows.shadowOf;

import android.app.Activity;
import android.app.Application;
import android.content.Intent;
import android.os.Bundle;
import android.os.Looper;
import android.os.Parcel;
import android.os.Process;
import android.speech.SpeechRecognizer;
import android.view.View;
import android.view.inputmethod.EditorInfo;
import android.widget.EditText;
import android.widget.FrameLayout;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;
import org.robolectric.shadows.ShadowBinder;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 32)
public final class NativeCarVoiceSearchTest {
    private final Object owner = new Object();
    private final List<Intent> launched = new ArrayList<>();
    private final List<String> toasts = new ArrayList<>();
    private Activity activity;

    @Before
    public void setUp() {
        NativeCarVoiceSearch.resetForTesting();
        launched.clear();
        toasts.clear();
        activity = Robolectric.buildActivity(Activity.class).setup().get();
        LocalCarUiSession.attach(owner, launched::add, (text, duration) -> toasts.add(text.toString()));
        ShadowBinder.setCallingUid(Process.myUid());
    }

    @After
    public void tearDown() {
        shadowOf(Looper.getMainLooper()).idle();
        NativeCarVoiceSearch.resetForTesting();
        LocalCarUiSession.detach(owner);
        ShadowBinder.reset();
    }

    @Test
    public void submitQueryPopulatesSearchEditTextAndTriggersSearchAction() {
        FrameLayout content = new FrameLayout(activity);
        int[] actionReceived = {-1};
        EditText editText = new EditText(activity) {
            @Override public void onEditorAction(int actionCode) {
                actionReceived[0] = actionCode;
            }
        };
        content.addView(editText);
        activity.setContentView(content);
        content.measure(
                View.MeasureSpec.makeMeasureSpec(800, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(480, View.MeasureSpec.EXACTLY));
        content.layout(0, 0, 800, 480);
        shadowOf(Looper.getMainLooper()).idle();

        assertTrue(NativeCarVoiceSearch.submitQuery(owner, content, "  Starbucks  "));
        assertEquals("Starbucks", editText.getText().toString());
        assertEquals(0, launched.size());
        assertTrue(toasts.contains("Searching: Starbucks"));

        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(NativeCarVoiceSearch.SUBMIT_DELAY_MS + 20L));
        assertEquals(EditorInfo.IME_ACTION_SEARCH, actionReceived[0]);
        assertTrue(launched.isEmpty());
    }

    @Test
    public void submitQueryWithoutVisibleEditTextLaunchesGeoIntent() {
        FrameLayout empty = new FrameLayout(activity);
        assertTrue(NativeCarVoiceSearch.submitQuery(owner, empty, "Grand Indonesia"));
        assertEquals(1, launched.size());
        Intent intent = launched.get(0);
        assertEquals(Intent.ACTION_VIEW, intent.getAction());
        assertEquals("geo:0,0?q=Grand%20Indonesia", intent.getDataString());
    }

    @Test
    public void deniedMicrophonePermissionShowsHelpfulToast() {
        NativeCarVoiceSearch.availableOverrideForTesting = true;
        NativeCarVoiceSearch.permissionOverrideForTesting = false;
        NativeCarVoiceSearch.start(activity, owner, new FrameLayout(activity));
        shadowOf(Looper.getMainLooper()).idle();
        assertTrue(toasts.contains("Allow Microphone permission for Maps on phone"));
        assertTrue(launched.isEmpty());
    }

    @Test
    public void voiceSearchControllerAcceptsSameUidAndRejectsForeignUid() throws Exception {
        Application app = RuntimeEnvironment.getApplication();
        LocalCarUiEntry entry = new LocalCarUiEntry(app, app, null);
        entry.onStart();
        NativeCarVoiceSearch.availableOverrideForTesting = true;
        NativeCarVoiceSearch.permissionOverrideForTesting = false;

        Parcel in = Parcel.obtain(), out = Parcel.obtain();
        try {
            in.writeInterfaceToken("com.google.android.apps.auto.sdk.IVoiceSearchController");
            in.writeInt(1);
            Bundle args = new Bundle();
            args.putBoolean("gmm_mic", true);
            args.writeToParcel(in, 0);
            in.setDataPosition(0);
            assertTrue(entry.getVoiceSearchController().transact(1, in, out, 0));
            out.readException();
        } finally {
            in.recycle();
            out.recycle();
        }
        assertNull(launched.isEmpty() ? null : launched.get(0));

        ShadowBinder.setCallingUid(Process.myUid() + 1);
        Parcel foreignIn = Parcel.obtain(), foreignOut = Parcel.obtain();
        try {
            foreignIn.writeInterfaceToken("com.google.android.apps.auto.sdk.IVoiceSearchController");
            foreignIn.writeInt(0);
            foreignIn.setDataPosition(0);
            try {
                entry.getVoiceSearchController().transact(1, foreignIn, foreignOut, 0);
                foreignOut.readException();
                fail("Foreign UID accepted");
            } catch (SecurityException expected) {
                // Expected.
            }
        } finally {
            foreignIn.recycle();
            foreignOut.recycle();
        }
        entry.onStop();
    }

    @Test
    public void mapsSpeechRecognizerErrorCodesToUserFriendlyMessages() {
        assertEquals("Allow Microphone permission for Maps on phone",
                NativeCarVoiceSearch.errorMessage(SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS));
        assertEquals("Didn't catch that",
                NativeCarVoiceSearch.errorMessage(SpeechRecognizer.ERROR_NO_MATCH));
        assertEquals("Didn't catch that",
                NativeCarVoiceSearch.errorMessage(SpeechRecognizer.ERROR_SPEECH_TIMEOUT));
        assertEquals("Voice search offline",
                NativeCarVoiceSearch.errorMessage(SpeechRecognizer.ERROR_NETWORK));
        assertEquals("Microphone busy",
                NativeCarVoiceSearch.errorMessage(SpeechRecognizer.ERROR_RECOGNIZER_BUSY));
        assertEquals("Voice search unavailable",
                NativeCarVoiceSearch.errorMessage(SpeechRecognizer.ERROR_CLIENT));
    }
}
