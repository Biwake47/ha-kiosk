package it.biwake.hakiosk;

import android.annotation.SuppressLint;
import android.content.Context;
import android.graphics.ImageFormat;
import android.hardware.camera2.CameraAccessException;
import android.hardware.camera2.CameraCaptureSession;
import android.hardware.camera2.CameraCharacteristics;
import android.hardware.camera2.CameraDevice;
import android.hardware.camera2.CameraManager;
import android.hardware.camera2.CaptureRequest;
import android.hardware.camera2.params.StreamConfigurationMap;
import android.media.Image;
import android.media.ImageReader;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.SystemClock;
import android.util.Log;
import android.util.Size;

import java.nio.ByteBuffer;
import java.util.Collections;

/**
 * Sensore di movimento con la fotocamera frontale.
 * Le immagini restano in memoria per il solo confronto: niente viene salvato o inviato.
 * Ogni ~250 ms divide l'immagine in 32x24 riquadri, ne calcola la luminosità media
 * e la confronta con il fotogramma precedente: se cambiano abbastanza riquadri, c'è movimento.
 */
public class MotionDetector {
    private static final String TAG = "HAKioskMotion";

    public interface Listener {
        /** Chiamato su un thread in background. */
        void onMotion();

        /** Quota dell'immagine cambiata nell'ultima analisi e soglia attuale (per la taratura). */
        default void onLevel(float changed, float threshold) { }
    }

    private static final int GRID_W = 32;
    private static final int GRID_H = 24;
    private static final int PIXEL_DIFF = 20;        // differenza di luminosità media (0-255) per considerare cambiato un riquadro
    private static final long ANALYSIS_INTERVAL_MS = 250;
    private static final long RETRY_MS = 5000;

    private final Context ctx;
    private final Listener listener;

    private HandlerThread thread;
    private Handler bg;
    private CameraDevice camera;
    private CameraCaptureSession session;
    private ImageReader reader;

    private volatile boolean wanted;
    private volatile float changedFraction = 0.026f;
    private volatile long ignoreUntil;
    private int[] previous;
    private long lastAnalysis;

    public MotionDetector(Context ctx, Listener listener) {
        this.ctx = ctx.getApplicationContext();
        this.listener = listener;
    }

    public void setSensitivity(int sensitivity) {
        changedFraction = Prefs.changedFractionFor(sensitivity);
    }

    /** Ignora il movimento per un po' (es. quando lo schermo cambia luminosità e illumina la stanza). */
    public void ignoreFor(long ms) {
        ignoreUntil = SystemClock.elapsedRealtime() + ms;
        Handler h = bg;
        if (h != null) h.post(() -> { previous = null; lastOver = false; });
    }

    private final Runnable openRunnable = this::openCamera;

    /** Un solo thread per tutta la vita del sensore: apertura e chiusura restano in ordine. */
    private synchronized Handler handler() {
        if (bg == null) {
            thread = new HandlerThread("motion");
            thread.start();
            bg = new Handler(thread.getLooper());
        }
        return bg;
    }

    public void start() {
        if (wanted) return;
        wanted = true;
        Handler h = handler();
        h.removeCallbacks(openRunnable);
        h.post(openRunnable);
    }

    public void stop() {
        wanted = false;
        Handler h = handler();
        h.removeCallbacks(openRunnable);
        h.post(this::closeCamera);
    }

    /** Da chiamare quando l'activity viene distrutta. */
    public synchronized void release() {
        stop();
        if (thread != null) thread.quitSafely();
        thread = null;
        bg = null;
    }

    private String findFrontCamera(CameraManager mgr) throws CameraAccessException {
        String fallback = null;
        for (String id : mgr.getCameraIdList()) {
            CameraCharacteristics c = mgr.getCameraCharacteristics(id);
            Integer facing = c.get(CameraCharacteristics.LENS_FACING);
            if (facing != null && facing == CameraCharacteristics.LENS_FACING_FRONT) return id;
            if (fallback == null) fallback = id;
        }
        return fallback;
    }

    private int antibanding = -1;

    /** 50 Hz se la fotocamera lo supporta, altrimenti automatico, altrimenti niente. */
    private int chooseAntibanding(CameraCharacteristics c) {
        int[] modes = c.get(CameraCharacteristics.CONTROL_AE_AVAILABLE_ANTIBANDING_MODES);
        if (modes == null) return -1;
        int result = -1;
        for (int m : modes) {
            if (m == CameraCharacteristics.CONTROL_AE_ANTIBANDING_MODE_50HZ) return m;
            if (m == CameraCharacteristics.CONTROL_AE_ANTIBANDING_MODE_AUTO) result = m;
        }
        return result;
    }

    private Size chooseSize(CameraCharacteristics c) {
        StreamConfigurationMap map = c.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP);
        Size best = null;
        if (map != null) {
            Size[] sizes = map.getOutputSizes(ImageFormat.YUV_420_888);
            if (sizes != null) {
                // La più piccola con almeno 320 px di larghezza; basta e avanza per il confronto.
                for (Size s : sizes) {
                    if (s.getWidth() < 320) continue;
                    if (best == null || (long) s.getWidth() * s.getHeight() < (long) best.getWidth() * best.getHeight()) best = s;
                }
                if (best == null && sizes.length > 0) best = sizes[0];
            }
        }
        return best != null ? best : new Size(640, 480);
    }

    @SuppressLint("MissingPermission")
    private void openCamera() {
        if (!wanted || camera != null || reader != null) return;
        Handler handler = bg;
        if (handler == null) return;
        try {
            CameraManager mgr = (CameraManager) ctx.getSystemService(Context.CAMERA_SERVICE);
            String id = findFrontCamera(mgr);
            if (id == null) {
                Log.w(TAG, "Nessuna fotocamera trovata");
                return;
            }
            CameraCharacteristics chars = mgr.getCameraCharacteristics(id);
            antibanding = chooseAntibanding(chars);
            Size size = chooseSize(chars);
            reader = ImageReader.newInstance(size.getWidth(), size.getHeight(), ImageFormat.YUV_420_888, 2);
            reader.setOnImageAvailableListener(r -> {
                Image img = null;
                try {
                    img = r.acquireLatestImage();
                    if (img == null) return;
                    long now = SystemClock.elapsedRealtime();
                    if (now - lastAnalysis >= ANALYSIS_INTERVAL_MS) {
                        lastAnalysis = now;
                        analyze(img, now);
                    }
                } catch (Exception e) {
                    Log.w(TAG, "Analisi fallita", e);
                } finally {
                    if (img != null) img.close();
                }
            }, handler);

            mgr.openCamera(id, new CameraDevice.StateCallback() {
                @Override public void onOpened(CameraDevice cam) {
                    if (!wanted) { cam.close(); closeCamera(); return; }
                    camera = cam;
                    startSession();
                }
                @Override public void onDisconnected(CameraDevice cam) {
                    cam.close();
                    camera = null;
                    scheduleRetry();
                }
                @Override public void onError(CameraDevice cam, int error) {
                    Log.w(TAG, "Errore fotocamera " + error);
                    cam.close();
                    camera = null;
                    scheduleRetry();
                }
            }, handler);
        } catch (Exception e) {
            Log.w(TAG, "Apertura fotocamera fallita", e);
            scheduleRetry();
        }
    }

    @SuppressWarnings("deprecation")
    private void startSession() {
        try {
            camera.createCaptureSession(Collections.singletonList(reader.getSurface()),
                    new CameraCaptureSession.StateCallback() {
                        @Override public void onConfigured(CameraCaptureSession s) {
                            if (!wanted || camera == null) { s.close(); return; }
                            session = s;
                            try {
                                CaptureRequest.Builder b = camera.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW);
                                b.addTarget(reader.getSurface());
                                b.set(CaptureRequest.CONTROL_MODE, CaptureRequest.CONTROL_MODE_AUTO);
                                // Anti-sfarfallio luci (in Italia rete a 50 Hz)
                                if (antibanding >= 0) b.set(CaptureRequest.CONTROL_AE_ANTIBANDING_MODE, antibanding);
                                s.setRepeatingRequest(b.build(), null, bg);
                            } catch (Exception e) {
                                Log.w(TAG, "Avvio cattura fallito", e);
                                scheduleRetry();
                            }
                        }
                        @Override public void onConfigureFailed(CameraCaptureSession s) {
                            Log.w(TAG, "Configurazione sessione fallita");
                            scheduleRetry();
                        }
                    }, bg);
        } catch (Exception e) {
            Log.w(TAG, "Creazione sessione fallita", e);
            scheduleRetry();
        }
    }

    private void scheduleRetry() {
        closeCamera();
        Handler h = bg;
        if (wanted && h != null) {
            h.removeCallbacks(openRunnable);
            h.postDelayed(openRunnable, RETRY_MS);
        }
    }

    private void closeCamera() {
        try { if (session != null) session.close(); } catch (Exception ignored) { }
        try { if (camera != null) camera.close(); } catch (Exception ignored) { }
        try { if (reader != null) reader.close(); } catch (Exception ignored) { }
        session = null;
        camera = null;
        reader = null;
        previous = null;
    }

    private void analyze(Image img, long now) {
        Image.Plane plane = img.getPlanes()[0]; // canale Y = luminosità
        ByteBuffer buf = plane.getBuffer();
        int rowStride = plane.getRowStride();
        int pixStride = plane.getPixelStride();
        int w = img.getWidth();
        int h = img.getHeight();
        int limit = buf.limit();

        int[] sum = new int[GRID_W * GRID_H];
        int[] count = new int[GRID_W * GRID_H];
        for (int y = 0; y < h; y += 2) {
            int row = y * rowStride;
            int gy = y * GRID_H / h;
            for (int x = 0; x < w; x += 2) {
                int idx = row + x * pixStride;
                if (idx >= limit) break;
                int cell = gy * GRID_W + (x * GRID_W / w);
                sum[cell] += buf.get(idx) & 0xFF;
                count[cell]++;
            }
        }
        int[] cur = new int[GRID_W * GRID_H];
        for (int i = 0; i < cur.length; i++) cur[i] = count[i] == 0 ? 0 : sum[i] / count[i];

        int[] prev = previous;
        previous = cur;
        if (prev == null || now < ignoreUntil) return;

        // Lo sfarfallio delle luci (50 Hz) crea bande orizzontali che cambiano a ogni fotogramma,
        // e l'esposizione automatica schiarisce/scurisce tutta l'immagine. Per ogni riga della griglia
        // si toglie la variazione mediana: resta solo ciò che cambia in una parte della riga, cioè il movimento.
        int changed = 0;
        int[] rowDiff = new int[GRID_W];
        for (int gy = 0; gy < GRID_H; gy++) {
            int base = gy * GRID_W;
            for (int gx = 0; gx < GRID_W; gx++) rowDiff[gx] = cur[base + gx] - prev[base + gx];
            int[] sorted = rowDiff.clone();
            java.util.Arrays.sort(sorted);
            int median = (sorted[GRID_W / 2 - 1] + sorted[GRID_W / 2]) / 2;
            for (int gx = 0; gx < GRID_W; gx++) {
                if (Math.abs(rowDiff[gx] - median) > PIXEL_DIFF) changed++;
            }
        }

        float level = changed / (float) cur.length;
        listener.onLevel(level, changedFraction);
        boolean over = changed >= Math.max(2, Math.round(changedFraction * cur.length));
        // Serve superare la soglia in due analisi di fila: un singolo fotogramma disturbato non conta.
        if (over && lastOver) listener.onMotion();
        lastOver = over;
    }

    private boolean lastOver;
}
