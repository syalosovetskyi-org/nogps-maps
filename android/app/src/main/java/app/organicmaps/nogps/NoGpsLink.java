package app.organicmaps.nogps;

import android.app.Service;
import android.content.Intent;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.content.pm.Signature;
import android.os.Binder;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.Parcel;
import android.os.RemoteException;
import android.os.SystemClock;
import app.organicmaps.MwmApplication;
import app.organicmaps.sdk.location.NoGps;
import app.organicmaps.sdk.util.log.Logger;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/** Optional local IPC. Binding alone never starts navigation or changes the active sensors. */
public final class NoGpsLink extends Service
{
  private static final String TAG = "NoGpsLink";
  private final Handler mMain = new Handler(Looper.getMainLooper());
  private Endpoint mCurrent;

  @SuppressWarnings("deprecation")
  private void enforceCaller()
  {
    final int uid = Binder.getCallingUid();
    final PackageManager pm = getPackageManager();
    try
    {
      final String[] packages = pm.getPackagesForUid(uid);
      if (packages == null || packages.length != 1 || !LinkCaller.PACKAGE.equals(packages[0]))
        throw new SecurityException("Unknown or shared UID");
      final PackageInfo info;
      final Signature[] signatures;
      if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P)
      {
        info = pm.getPackageInfo(LinkCaller.PACKAGE, PackageManager.GET_SIGNING_CERTIFICATES);
        signatures = info.signingInfo == null ? null : info.signingInfo.getApkContentsSigners();
      }
      else
      {
        info = pm.getPackageInfo(LinkCaller.PACKAGE, PackageManager.GET_SIGNATURES);
        signatures = info.signatures;
      }
      if (info.applicationInfo == null || info.applicationInfo.uid != uid || signatures == null
          || signatures.length != 1 || !LinkCaller.allowed(packages, signatures[0].toByteArray(), LinkCaller.PINS))
        throw new SecurityException("Untrusted package or certificate");
    }
    catch (PackageManager.NameNotFoundException | SecurityException e)
    {
      Logger.w(TAG, "Denied sensor call from uid " + uid, e);
      throw new SecurityException("NoGpsLink access denied");
    }
  }

  @Override
  public IBinder onBind(Intent intent)
  {
    mCurrent = new Endpoint();
    return mCurrent;
  }

  @Override
  public boolean onUnbind(Intent intent)
  {
    mCurrent = null;
    MwmApplication.from(this).getSensorLink().unbindIpc();
    return false;
  }

  private final class Endpoint extends INoGpsLink.Stub
  {
    @Override
    public boolean onTransact(int code, Parcel data, Parcel reply, int flags) throws RemoteException
    {
      // Before decoding arrays and before switching to the main thread (which would lose the caller UID).
      if (code >= FIRST_CALL_TRANSACTION && code <= LAST_CALL_TRANSACTION)
        enforceCaller();
      return super.onTransact(code, data, reply, flags);
    }

    private <T> T call(Callable<T> action) throws RemoteException
    {
      final FutureTask<T> task = new FutureTask<>(() -> {
        if (mCurrent != this)
          throw new IllegalStateException("Expired binding");
        return action.call();
      });
      mMain.post(task);
      try
      {
        return task.get(2, TimeUnit.SECONDS);
      }
      catch (InterruptedException | ExecutionException | TimeoutException e)
      {
        task.cancel(false);
        if (e instanceof InterruptedException)
          Thread.currentThread().interrupt();
        Logger.w(TAG, "Sensor dispatch failed", e);
        throw new RemoteException("NoGpsLink dispatch failed");
      }
    }

    private boolean push(PeerWire.Frame frame) throws RemoteException
    {
      return call(() -> {
        final SensorFrames frames = MwmApplication.from(NoGpsLink.this).getSensorLink().ipc();
        return frames != null && frame.deliver(frames, SystemClock.elapsedRealtimeNanos(), false);
      });
    }

    @Override
    public boolean pushImu(long[] ns, float[] gyro, float[] accel) throws RemoteException
    {
      return push((frames, now, local) -> frames.imu(ns, gyro, accel, now));
    }

    @Override
    public boolean pushSpeed(int kmh, long ms) throws RemoteException
    {
      return push((frames, now, local) -> frames.speed(kmh, ms, now / SensorFrames.NS_PER_MS, local));
    }

    @Override
    public boolean pushFix(double lat, double lon, float acc, long ms, boolean gps) throws RemoteException
    {
      return pushPosition(lat, lon, acc, ms, gps ? GPS : NETWORK, false, Float.NaN, Float.NaN);
    }

    @Override
    public boolean pushPosition(double lat, double lon, float acc, long ms, int source, boolean rejected,
                                float bearing, float speed) throws RemoteException
    {
      return push((frames, now, local) -> frames.fix(source, rejected, lat, lon, acc, ms, bearing, speed,
                                                     now / SensorFrames.NS_PER_MS));
    }

    @Override
    public Bundle getStatus() throws RemoteException
    {
      return call(() -> {
        final Bundle result = new Bundle();
        final SensorFrames frames = MwmApplication.from(NoGpsLink.this).getSensorLink().ipc();
        result.putBoolean("ready", frames != null);
        result.putBoolean("active", frames != null && frames.active(SystemClock.elapsedRealtime()));
        if (frames != null)
        {
          final NoGps.Status s = NoGps.getStatus();
          result.putString("source", s.getSource().name());
          result.putInt("speedKmh", s.speedKmh);
          result.putString("calibration", s.getCalibration().name());
        }
        return result;
      });
    }
  }
}
