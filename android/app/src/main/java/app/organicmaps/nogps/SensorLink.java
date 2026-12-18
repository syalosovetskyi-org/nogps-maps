package app.organicmaps.nogps;

import android.content.Context;
import android.content.SharedPreferences;
import android.location.Location;
import android.location.LocationManager;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import androidx.annotation.NonNull;
import androidx.core.location.LocationCompat;
import app.organicmaps.R;
import app.organicmaps.sdk.location.LocationHelper;
import app.organicmaps.sdk.location.NoGps;
import app.organicmaps.sdk.util.log.Logger;

/** Owned by the application. All transitions and SDK calls run on the main thread. */
public final class SensorLink implements LocationHelper.LocalSensors, SensorFrames.Sink
{
  private static final String TAG = "SensorLink";
  private final Handler mMain = new Handler(Looper.getMainLooper());
  private final LocationHelper mHelper;
  private final SharedPreferences mPrefs;
  private final boolean mHasGyro;
  private boolean mBackgroundSensorsOnly;
  private final Runnable mCheck = this::check;
  private SensorFrames.Role mRole;
  private PeerConnection mPeer;
  private SensorFrames mFrames = new SensorFrames(this);
  private boolean mConnected;
  private boolean mFailed;
  private long mSentSpeedMs;
  private long mLastSentImuMs;

  public SensorLink(Context context, LocationHelper helper)
  {
    mHelper = helper;
    mHasGyro = helper.hasGyroscope();
    mPrefs = context.getSharedPreferences("nogps_peer", Context.MODE_PRIVATE);
    mRole = SensorFrames.Role.valueOf(mPrefs.getString("role", SensorFrames.Role.LOCAL.name()));
  }

  public void setBackgroundSensorsOnly(boolean background)
  {
    mBackgroundSensorsOnly = background;
  }

  SensorFrames.Motion motion(NoGps.Status status)
  {
    return SensorFrames.motion(mHasGyro, status.inertialEnabled, mHelper.hasRecentImu(),
                               NoGps.External.isEnabled() && mFrames.active(SystemClock.elapsedRealtime()));
  }

  public int motionWarning(NoGps.Status status)
  {
    return switch (motion(status))
    {
      case MISSING -> R.string.nogps_no_gyro_short;
      case WAITING -> R.string.nogps_no_imu;
      case LIVE, OFF -> 0;
    };
  }

  SensorFrames.Role role()
  {
    return mRole;
  }

  void configure(SensorFrames.Role role, String address, String code)
  {
    stop();
    mPrefs.edit().clear().putString("role", role.name()).putString("address", address).putString("code", code).apply();
    mRole = role;
    if (role != SensorFrames.Role.LOCAL)
    {
      if (!NoGps.getStatus().inertialEnabled)
        NoGps.nativeSetInertialNavigationEnabled(true);
      start();
    }
  }

  public void start()
  {
    if (!NoGps.getStatus().inertialEnabled)
      return;
    if (!mHelper.isActive())
      mHelper.startLocal();
    if (mPeer != null || mRole == SensorFrames.Role.LOCAL)
      return;
    mFailed = false;
    mPeer = new PeerConnection(this, mPrefs.getString("address", ""), mPrefs.getString("code", ""),
                               mRole == SensorFrames.Role.SEND);
    mPeer.start();
  }

  public void stop()
  {
    if (mPeer != null)
    {
      mPeer.stop();
      disconnected(mPeer);
      mPeer = null;
    }
    else
      fallback();
  }

  void connected(PeerConnection peer)
  {
    if (peer != mPeer)
      return;
    Logger.i(TAG, "Paired NonGPS connected, role " + mRole);
    mConnected = true;
    mFailed = false;
    if (mRole == SensorFrames.Role.SEND)
    {
      mSentSpeedMs = mLastSentImuMs = 0;
      mHelper.setLocalSensorsListener(this);
      check();
    }
  }

  void disconnected(PeerConnection peer)
  {
    if (peer != mPeer)
      return;
    mConnected = false;
    mFailed = true;
    mHelper.setLocalSensorsListener(null);
    fallback();
  }

  void receive(PeerConnection peer, PeerWire.Frame frame)
  {
    if (peer == mPeer && mConnected && mRole.receives() && mHelper.isActive())
      frame.deliver(mFrames, SystemClock.elapsedRealtimeNanos(), mRole == SensorFrames.Role.RECEIVE_LOCAL_OBD);
  }

  // Optional IPC cannot override a chosen Bluetooth role.
  SensorFrames ipc()
  {
    return mRole == SensorFrames.Role.LOCAL && mHelper.isActive() && NoGps.getStatus().inertialEnabled
               ? mFrames : null;
  }

  void unbindIpc()
  {
    if (mRole == SensorFrames.Role.LOCAL)
      fallback();
  }

  private void check()
  {
    if (mRole == SensorFrames.Role.SEND && mConnected)
    {
      final NoGps.Status s = NoGps.getStatus();
      if (s.hasCarData() && s.speedTimeMs > mSentSpeedMs)
      {
        mSentSpeedMs = s.speedTimeMs;
        mPeer.send(PeerWire.speed(s.speedKmh, s.speedTimeMs));
      }
      mMain.postDelayed(mCheck, 100);
    }
    else if (mFrames.active(SystemClock.elapsedRealtime()))
      mMain.postDelayed(mCheck, 200);
    else
      fallback();
  }

  private void fallback()
  {
    mMain.removeCallbacks(mCheck);
    mFrames = new SensorFrames(this);
    if (!NoGps.External.isEnabled())
      return;
    Logger.i(TAG, "External IMU lost, returning to local sensors");
    final boolean running = mHelper.isActive();
    mHelper.stop();
    NoGps.External.setEnabled(false);
    if (running)
    {
      if (mBackgroundSensorsOnly)
        mHelper.startInertialOnly();
      else
        mHelper.startLocal();
    }
  }

  @Override
  public void imu(long ns, float[] gyro, float[] accel, int offset)
  {
    if (!NoGps.External.isEnabled())
    {
      // Stop before changing the flag so that the old delegate closes its own sensors and adapter.
      mHelper.stop();
      NoGps.External.setEnabled(true, mRole == SensorFrames.Role.RECEIVE_LOCAL_OBD);
      mHelper.startExternal();
      mMain.postDelayed(mCheck, 200);
    }
    NoGps.External.onAccel(ns, accel[offset], accel[offset + 1], accel[offset + 2]);
    NoGps.External.onGyro(ns, gyro[offset], gyro[offset + 1], gyro[offset + 2]);
  }

  @Override
  public void speed(int kmh, long ms)
  {
    NoGps.External.onCarSpeed(kmh, ms);
  }

  @Override
  public void fix(boolean gps, double lat, double lon, float accuracy, long ms, float bearing, float speed)
  {
    final Location fix = new Location(gps ? LocationManager.GPS_PROVIDER : LocationManager.NETWORK_PROVIDER);
    fix.setLatitude(lat);
    fix.setLongitude(lon);
    fix.setAccuracy(accuracy);
    fix.setTime(System.currentTimeMillis() - (SystemClock.elapsedRealtime() - ms));
    fix.setElapsedRealtimeNanos(ms * SensorFrames.NS_PER_MS);
    if (Float.isFinite(bearing))
      fix.setBearing(bearing);
    if (Float.isFinite(speed))
      fix.setSpeed(speed);
    NoGps.External.onFix(fix);
  }

  @Override
  public void onImu(long ns, float[] gyro, float[] accel)
  {
    mLastSentImuMs = ns / SensorFrames.NS_PER_MS;
    mPeer.send(PeerWire.imu(ns, gyro, accel));
  }

  @Override
  public void onFix(@NonNull Location location)
  {
    final boolean gps = LocationManager.GPS_PROVIDER.equals(location.getProvider());
    if ((!gps && !LocationManager.NETWORK_PROVIDER.equals(location.getProvider())) || LocationCompat.isMock(location)
        || (gps && NoGps.getStatus().gpsSpoofed))
      return;
    mPeer.send(PeerWire.fix(gps ? SensorFrames.GPS : SensorFrames.NETWORK, location.getLatitude(),
                            location.getLongitude(), location.getAccuracy(),
                            location.getElapsedRealtimeNanos() / SensorFrames.NS_PER_MS,
                            location.hasBearing() ? location.getBearing() : Float.NaN,
                            location.hasSpeed() ? location.getSpeed() : Float.NaN));
  }

  public boolean streaming()
  {
    final long now = SystemClock.elapsedRealtime();
    return mConnected && (mRole == SensorFrames.Role.SEND ? SensorFrames.fresh(mLastSentImuMs, now)
                                                         : mFrames.active(now));
  }

  public int stateText()
  {
    if (mRole == SensorFrames.Role.LOCAL)
      return NoGps.External.isEnabled() ? R.string.nogps_link_ipc : R.string.nogps_link_local;
    if (mPeer == null)
      return R.string.nogps_link_off;
    if (!mConnected)
      return mFailed ? R.string.nogps_link_retry : R.string.nogps_link_wait;
    if (!streaming())
      return R.string.nogps_link_no_imu;
    return mRole == SensorFrames.Role.SEND ? R.string.nogps_link_sending : R.string.nogps_link_receiving;
  }
}
