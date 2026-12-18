package app.organicmaps.sdk.location;

import android.content.Context;
import android.hardware.Sensor;
import android.hardware.SensorEvent;
import android.hardware.SensorEventListener;
import android.hardware.SensorManager;
import android.os.SystemClock;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import app.organicmaps.sdk.util.log.Logger;
import java.util.Arrays;

/**
 * The accelerometer and the gyroscope of the phone for the navigation without GPS in the core.
 */
class MotionSensors implements SensorEventListener
{
  private static final String TAG = MotionSensors.class.getSimpleName();

  @NonNull
  private final SensorManager mSensorManager;

  @Nullable
  LocationHelper.LocalSensors mListener;
  private final float[] mAccel = new float[3];
  private long mAccelNs;
  private long mImuNs;

  @Nullable
  Sensor gyroscope()
  {
    final Sensor raw = mSensorManager.getDefaultSensor(Sensor.TYPE_GYROSCOPE_UNCALIBRATED);
    return raw != null ? raw : mSensorManager.getDefaultSensor(Sensor.TYPE_GYROSCOPE);
  }

  boolean hasRecentImu()
  {
    return mImuNs > 0 && SystemClock.elapsedRealtimeNanos() - mImuNs < 2_000_000_000L;
  }

  MotionSensors(@NonNull Context context)
  {
    mSensorManager = (SensorManager) context.getSystemService(Context.SENSOR_SERVICE);
  }

  void start(boolean gyroscope)
  {
    stop();
    final Sensor accel = mSensorManager.getDefaultSensor(Sensor.TYPE_ACCELEROMETER);
    final boolean accelRegistered =
        accel != null && mSensorManager.registerListener(this, accel, SensorManager.SENSOR_DELAY_GAME);
    Logger.i(TAG, "Subscribe accelerometer=" + accelRegistered + " gyroscope requested=" + gyroscope);
    if (!accelRegistered)
      Logger.e(TAG, "Cannot subscribe accelerometer");
    if (!gyroscope)
      return;
    // The core estimates the bias by itself, the calibrated sensor is only a fallback.
    final Sensor gyro = gyroscope();
    if (gyro == null || accel == null)
      Logger.e(TAG, "No gyroscope or accelerometer");
    else
    {
      final boolean registered = mSensorManager.registerListener(this, gyro, SensorManager.SENSOR_DELAY_GAME);
      Logger.i(TAG, "Subscribe gyroscope=" + registered + " type=" + gyro.getType());
      if (!registered)
        Logger.e(TAG, "Cannot subscribe gyroscope");
    }
  }

  void stop()
  {
    Logger.i(TAG, "Unsubscribe motion sensors");
    mSensorManager.unregisterListener(this);
    mAccelNs = mImuNs = 0;
  }

  @Override
  public void onSensorChanged(SensorEvent event)
  {
    if (NoGps.External.isEnabled())
      return;
    if (event.sensor.getType() == Sensor.TYPE_ACCELEROMETER)
    {
      mAccelNs = event.timestamp;
      System.arraycopy(event.values, 0, mAccel, 0, 3);
      NoGps.nativeOnAccel(event.timestamp, event.values[0], event.values[1], event.values[2]);
      return;
    }
    NoGps.nativeOnGyro(event.timestamp, event.values[0], event.values[1], event.values[2]);
    if (mAccelNs > 0 && Math.abs(event.timestamp - mAccelNs) < 200_000_000L)
    {
      mImuNs = event.timestamp;
      if (mListener != null)
        mListener.onImu(event.timestamp, Arrays.copyOf(event.values, 3), mAccel.clone());
    }
  }

  @Override
  public void onAccuracyChanged(Sensor sensor, int accuracy)
  {}
}
