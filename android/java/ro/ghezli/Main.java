package ro.ghezli;

import android.app.Activity;
import android.hardware.*;
import android.os.Bundle;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.webkit.*;

/** Afișează jocul din assets și îi trimite înclinarea citită direct de la accelerometru. */
public class Main extends Activity implements SensorEventListener {
  private WebView web;
  private SensorManager sensors;
  private long last;
  private float z, all;
  private boolean ready;

  @Override protected void onCreate(Bundle b) {
    super.onCreate(b);
    getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
    web = new WebView(this);
    web.setBackgroundColor(0xffffcf33);
    web.setVerticalScrollBarEnabled(false);
    WebSettings s = web.getSettings();
    s.setJavaScriptEnabled(true);
    s.setDomStorageEnabled(true);
    s.setTextZoom(100);
    s.setMediaPlaybackRequiresUserGesture(false);
    web.setWebViewClient(new WebViewClient() {
      @Override public void onPageFinished(WebView v, String url) { ready = true; }
      // Dacă motorul web cade, redeschide jocul în loc să închidă aplicația. Scorul e salvat între runde.
      @Override public boolean onRenderProcessGone(WebView v, RenderProcessGoneDetail d) {
        ready = false;
        ((ViewGroup) v.getParent()).removeView(v);
        v.destroy();
        recreate();
        return true;
      }
    });
    setContentView(web);
    web.loadUrl("file:///android_asset/index.html");
    sensors = (SensorManager) getSystemService(SENSOR_SERVICE);
  }

  @Override protected void onResume() {
    super.onResume();
    web.onResume();
    Sensor a = sensors.getDefaultSensor(Sensor.TYPE_ACCELEROMETER);
    if (a != null) sensors.registerListener(this, a, SensorManager.SENSOR_DELAY_GAME);
  }

  @Override protected void onPause() {
    sensors.unregisterListener(this);
    web.onPause();
    super.onPause();
  }

  @Override public void onSensorChanged(SensorEvent e) {
    float x = e.values[0], y = e.values[1], n = (float) Math.sqrt(x * x + y * y + e.values[2] * e.values[2]);
    z += (e.values[2] - z) * .3f; // netezește tremuratul mâinii
    all += (n - all) * .3f;
    if (!ready || e.timestamp - last < 50_000_000L || all < 1) return;
    last = e.timestamp;
    web.evaluateJavascript("window.inclinare&&inclinare(" + Math.max(-1, Math.min(1, z / all)) + ")", null);
  }

  @Override public void onAccuracyChanged(Sensor s, int a) {}

  @Override public void onBackPressed() {
    web.evaluateJavascript("window.inapoi?inapoi():false", r -> { if (!"true".equals(r)) finish(); });
  }
}
