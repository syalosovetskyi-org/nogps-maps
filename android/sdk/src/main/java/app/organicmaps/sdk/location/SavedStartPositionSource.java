package app.organicmaps.sdk.location;

import android.content.Context;
import android.content.SharedPreferences;
import android.location.Location;
import androidx.annotation.NonNull;
import androidx.annotation.UiThread;
import app.organicmaps.sdk.util.log.Logger;

/**
 * The last position the app has shown, kept over restarts: the start position when there is no other one.
 */
final class SavedStartPositionSource implements StartPositionSource
{
  private static final String TAG = SavedStartPositionSource.class.getSimpleName();
  private static final String PREFS = "nogps_start_position";
  private static final String KEY_LAT = "lat";
  private static final String KEY_LON = "lon";
  private static final String KEY_ACCURACY = "accuracy";
  private static final String KEY_TIME = "time";
  // Not every second while the car drives.
  static final long SAVE_INTERVAL_MS = 60_000;

  @NonNull
  private final SharedPreferences mPrefs;
  private long mSavedAtMs;

  SavedStartPositionSource(@NonNull Context context)
  {
    mPrefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
  }

  @NonNull
  @Override
  public String getName()
  {
    return "saved";
  }

  @UiThread
  @Override
  public void request(@NonNull Callback callback)
  {
    if (!mPrefs.contains(KEY_TIME))
    {
      callback.onStartPositionUnavailable(this, "no position saved yet");
      return;
    }
    final double lat;
    final double lon;
    final float accuracy;
    final long time;
    try
    {
      lat = Double.longBitsToDouble(mPrefs.getLong(KEY_LAT, 0));
      lon = Double.longBitsToDouble(mPrefs.getLong(KEY_LON, 0));
      accuracy = mPrefs.getFloat(KEY_ACCURACY, 0);
      time = mPrefs.getLong(KEY_TIME, 0);
    }
    catch (ClassCastException e)
    {
      callback.onStartPositionUnavailable(this, "the saved position is broken: " + e.getMessage());
      return;
    }
    callback.onStartPosition(new StartPosition(StartPosition.Kind.SAVED, lat, lon, accuracy, time, false));
  }

  @UiThread
  @Override
  public void cancel()
  {
    // Nothing to cancel: the saved position is read at once.
  }

  /**
   * Keeps the position shown by the app, once a minute unless forced.
   */
  @UiThread
  void save(@NonNull Location location, long nowMs, boolean force)
  {
    if (!force && nowMs - mSavedAtMs < SAVE_INTERVAL_MS)
      return;
    if (StartPositionResolver.isInSpoofZone(location.getLatitude(), location.getLongitude()))
    {
      Logger.w(TAG, "Not saving a position in the spoof zone: " + location);
      return;
    }
    mSavedAtMs = nowMs;
    mPrefs.edit()
        .putLong(KEY_LAT, Double.doubleToRawLongBits(location.getLatitude()))
        .putLong(KEY_LON, Double.doubleToRawLongBits(location.getLongitude()))
        .putFloat(KEY_ACCURACY, location.hasAccuracy() ? location.getAccuracy() : 0)
        .putLong(KEY_TIME, location.getTime())
        .apply();
  }
}
