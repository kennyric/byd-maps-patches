package patches.maps.gearslip;

import android.Manifest;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.speech.RecognitionListener;
import android.speech.RecognizerIntent;
import android.speech.SpeechRecognizer;
import android.view.View;
import android.view.ViewGroup;
import android.view.inputmethod.EditorInfo;
import android.widget.EditText;
import android.widget.Toast;

import java.lang.ref.WeakReference;
import java.util.ArrayList;

/**
 * Replaces Google's private Gearhead demand-space voice channel with Android's
 * {@link SpeechRecognizer} while a public Car App Library session is active.
 */
public final class NativeCarVoiceSearch {
    static final long SUBMIT_DELAY_MS = 80L;
    static final long LISTEN_TIMEOUT_MS = 15_000L;

    private static final String SEARCH_EDIT_TEXT_ID = "destination_input_keyboard_search_edit_text";
    private static final Handler MAIN = new Handler(Looper.getMainLooper());

    static volatile Boolean availableOverrideForTesting;
    static volatile Boolean permissionOverrideForTesting;

    private static Object attachedOwner;
    private static WeakReference<Context> attachedContext = new WeakReference<>(null);
    private static WeakReference<ViewGroup> attachedContent = new WeakReference<>(null);

    private static SpeechRecognizer activeRecognizer;
    private static Runnable activeTimeout;

    private NativeCarVoiceSearch() {}

    /** True when Android reports a speech recognition service is available on this phone. */
    public static boolean isAvailable(Context context) {
        Boolean override = availableOverrideForTesting;
        if (override != null) return override;
        if (context == null) return false;
        try {
            Context app = context.getApplicationContext();
            return SpeechRecognizer.isRecognitionAvailable(app != null ? app : context);
        } catch (RuntimeException unavailable) {
            return false;
        }
    }

    static synchronized void attach(Object owner, Context context, ViewGroup content) {
        attachedOwner = owner;
        attachedContext = new WeakReference<>(context);
        attachedContent = new WeakReference<>(content);
    }

    static synchronized void detach(Object owner) {
        if (attachedOwner == owner) {
            attachedOwner = null;
            attachedContext = new WeakReference<>(null);
            attachedContent = new WeakReference<>(null);
        }
    }

    /** Triggers voice search for the currently attached car UI session. */
    public static void triggerActive() {
        final Object owner;
        final Context context;
        final ViewGroup content;
        synchronized (NativeCarVoiceSearch.class) {
            owner = attachedOwner;
            context = attachedContext.get();
            content = attachedContent.get();
        }
        start(context, owner, content);
    }

    static void start(final Context context, final Object owner, final ViewGroup content) {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            MAIN.post(() -> start(context, owner, content));
            return;
        }
        if (context == null || owner == null || LocalCarUiSession.owner() != owner) return;
        if (activeRecognizer != null) {
            stopInternal();
            return;
        }
        boolean granted = permissionOverrideForTesting != null
                ? permissionOverrideForTesting
                : context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED;
        if (!granted) {
            LocalCarUiSession.toast(owner, "Allow Microphone permission for Maps on phone", Toast.LENGTH_LONG);
            return;
        }
        if (!isAvailable(context)) {
            LocalCarUiSession.toast(owner, "Voice search unavailable on this phone", Toast.LENGTH_SHORT);
            return;
        }
        final Context app = context.getApplicationContext() != null ? context.getApplicationContext() : context;
        try {
            final SpeechRecognizer recognizer = SpeechRecognizer.createSpeechRecognizer(app);
            activeRecognizer = recognizer;
            activeTimeout = () -> {
                if (activeRecognizer == recognizer) {
                    stopInternal();
                    LocalCarUiSession.toast(owner, "Didn't catch that", Toast.LENGTH_SHORT);
                }
            };
            recognizer.setRecognitionListener(new RecognitionListener() {
                @Override public void onReadyForSpeech(Bundle params) {}
                @Override public void onBeginningOfSpeech() {}
                @Override public void onRmsChanged(float rmsdB) {}
                @Override public void onBufferReceived(byte[] buffer) {}
                @Override public void onEndOfSpeech() {}
                @Override public void onPartialResults(Bundle partialResults) {}
                @Override public void onEvent(int eventType, Bundle params) {}

                @Override public void onError(int error) {
                    stopInternal();
                    LocalCarUiSession.toast(owner, errorMessage(error), Toast.LENGTH_SHORT);
                }

                @Override public void onResults(Bundle results) {
                    stopInternal();
                    ArrayList<String> matches = results == null
                            ? null : results.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION);
                    String query = firstNonBlank(matches);
                    submitQuery(owner, content, query);
                }
            });
            MAIN.postDelayed(activeTimeout, LISTEN_TIMEOUT_MS);
            LocalCarUiSession.toast(owner, "Listening\u2026", Toast.LENGTH_SHORT);
            Intent intent = new Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH);
            intent.putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM);
            intent.putExtra(RecognizerIntent.EXTRA_CALLING_PACKAGE, app.getPackageName());
            intent.putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1);
            intent.putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, false);
            recognizer.startListening(intent);
        } catch (RuntimeException unavailable) {
            stopInternal();
            LocalCarUiSession.toast(owner, "Voice search unavailable", Toast.LENGTH_SHORT);
        }
    }

    static void stop() {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            MAIN.post(NativeCarVoiceSearch::stopInternal);
            return;
        }
        stopInternal();
    }

    private static void stopInternal() {
        if (activeTimeout != null) {
            MAIN.removeCallbacks(activeTimeout);
            activeTimeout = null;
        }
        SpeechRecognizer recognizer = activeRecognizer;
        activeRecognizer = null;
        if (recognizer != null) {
            try {
                recognizer.cancel();
            } catch (RuntimeException ignored) {
                // Best-effort cleanup.
            }
            try {
                recognizer.destroy();
            } catch (RuntimeException ignored) {
                // Best-effort cleanup.
            }
        }
    }

    static String errorMessage(int error) {
        switch (error) {
            case SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS:
                return "Allow Microphone permission for Maps on phone";
            case SpeechRecognizer.ERROR_NO_MATCH:
            case SpeechRecognizer.ERROR_SPEECH_TIMEOUT:
                return "Didn't catch that";
            case SpeechRecognizer.ERROR_NETWORK:
            case SpeechRecognizer.ERROR_NETWORK_TIMEOUT:
                return "Voice search offline";
            case SpeechRecognizer.ERROR_AUDIO:
            case SpeechRecognizer.ERROR_RECOGNIZER_BUSY:
                return "Microphone busy";
            default:
                return "Voice search unavailable";
        }
    }

    static boolean submitQuery(final Object owner, ViewGroup content, String rawQuery) {
        String query = rawQuery == null ? "" : rawQuery.trim();
        if (query.isEmpty()) {
            LocalCarUiSession.toast(owner, "Didn't catch that", Toast.LENGTH_SHORT);
            return false;
        }
        LocalCarUiSession.toast(owner, "Searching: " + query, Toast.LENGTH_SHORT);
        final EditText searchField = findSearchEditText(content);
        if (searchField != null) {
            searchField.setText(query);
            searchField.setSelection(query.length());
            MAIN.postDelayed(() -> {
                if (LocalCarUiSession.owner() == owner && searchField.isAttachedToWindow()) {
                    searchField.onEditorAction(EditorInfo.IME_ACTION_SEARCH);
                }
            }, SUBMIT_DELAY_MS);
            return true;
        }
        Intent intent = new Intent(Intent.ACTION_VIEW, Uri.parse("geo:0,0?q=" + Uri.encode(query)));
        LocalCarUiSession.launch(owner, intent);
        return true;
    }

    private static String firstNonBlank(ArrayList<String> values) {
        if (values == null) return "";
        for (String value : values) {
            if (value != null && !value.trim().isEmpty()) return value.trim();
        }
        return "";
    }

    private static EditText findSearchEditText(ViewGroup root) {
        if (root == null) return null;
        EditText[] named = new EditText[1];
        EditText[] fallback = new EditText[1];
        findEditTexts(root, named, fallback);
        return named[0] != null ? named[0] : fallback[0];
    }

    private static void findEditTexts(View view, EditText[] named, EditText[] fallback) {
        if (view == null || !view.isShown() || named[0] != null) return;
        if (view instanceof EditText) {
            EditText editText = (EditText) view;
            if (SEARCH_EDIT_TEXT_ID.equals(NativeOccupiedAreas.name(editText))) {
                named[0] = editText;
                return;
            }
            if (fallback[0] == null) fallback[0] = editText;
            return;
        }
        if (view instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) view;
            for (int i = 0; i < group.getChildCount(); i++) {
                findEditTexts(group.getChildAt(i), named, fallback);
                if (named[0] != null) return;
            }
        }
    }

    static void resetForTesting() {
        stopInternal();
        availableOverrideForTesting = null;
        permissionOverrideForTesting = null;
        synchronized (NativeCarVoiceSearch.class) {
            attachedOwner = null;
            attachedContext = new WeakReference<>(null);
            attachedContent = new WeakReference<>(null);
        }
    }
}
