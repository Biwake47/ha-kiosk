package it.biwake.hakiosk;

import android.content.Context;
import android.content.SharedPreferences;

/** Tutte le impostazioni dell'app, salvate nelle SharedPreferences. */
public final class Prefs {
    static final String DEFAULT_URL = "http://192.168.1.100:8123/dashboard-tablet/home";

    static final String URL = "url";
    static final String TIMEOUT_S = "timeout_s";
    static final String BRIGHTNESS = "brightness";
    static final String SLEEP_BRIGHTNESS = "sleep_brightness";
    static final String MOTION = "motion";
    static final String SENSITIVITY = "sensitivity";
    static final String INDICATOR = "indicator";
    static final String PIN = "pin";

    private final SharedPreferences sp;

    Prefs(Context ctx) {
        sp = ctx.getSharedPreferences("kiosk", Context.MODE_PRIVATE);
    }

    String url() { return sp.getString(URL, DEFAULT_URL); }

    /** Secondi senza movimento/tocchi prima di spegnere lo schermo. 0 = mai. */
    int timeoutSeconds() { return sp.getInt(TIMEOUT_S, 120); }

    /** Luminosità da sveglio, 1-100 %. 0 = usa quella di sistema. */
    int brightness() { return sp.getInt(BRIGHTNESS, 0); }

    /** Luminosità a riposo, 0-100 %. 0 = retroilluminazione al minimo/spenta + schermo nero. */
    int sleepBrightness() { return sp.getInt(SLEEP_BRIGHTNESS, 0); }

    boolean motionEnabled() { return sp.getBoolean(MOTION, true); }

    /** Sensibilità del sensore di movimento, 1 (bassa) - 10 (alta). */
    int sensitivity() { return sp.getInt(SENSITIVITY, 5); }

    boolean showIndicator() { return sp.getBoolean(INDICATOR, false); }

    String pin() { return sp.getString(PIN, ""); }

    SharedPreferences.Editor edit() { return sp.edit(); }

    /** Converte la sensibilità 1-10 nella quota di riquadri dell'immagine che devono cambiare. */
    static float changedFractionFor(int sensitivity) {
        int s = Math.max(1, Math.min(10, sensitivity));
        // 1 -> 10% dell'immagine, 5 -> ~2,6%, 10 -> 0,5%
        return (float) (0.10 * Math.pow(0.05, (s - 1) / 9.0));
    }
}
