package it.biwake.hakiosk;

import android.app.Activity;
import android.content.ActivityNotFoundException;
import android.content.Intent;
import android.graphics.Typeface;
import android.os.Bundle;
import android.provider.Settings;
import android.text.InputType;
import android.view.View;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;

/** Schermata impostazioni, costruita via codice per non dipendere da librerie esterne. */
public class SettingsActivity extends Activity {

    private Prefs prefs;
    private LinearLayout list;

    private EditText url, timeout, brightness, sleepBrightness, sensitivity, pin;
    private Switch motion, indicator;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        prefs = new Prefs(this);

        ScrollView scroll = new ScrollView(this);
        list = new LinearLayout(this);
        list.setOrientation(LinearLayout.VERTICAL);
        int p = dp(24);
        list.setPadding(p, p, p, p);
        scroll.addView(list);
        setContentView(scroll);

        section("Pagina");
        url = field("Indirizzo della dashboard", prefs.url(), InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);

        section("Schermo");
        timeout = field("Spegni dopo quanti secondi senza movimento (0 = mai)",
                String.valueOf(prefs.timeoutSeconds()), InputType.TYPE_CLASS_NUMBER);
        brightness = field("Luminosità da acceso, 1-100 % (0 = quella di sistema)",
                String.valueOf(prefs.brightness()), InputType.TYPE_CLASS_NUMBER);
        sleepBrightness = field("Luminosità a riposo, 0-100 % (0 = schermo nero al minimo)",
                String.valueOf(prefs.sleepBrightness()), InputType.TYPE_CLASS_NUMBER);

        section("Sensore di movimento (fotocamera frontale)");
        motion = toggle("Risveglia lo schermo quando passa qualcuno", prefs.motionEnabled());
        sensitivity = field("Sensibilità, 1 (bassa) - 10 (alta)",
                String.valueOf(prefs.sensitivity()), InputType.TYPE_CLASS_NUMBER);
        indicator = toggle("Modalità taratura: pallino verde quando rileva movimento e percentuale di immagine che cambia",
                prefs.showIndicator());

        section("Sicurezza");
        pin = field("PIN per aprire queste impostazioni (vuoto = nessun PIN)", prefs.pin(),
                InputType.TYPE_CLASS_NUMBER | InputType.TYPE_NUMBER_VARIATION_PASSWORD);
        hint("Per tornare qui: 5 tocchi rapidi nell'angolo in basso a sinistra della dashboard.");

        Button save = button("Salva e torna alla dashboard");
        save.setOnClickListener(v -> {
            if (save()) finish();
        });

        Button reload = button("Ricarica la pagina");
        reload.setOnClickListener(v -> {
            if (save()) {
                MainActivity.reloadRequested = true;
                finish();
            }
        });

        section("Android");
        Button home = button("Scegli l'app Home predefinita");
        home.setOnClickListener(v -> open(new Intent(Settings.ACTION_HOME_SETTINGS)));
        hint("Imposta HA Kiosk come app Home: parte da sola all'accensione e il tasto Home riporta qui. "
                + "Per uscire dal kiosk, torna qui e scegli il launcher originale.");

        Button sys = button("Apri le impostazioni di Android");
        sys.setOnClickListener(v -> open(new Intent(Settings.ACTION_SETTINGS)));

        hint("Versione " + versionName());
    }

    private boolean save() {
        String u = url.getText().toString().trim();
        if (!u.startsWith("http://") && !u.startsWith("https://")) {
            Toast.makeText(this, "L'indirizzo deve iniziare con http:// o https://", Toast.LENGTH_LONG).show();
            return false;
        }
        prefs.edit()
                .putString(Prefs.URL, u)
                .putInt(Prefs.TIMEOUT_S, clamp(timeout, 0, 86400, 120))
                .putInt(Prefs.BRIGHTNESS, clamp(brightness, 0, 100, 0))
                .putInt(Prefs.SLEEP_BRIGHTNESS, clamp(sleepBrightness, 0, 100, 0))
                .putBoolean(Prefs.MOTION, motion.isChecked())
                .putInt(Prefs.SENSITIVITY, clamp(sensitivity, 1, 10, 5))
                .putBoolean(Prefs.INDICATOR, indicator.isChecked())
                .putString(Prefs.PIN, pin.getText().toString().trim())
                .apply();
        return true;
    }

    private void open(Intent i) {
        try {
            startActivity(i);
        } catch (ActivityNotFoundException e) {
            Toast.makeText(this, "Schermata non disponibile su questo tablet", Toast.LENGTH_SHORT).show();
        }
    }

    private String versionName() {
        try {
            return getPackageManager().getPackageInfo(getPackageName(), 0).versionName;
        } catch (Exception e) {
            return "?";
        }
    }

    // ---------------------------------------------------------------- costruzione interfaccia

    private void section(String title) {
        TextView t = new TextView(this);
        t.setText(title);
        t.setTextSize(20);
        t.setTypeface(Typeface.DEFAULT_BOLD);
        t.setPadding(0, dp(24), 0, dp(8));
        list.addView(t);
    }

    private EditText field(String label, String value, int inputType) {
        TextView l = new TextView(this);
        l.setText(label);
        l.setPadding(0, dp(8), 0, 0);
        list.addView(l);
        EditText e = new EditText(this);
        e.setText(value);
        e.setInputType(inputType);
        e.setSingleLine(true);
        list.addView(e, new LinearLayout.LayoutParams(-1, -2));
        return e;
    }

    private Switch toggle(String label, boolean checked) {
        Switch s = new Switch(this);
        s.setText(label);
        s.setChecked(checked);
        s.setPadding(0, dp(12), 0, dp(12));
        list.addView(s, new LinearLayout.LayoutParams(-1, -2));
        return s;
    }

    private Button button(String label) {
        Button b = new Button(this);
        b.setText(label);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
        lp.topMargin = dp(8);
        list.addView(b, lp);
        return b;
    }

    private void hint(String text) {
        TextView t = new TextView(this);
        t.setText(text);
        t.setAlpha(0.7f);
        t.setPadding(0, dp(4), 0, dp(4));
        list.addView(t);
    }

    private int clamp(EditText e, int min, int max, int def) {
        try {
            int v = Integer.parseInt(e.getText().toString().trim());
            return Math.max(min, Math.min(max, v));
        } catch (NumberFormatException ex) {
            return def;
        }
    }

    private int dp(int v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }
}
