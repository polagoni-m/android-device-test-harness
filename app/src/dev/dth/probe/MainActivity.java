package dev.dth.probe;

import android.app.Activity;
import android.hardware.Sensor;
import android.hardware.SensorEvent;
import android.hardware.SensorEventListener;
import android.hardware.SensorManager;
import android.os.Bundle;
import android.os.Process;
import android.util.Log;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.widget.TextView;

import java.util.Locale;

/**
 * Device-under-test probe for the harness. Everything it does is observable
 * from the host through logcat (tag DTH_PROBE):
 *
 *   mode=idle    (default) just start and log
 *   mode=crash   throw an uncaught exception on the main thread
 *   mode=sensor  register an accelerometer listener and log samples
 *
 * Touch-down and key events are always logged, so the host can verify
 * `input tap` / `input keyevent` injection end to end.
 */
public class MainActivity extends Activity implements SensorEventListener {
    static final String TAG = "DTH_PROBE";

    private SensorManager sensorManager;
    private boolean listening;
    private int sensorSamples;
    private String mode;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        TextView tv = new TextView(this);
        tv.setText("DTH probe");
        setContentView(tv);

        mode = getIntent().getStringExtra("mode");
        if (mode == null) {
            mode = "idle";
        }
        Log.i(TAG, "STARTED mode=" + mode + " pid=" + Process.myPid());

        if ("crash".equals(mode)) {
            tv.post(new Crasher());
        }
    }

    // Named (not anonymous) class: d8 from build-tools 34 rejects the
    // anonymous-class metadata that JDK 21's javac emits.
    static final class Crasher implements Runnable {
        @Override
        public void run() {
            throw new IllegalStateException("DTH_PROBE intentional crash");
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        if ("sensor".equals(mode)) {
            sensorManager = (SensorManager) getSystemService(SENSOR_SERVICE);
            Sensor accel = sensorManager.getDefaultSensor(Sensor.TYPE_ACCELEROMETER);
            if (accel == null) {
                Log.w(TAG, "SENSOR_MISSING type=accelerometer");
                return;
            }
            Log.i(TAG, "SENSOR_REGISTERED name=" + accel.getName().replace(' ', '_'));
            listening = sensorManager.registerListener(this, accel, SensorManager.SENSOR_DELAY_NORMAL);
        }
    }

    @Override
    protected void onPause() {
        super.onPause();
        if (listening) {
            sensorManager.unregisterListener(this);
            listening = false;
        }
    }

    @Override
    public void onSensorChanged(SensorEvent event) {
        // Log every 3rd sample to keep logcat volume reasonable.
        if (sensorSamples++ % 3 == 0) {
            Log.i(TAG, String.format(Locale.US, "SENSOR accel x=%.3f y=%.3f z=%.3f",
                    event.values[0], event.values[1], event.values[2]));
        }
    }

    @Override
    public void onAccuracyChanged(Sensor sensor, int accuracy) {
    }

    @Override
    public boolean onTouchEvent(MotionEvent ev) {
        if (ev.getActionMasked() == MotionEvent.ACTION_DOWN) {
            Log.i(TAG, String.format(Locale.US, "TOUCH x=%d y=%d",
                    Math.round(ev.getRawX()), Math.round(ev.getRawY())));
        }
        return true;
    }

    @Override
    public boolean onKeyDown(int keyCode, KeyEvent event) {
        Log.i(TAG, "KEY code=" + keyCode);
        return super.onKeyDown(keyCode, event);
    }
}
