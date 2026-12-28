package com.upappllc.lettalk;

import android.content.Intent;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.RemoteException;
import android.speech.RecognitionService;
import android.speech.RecognizerIntent;
import android.speech.SpeechRecognizer;
import java.util.ArrayList;
import java.util.Collections;

/**
 * A pretend speech service for the tests, reached through Android's own SpeechRecognizer like Google's. It never listens.
 * English: "Good", then "Good morning". French: nothing heard. German: "Guten Tag", but only when told to stop.
 * Java on purpose: the test app runs this in its own process, where Kotlin's library isn't.
 */
public class PretendEars extends RecognitionService {
    private final Handler main = new Handler(Looper.getMainLooper());
    private String language = "";

    private static Bundle words(String text) {
        Bundle b = new Bundle();
        b.putStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION, new ArrayList<>(Collections.singletonList(text)));
        return b;
    }

    @Override protected void onStartListening(Intent intent, Callback callback) {
        String asked = intent.getStringExtra(RecognizerIntent.EXTRA_LANGUAGE);
        language = asked == null ? "" : asked.substring(0, 2);
        main.postDelayed(() -> {
            try {
                callback.readyForSpeech(new Bundle());
                if (language.equals("fr")) callback.error(SpeechRecognizer.ERROR_NO_MATCH);
                if (!language.equals("en")) return;
                callback.partialResults(words("Good"));
                main.postDelayed(() -> { try { callback.results(words("Good morning")); } catch (RemoteException ignored) { } }, 800);
            } catch (RemoteException ignored) { }
        }, 400);
    }

    @Override protected void onStopListening(Callback callback) {
        try { if (language.equals("de")) callback.results(words("Guten Tag")); } catch (RemoteException ignored) { }
    }

    @Override protected void onCancel(Callback callback) { main.removeCallbacksAndMessages(null); }
}
