# HA Kiosk

App Android fatta in casa per tenere la dashboard di Home Assistant a schermo intero su un tablet fisso.

## Cosa fa

- Apre la dashboard di HA a tutto schermo, senza barre di sistema. Il login di HA resta salvato.
- Tiene lo schermo acceso; dopo un tempo senza movimento lo oscura (nero + luminosità al minimo).
- **Sensore di movimento** con la fotocamera frontale: quando passa qualcuno lo schermo si riaccende.
  Le immagini vengono confrontate in memoria e scartate subito: niente viene salvato o inviato.
- Il primo tocco a schermo spento lo sveglia soltanto, senza premere nulla nella dashboard.
- Può diventare l'app **Home** del tablet: parte da sola all'accensione e il tasto Home riporta alla dashboard.
- Se HA non risponde (riavvio, Wi-Fi), riprova da sola ogni 10 secondi.
- Il tasto Indietro naviga dentro HA ma non chiude l'app.

## Impostazioni

**5 tocchi rapidi nell'angolo in basso a sinistra** aprono le impostazioni (opzionalmente protette da PIN):
indirizzo, timeout, luminosità da acceso e a riposo, sensibilità del movimento, pallino verde di test.

## Compilazione

Ogni push su `main` fa partire GitHub Actions, che compila l'APK e lo pubblica nelle **Releases**.
La chiave di firma non è nel repository: arriva dai secret `KEYSTORE_B64` (keystore in base64)
e `KEYSTORE_PASSWORD`. Con la stessa chiave gli aggiornamenti si installano sopra la versione precedente;
senza secret l'APK viene firmato con una chiave di debug temporanea.

## Installazione sul tablet

1. Scarica `HAKiosk-N.apk` dall'ultima Release e aprilo sul tablet (consenti l'installazione da origini sconosciute).
2. Apri HA Kiosk, consenti la fotocamera ed esegui il login di HA.
3. Impostazioni (5 tocchi in basso a sinistra) → "Scegli l'app Home predefinita" → HA Kiosk.
