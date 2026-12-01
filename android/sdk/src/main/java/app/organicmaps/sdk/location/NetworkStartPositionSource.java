package app.organicmaps.sdk.location;

import android.content.Context;
import android.location.Location;
import android.location.LocationManager;
import android.os.CancellationSignal;
import android.os.Handler;
import android.os.Looper;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.annotation.UiThread;
import androidx.core.content.ContextCompat;
import androidx.core.location.LocationCompat;
import androidx.core.location.LocationManagerCompat;
import androidx.core.util.Consumer;

/**
 * The position by cell towers and Wi-Fi, the one Waze starts with: the last known one of NETWORK_PROVIDER at once and
 * one fresh request. Only reads: no updates are kept, nothing is set in the system.
 */
final class NetworkStartPositionSource implements StartPositionSource
{
  // The system gives up after 30 s itself, the start position is not needed by then.
  static final long FRESH_TIMEOUT_MS = 20_000;

  @NonNull
  private final Context mContext;
  // The fresh position goes to the navigation without GPS too, as any network position.
  @NonNull
  private final Consumer<Location> mFreshConsumer;
  private final Handler mHandler = new Handler(Looper.getMainLooper());
  @Nullable
  private CancellationSignal mCancel;
  @Nullable
  private Callback mCallback;
  private final Runnable mTimeout = this::onTimeout;

  NetworkStartPositionSource(@NonNull Context context, @NonNull Consumer<Location> freshConsumer)
  {
    mContext = context;
    mFreshConsumer = freshConsumer;
  }

  @NonNull
  @Override
  public String getName()
  {
    return "network";
  }

  @UiThread
  @Override
  public void request(@NonNull Callback callback)
  {
    cancel();
    final LocationManager manager = (LocationManager) mContext.getSystemService(Context.LOCATION_SERVICE);
    if (manager == null || !manager.isProviderEnabled(LocationManager.NETWORK_PROVIDER))
    {
      callback.onStartPositionUnavailable(this, "NETWORK_PROVIDER is off in the location settings");
      return;
    }
    final Location last;
    try
    {
      last = manager.getLastKnownLocation(LocationManager.NETWORK_PROVIDER);
    }
    catch (SecurityException e)
    {
      callback.onStartPositionUnavailable(this, "no location permission: " + e.getMessage());
      return;
    }
    if (last != null)
      callback.onStartPosition(toStartPosition(last));
    else
      callback.onStartPositionUnavailable(this, "no last known network position, waiting for a fresh one");

    mCallback = callback;
    final CancellationSignal cancel = new CancellationSignal();
    mCancel = cancel;
    try
    {
      LocationManagerCompat.getCurrentLocation(manager, LocationManager.NETWORK_PROVIDER, cancel,
                                               ContextCompat.getMainExecutor(mContext),
                                               location -> onFresh(cancel, location));
    }
    catch (SecurityException e)
    {
      mCancel = null;
      mCallback = null;
      callback.onStartPositionUnavailable(this, "no location permission for a fresh position: " + e.getMessage());
      return;
    }
    mHandler.postDelayed(mTimeout, FRESH_TIMEOUT_MS);
  }

  @UiThread
  @Override
  public void cancel()
  {
    mHandler.removeCallbacks(mTimeout);
    if (mCancel != null)
      mCancel.cancel();
    mCancel = null;
    mCallback = null;
  }

  @UiThread
  private void onFresh(@NonNull CancellationSignal cancel, @Nullable Location location)
  {
    // A late answer of a cancelled request: the start position is not needed any more.
    if (cancel != mCancel || mCallback == null)
      return;
    final Callback callback = mCallback;
    mHandler.removeCallbacks(mTimeout);
    mCancel = null;
    mCallback = null;
    if (location == null)
    {
      callback.onStartPositionUnavailable(this, "the system has no fresh network position");
      return;
    }
    // Shown first: the core may take it at once then and replace the start position with its own.
    callback.onStartPosition(toStartPosition(location));
    mFreshConsumer.accept(location);
  }

  @UiThread
  private void onTimeout()
  {
    final Callback callback = mCallback;
    cancel();
    if (callback != null)
      callback.onStartPositionUnavailable(this, "no fresh network position in " + FRESH_TIMEOUT_MS / 1000 + " s");
  }

  @NonNull
  private static StartPosition toStartPosition(@NonNull Location location)
  {
    return new StartPosition(StartPosition.Kind.NETWORK, location.getLatitude(), location.getLongitude(),
                             location.hasAccuracy() ? location.getAccuracy() : 0, location.getTime(),
                             LocationCompat.isMock(location));
  }
}
