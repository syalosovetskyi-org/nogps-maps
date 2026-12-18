package app.organicmaps.sdk.location;

import static android.Manifest.permission.ACCESS_COARSE_LOCATION;
import static android.Manifest.permission.ACCESS_FINE_LOCATION;

import android.annotation.SuppressLint;
import android.app.PendingIntent;
import android.content.Context;
import android.location.Location;
import android.location.LocationManager;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.annotation.RequiresPermission;
import androidx.annotation.UiThread;
import androidx.core.content.ContextCompat;
import androidx.core.location.GnssStatusCompat;
import androidx.core.location.LocationListenerCompat;
import androidx.core.location.LocationManagerCompat;
import androidx.core.location.LocationRequestCompat;
import app.organicmaps.sdk.Framework;
import app.organicmaps.sdk.Map;
import app.organicmaps.sdk.bookmarks.data.MapObject;
import app.organicmaps.sdk.routing.JunctionInfo;
import app.organicmaps.sdk.routing.RoutingController;
import app.organicmaps.sdk.util.Config;
import app.organicmaps.sdk.util.NetworkPolicy;
import app.organicmaps.sdk.util.log.Logger;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.TreeMap;
import org.chromium.base.ObserverList;

public class LocationHelper implements BaseLocationProvider.Listener
{
  // Replaced 0 with 100ms. Seems like it is not working on Lineage, EOS, MicroG, ...
  // https://github.com/organicmaps/organicmaps/issues/11076
  // Probably https://github.com/organicmaps/organicmaps/issues/10133
  // Probably https://github.com/organicmaps/organicmaps/issues/9018
  private static final long INTERVAL_FOLLOW_MS = 100;
  private static final long INTERVAL_NOT_FOLLOW_MS = 3000;
  private static final long INTERVAL_NAVIGATION_MS = 100;
  private static final long INTERVAL_TRACK_RECORDING = 100;

  private static final long AGPS_EXPIRATION_TIME_MS = 16 * 60 * 60 * 1000; // 16 hours
  private static final long LOCATION_UPDATE_TIMEOUT_MS = 30 * 1000; // 30 seconds

  // Network (cell towers and Wi-Fi) positions are used to detect spoofed GPS.
  private static final long INTERVAL_NETWORK_MS = 5000;

  /**
   * The events of the navigation without GPS, on the UI thread.
   */
  public interface NoGpsListener
  {
    void onNoGpsEvent(@NonNull NoGps.Event event);
  }

  @NonNull
  private final Context mContext;
  @NonNull
  private final SensorHelper mSensorHelper;

  private static final String TAG = LocationState.LOCATION_TAG;
  // The provider of the approximate start position, see StartPosition.
  public static final String START_PROVIDER = "nogps-start";

  private final ObserverList<LocationListener> mListeners = new ObserverList<>();
  private final ObserverList.RewindableIterator<LocationListener> mListenersIterator = mListeners.rewindableIterator();

  @Nullable
  private Location mSavedLocation;
  // The last positions from the platform as they came, also not used, and the satellites: the GPS sheet tells them.
  @Nullable
  private Location mLastPlatformLocation;
  @Nullable
  private Satellites mSatellites;
  private MapObject mMyPosition;
  @NonNull
  private final LocationProviderFactory mLocationProviderFactory = new LocationProviderFactory();
  @NonNull
  private BaseLocationProvider mLocationProvider;
  @Nullable
  private BaseLocationProvider mOldLocationProvider;
  private long mInterval;
  private boolean mInFirstRun;
  private boolean mActive;
  private final boolean mHeadUnit;
  // The system location is stopped while the car is followed by the ELM327 adapter in the background.
  private boolean mSystemLocationPaused;
  private final Handler mHandler;
  private final Runnable mLocationTimeoutRunnable = this::notifyLocationUpdateTimeout;

  private final ObserverList<NoGpsListener> mNoGpsListeners = new ObserverList<>();
  @NonNull
  private final MotionSensors mMotionSensors;

  public interface LocalSensors
  {
    void onImu(long ns, float[] gyro, float[] accel);
    void onFix(@NonNull Location location);
  }

  @UiThread
  public void setLocalSensorsListener(@Nullable LocalSensors listener)
  {
    mMotionSensors.mListener = listener;
  }

  public boolean hasGyroscope()
  {
    return mMotionSensors.gyroscope() != null;
  }

  public boolean hasRecentImu()
  {
    return mMotionSensors.hasRecentImu();
  }

  @NonNull
  private final Elm327Transport mElm327 = new Elm327Transport();
  @NonNull
  private final MockLocationShare mMockShare;
  // Some providers (e.g. Google fused) don't report network positions separately, so request them explicitly.
  private final LocationListenerCompat mNetworkListener = this::onLocationChanged;

  // The approximate position shown at the start until the core has one (serg/tasks#3412), the best source first.
  @NonNull
  private final List<StartPositionSource> mStartSources = new ArrayList<>();
  @NonNull
  private final SavedStartPositionSource mSavedStartSource;
  @NonNull
  private final StartPositionResolver mStartResolver = new StartPositionResolver();
  private boolean mStartRequested;
  // Shown as mSavedLocation, null once the core has a position.
  @Nullable
  private Location mStartLocation;
  private final StartPositionSource.Callback mStartCallback = new StartPositionSource.Callback() {
    @Override
    public void onStartPosition(@NonNull StartPosition position)
    {
      onStartPositionFound(position);
    }

    @Override
    public void onStartPositionUnavailable(@NonNull StartPositionSource source, @NonNull String reason)
    {
      Logger.w(TAG, "No start position from " + source.getName() + ": " + reason);
    }
  };

  /**
   * The platform part of the navigation without GPS.
   */
  private final NoGps.Delegate mNoGpsDelegate = new NoGps.Delegate() {
    @Override
    public void startMotionSensors(boolean gyroscope)
    {
      // The sensors come through NoGps.External from another device.
      if (NoGps.External.isEnabled())
      {
        Logger.i(TAG, "Motion sensors are external, gyroscope = " + gyroscope);
        return;
      }
      mMotionSensors.start(gyroscope);
    }

    @Override
    public void stopMotionSensors()
    {
      if (NoGps.External.isEnabled())
        return;
      mMotionSensors.stop();
    }

    @Override
    public void elm327Connect(@NonNull String address)
    {
      // The car speed comes through NoGps.External: the own adapter is not used. The source state shows the speed
      // from outside while it comes, see PhoneMotion::GetState.
      if (NoGps.External.usesExternalSpeed())
      {
        Logger.w(TAG, "ELM327 " + address + " is not connected: the car speed is external");
        return;
      }
      mElm327.connect(address);
    }

    @Override
    public void elm327Write(@NonNull byte[] data)
    {
      if (NoGps.External.usesExternalSpeed())
        return;
      mElm327.write(data);
    }

    @Override
    public void elm327Close()
    {
      if (NoGps.External.usesExternalSpeed())
        return;
      mElm327.close();
    }

    @Override
    public void onPosition(@NonNull Location location)
    {
      if (mStartLocation != null)
        Logger.i(TAG, "The start position is replaced by the core, source = " + location.getProvider());
      // The core has a position of its own: late start positions must not replace it.
      if (mStartRequested || mStartLocation != null)
        finishStartPosition();
      mSavedStartSource.save(location, System.currentTimeMillis(), false /* force */);
      mSavedLocation = location;
      mMyPosition = null;
      mMockShare.onPosition(location);
      notifyLocationUpdated();
    }

    @Override
    public void onEvent(int event)
    {
      final NoGps.Event noGpsEvent = NoGps.toEvent(event);
      if (noGpsEvent == null)
        return;
      for (NoGpsListener listener : mNoGpsListeners)
        listener.onNoGpsEvent(noGpsEvent);
    }
  };

  @NonNull
  private final GnssStatusCompat.Callback mGnssStatusCallback = new GnssStatusCompat.Callback() {
    @Override
    public void onStarted()
    {
      Logger.d(TAG);
    }

    @Override
    public void onStopped()
    {
      Logger.d(TAG);
      mSatellites = null;
    }

    @Override
    public void onFirstFix(int ttffMillis)
    {
      Logger.d(TAG, "ttffMillis = " + ttffMillis);
    }

    @Override
    public void onSatelliteStatusChanged(@NonNull GnssStatusCompat status)
    {
      int used = 0;
      float cn0 = 0;
      final java.util.Map<Integer, Integer> usedBySystem = new TreeMap<>();
      for (int i = 0; i < status.getSatelliteCount(); i++)
      {
        if (!status.usedInFix(i))
          continue;
        used++;
        cn0 += status.getCn0DbHz(i);
        usedBySystem.merge(status.getConstellationType(i), 1, Integer::sum);
      }
      mSatellites = new Satellites(used, status.getSatelliteCount(), Collections.unmodifiableMap(usedBySystem),
                                   used > 0 ? cn0 / used : 0);
    }
  };

  public LocationHelper(@NonNull Context context, @NonNull SensorHelper sensorHelper)
  {
    this(context, sensorHelper, false);
  }

  public LocationHelper(@NonNull Context context, @NonNull SensorHelper sensorHelper, boolean headUnit)
  {
    mHeadUnit = headUnit;
    mContext = context;
    mSensorHelper = sensorHelper;
    mLocationProvider = headUnit ? new AndroidNativeProvider(context, this)
                                 : mLocationProviderFactory.getProvider(mContext, this);
    mHandler = new Handler(Looper.getMainLooper());
    mMotionSensors = new MotionSensors(context);
    mMockShare = new MockLocationShare(context);
    mSavedStartSource = new SavedStartPositionSource(context);
    mStartSources.add(new NetworkStartPositionSource(context, this::onLocationChanged));
    mStartSources.add(mSavedStartSource);
  }

  /**
   * Adds a source of the start position, e.g. Alisaphone over the direct channel (serg/tasks#3171). The kind of its
   * positions sets which one is shown, not the order of the sources.
   */
  @UiThread
  public void addStartPositionSource(@NonNull StartPositionSource source)
  {
    mStartSources.add(0, source);
    if (mStartRequested)
      source.request(mStartCallback);
  }

  /**
   * Asks the sources for the approximate position to show while the core has none: right after the start, before
   * GPS, the car adapter or the inertial navigation give one.
   */
  @UiThread
  private void requestStartPosition()
  {
    if (mSavedLocation != null && mSavedLocation != mStartLocation)
    {
      Logger.i(TAG, "No start position needed, the position is known, source = " + mSavedLocation.getProvider());
      return;
    }
    final NoGps.Status status = NoGps.getStatus();
    // The car restored where it was left is in the manual mode: the core shows it.
    if (status.manualMode || status.getSource() != NoGps.PositionSource.NONE)
    {
      Logger.i(TAG, "No start position needed, the core has one, source = " + status.getSource()
                        + " manual = " + status.manualMode);
      return;
    }
    // Cell tower positions would throw the car off the route, the core doesn't use them while navigating either.
    if (RoutingController.get().isNavigating())
    {
      Logger.i(TAG, "No start position while navigating");
      return;
    }
    Logger.i(TAG, "Requesting the start position from " + mStartSources.size() + " sources");
    mStartRequested = true;
    mStartResolver.reset();
    for (StartPositionSource source : mStartSources)
      source.request(mStartCallback);
  }

  @UiThread
  private void onStartPositionFound(@NonNull StartPosition position)
  {
    if (!mStartRequested)
    {
      Logger.w(TAG, "The start position came after the request was finished, ignoring it: " + position);
      return;
    }
    if (mSavedLocation != null && mSavedLocation != mStartLocation)
    {
      Logger.i(TAG, "The core has a position, the start one is not needed: " + position);
      finishStartPosition();
      return;
    }
    final StartPositionResolver.Decision decision = mStartResolver.offer(position, System.currentTimeMillis());
    if (decision != StartPositionResolver.Decision.SHOWN)
    {
      Logger.w(TAG, "Start position " + position + " is not shown: " + decision);
      return;
    }
    final StartPosition shown = mStartResolver.getCurrent();
    if (shown == null)
      throw new IllegalStateException("No start position after it is shown");
    Logger.i(TAG, "Start position = " + shown);
    final Location location = new Location(START_PROVIDER);
    location.setLatitude(shown.lat);
    location.setLongitude(shown.lon);
    location.setAccuracy(shown.accuracyM);
    location.setTime(System.currentTimeMillis());
    location.setElapsedRealtimeNanos(SystemClock.elapsedRealtimeNanos());
    mStartLocation = location;
    mSavedLocation = location;
    mMyPosition = null;
    NoGps.setStartPosition(shown);
    notifyLocationUpdated();
  }

  @UiThread
  private void finishStartPosition()
  {
    mStartRequested = false;
    for (StartPositionSource source : mStartSources)
      source.cancel();
    mStartLocation = null;
    NoGps.setStartPosition(null);
  }

  /**
   * Creates the navigation without GPS in the core, when the core is initialized.
   */
  @UiThread
  public void initNoGps()
  {
    NoGps.create(mNoGpsDelegate);
  }

  /**
   * @return MapObject.MY_POSITION, null if location is not yet determined or "My position" button is switched off.
   */
  @Nullable
  public MapObject getMyPosition()
  {
    if (!isActive())
    {
      mMyPosition = null;
      return null;
    }

    if (mSavedLocation == null)
      return null;

    if (mMyPosition == null)
      mMyPosition = MapObject.createMapObject(MapObject.MY_POSITION, "", "", mSavedLocation.getLatitude(),
                                              mSavedLocation.getLongitude());

    return mMyPosition;
  }

  /**
   * Obtains last known location.
   * @return {@code null} if no location is saved.
   */
  @Nullable
  public Location getSavedLocation()
  {
    return mSavedLocation;
  }

  /**
   * The last position from GPS or the fused provider, also not used by the navigation without GPS.
   */
  @Nullable
  public Location getLastPlatformLocation()
  {
    return mLastPlatformLocation;
  }

  /**
   * The satellites the last time GPS told them, null if it is stopped.
   */
  @Nullable
  public Satellites getSatellites()
  {
    return mSatellites;
  }

  /**
   * Indicates about whether a location provider is polling location updates right now or not.
   */
  public boolean isActive()
  {
    return mActive;
  }

  private void notifyLocationUpdated()
  {
    if (mSavedLocation == null)
      throw new IllegalStateException("No saved location");

    mHandler.removeCallbacks(mLocationTimeoutRunnable);
    mHandler.postDelayed(mLocationTimeoutRunnable, LOCATION_UPDATE_TIMEOUT_MS); // Reset the timeout.

    mListenersIterator.rewind();
    while (mListenersIterator.hasNext())
      mListenersIterator.next().onLocationUpdated(mSavedLocation);

    // If we are still in the first run mode, i.e. user is staying on the first run screens,
    // not on the map, we mustn't post location update to the core. Only this preserving allows us
    // to play nice zoom animation once a user will leave first screens and will see a map.
    if (mInFirstRun)
    {
      Logger.d(TAG, "Location update is obtained and must be ignored, because the app is in a first run mode");
      return;
    }

    final LocationCompatExtractor.Altitude altitude = LocationCompatExtractor.getAltitude(mSavedLocation);
    LocationState.nativeLocationUpdated(
        mSavedLocation.getTime(), mSavedLocation.getLatitude(), mSavedLocation.getLongitude(),
        mSavedLocation.getAccuracy(), altitude != null ? altitude.altitude() : 0,
        altitude != null ? altitude.accuracy() : -1, mSavedLocation.hasSpeed() ? mSavedLocation.getSpeed() : -1,
        mSavedLocation.hasBearing() ? mSavedLocation.getBearing() : -1);
  }

  private void notifyLocationUpdateTimeout()
  {
    mHandler.removeCallbacks(mLocationTimeoutRunnable);
    if (!isActive())
    {
      Logger.w(TAG, "Provider is not active");
      return;
    }

    Logger.d(TAG);
    mListenersIterator.rewind();
    while (mListenersIterator.hasNext())
      mListenersIterator.next().onLocationUpdateTimeout();
  }

  /**
   * GPS, cell towers or both mixed: the navigation without GPS in the core chooses the position to show from them,
   * the marks of the user and the inertial navigation, and passes it back to {@link NoGps.Delegate#onPosition}.
   */
  @Override
  public void onLocationChanged(@NonNull Location location)
  {
    // A provider callback already queued when the link took over.
    if (NoGps.External.isEnabled())
      return;
    // Not logged: every second, the trip log of the core has the positions while the car moves.
    if (!isActive())
    {
      Logger.w(TAG, "Provider is not active");
      return;
    }
    // Our own position, shared with other apps.
    if (mMockShare.dropsFix(location))
      return;

    if (!LocationManager.NETWORK_PROVIDER.equals(location.getProvider()))
      mLastPlatformLocation = location;
    NoGps.onLocation(location, false /* lastKnownNetwork */);
    if (mMotionSensors.mListener != null)
      mMotionSensors.mListener.onFix(location);
  }

  // Used by GoogleFusedLocationProvider.
  @SuppressWarnings("unused")
  @Override
  @UiThread
  public void onLocationResolutionRequired(@NonNull PendingIntent pendingIntent)
  {
    // A provider callback already queued when the link took over.
    if (NoGps.External.isEnabled())
      return;
    Logger.d(TAG);

    if (!isActive())
    {
      Logger.w(TAG, "Provider is not active");
      return;
    }

    // Stop provider until location resolution is granted.
    stop();
    LocationState.nativeOnLocationError(LocationState.ERROR_GPS_OFF);

    mListenersIterator.rewind();
    while (mListenersIterator.hasNext())
      mListenersIterator.next().onLocationResolutionRequired(pendingIntent);
  }

  // Used by GoogleFusedLocationProvider.
  @SuppressWarnings("unused")
  @RequiresPermission(anyOf = {ACCESS_COARSE_LOCATION, ACCESS_FINE_LOCATION})
  @Override
  @UiThread
  public void onFusedLocationUnsupported()
  {
    // A provider callback already queued when the link took over.
    if (NoGps.External.isEnabled())
      return;
    // Try to downgrade to the native provider first and restart the service before notifying the user.
    Logger.d(TAG, "provider = " + mLocationProvider.getClass().getSimpleName() + " is not supported,"
                      + " downgrading to use native provider");
    mLocationProvider.stop();
    mLocationProvider = new AndroidNativeProvider(mContext, this);
    mActive = true;
    mLocationProvider.start(mInterval);
  }

  @UiThread
  public void addNoGpsListener(@NonNull NoGpsListener listener)
  {
    mNoGpsListeners.addObserver(listener);
  }

  @UiThread
  public void removeNoGpsListener(@NonNull NoGpsListener listener)
  {
    mNoGpsListeners.removeObserver(listener);
  }

  @SuppressLint("MissingPermission")
  private void startNetworkUpdates()
  {
    final LocationManager locationManager = (LocationManager) mContext.getSystemService(Context.LOCATION_SERVICE);
    if (!locationManager.isProviderEnabled(LocationManager.NETWORK_PROVIDER))
    {
      Logger.w(TAG, "Network provider is disabled, GPS spoofing detection is limited");
      return;
    }
    // Verify the very first GPS positions too, the fresh network position may arrive only several seconds later.
    final Location lastNetworkLocation = locationManager.getLastKnownLocation(LocationManager.NETWORK_PROVIDER);
    if (lastNetworkLocation != null && !mMockShare.dropsFix(lastNetworkLocation))
      NoGps.onLocation(lastNetworkLocation, true /* lastKnownNetwork */);
    final LocationRequestCompat request = new LocationRequestCompat.Builder(INTERVAL_NETWORK_MS).build();
    LocationManagerCompat.requestLocationUpdates(locationManager, LocationManager.NETWORK_PROVIDER, request,
                                                 mNetworkListener, Looper.getMainLooper());
  }

  // Removing the updates requires no permission.
  @SuppressLint("MissingPermission")
  private void stopNetworkUpdates()
  {
    final LocationManager locationManager = (LocationManager) mContext.getSystemService(Context.LOCATION_SERVICE);
    LocationManagerCompat.removeUpdates(locationManager, mNetworkListener);
  }

  // RouteSimulationProvider doesn't really require location permissions.
  @SuppressLint("MissingPermission")
  public void startNavigationSimulation(JunctionInfo[] points)
  {
    Logger.i(TAG);
    mOldLocationProvider = mLocationProvider;
    mLocationProvider.stop();
    mLocationProvider = new RouteSimulationProvider(mContext, this, points);
    mActive = true;
    mLocationProvider.start(mInterval);
  }

  @SuppressLint("MissingPermission")
  public void stopNavigationSimulation()
  {
    Logger.i(TAG);
    mLocationProvider.stop();
    if (mOldLocationProvider == null)
      throw new IllegalStateException("Should be called only after startNavigationSimulation()");
    mLocationProvider = mOldLocationProvider;
    mActive = true;
    mLocationProvider.start(mInterval);
  }

  @Override
  @UiThread
  public void onLocationDisabled()
  {
    // A provider callback already queued when the link took over.
    if (NoGps.External.isEnabled())
      return;
    Logger.d(TAG, "provider = " + mLocationProvider.getClass().getSimpleName()
                      + " settings = " + LocationUtils.areLocationServicesTurnedOn(mContext));

    if (mHeadUnit || NoGps.getStatus().inertialEnabled)
    {
      Logger.i(TAG, "No system location, keeping the inertial sensors active");
      pauseSystemLocation();
      return;
    }
    stop();
    LocationState.nativeOnLocationError(LocationState.ERROR_GPS_OFF);

    mListenersIterator.rewind();
    while (mListenersIterator.hasNext())
      mListenersIterator.next().onLocationDisabled();
  }

  /**
   * Registers listener to obtain location updates.
   *
   * @param listener    listener to be registered.
   */
  @UiThread
  public void addListener(@NonNull LocationListener listener)
  {
    Logger.d(TAG, "listener: " + listener + " count was: " + mListeners.size());

    mListeners.addObserver(listener);
    if (mSavedLocation != null)
      listener.onLocationUpdated(mSavedLocation);
  }

  /**
   * Removes given location listener.
   * @param listener listener to unregister.
   */
  @UiThread
  public void removeListener(@NonNull LocationListener listener)
  {
    Logger.d(TAG, "listener: " + listener + " count was: " + mListeners.size());
    mListeners.removeObserver(listener);
  }

  private long calcLocationUpdatesInterval()
  {
    if (RoutingController.get().isNavigating())
      return INTERVAL_NAVIGATION_MS;

    if (TrackRecorder.nativeIsTrackRecordingEnabled())
      return INTERVAL_TRACK_RECORDING;

    final int mode = Map.isEngineCreated() ? LocationState.getMode() : LocationState.NOT_FOLLOW_NO_POSITION;
    return switch (mode)
    {
      case LocationState.PENDING_POSITION, LocationState.FOLLOW, LocationState.FOLLOW_AND_ROTATE -> INTERVAL_FOLLOW_MS;
      case LocationState.NOT_FOLLOW, LocationState.NOT_FOLLOW_NO_POSITION -> INTERVAL_NOT_FOLLOW_MS;
      default -> throw new IllegalArgumentException("Unsupported location mode: " + mode);
    };
  }

  /**
   * Restart the location with a new refresh interval if changed.
   */
  @RequiresPermission(anyOf = {ACCESS_COARSE_LOCATION, ACCESS_FINE_LOCATION})
  public void restartWithNewMode()
  {
    if (!isActive())
    {
      start();
      return;
    }
    // No system location to restart: the positions come through NoGps.External.
    if (NoGps.External.isEnabled())
      return;

    final long newInterval = calcLocationUpdatesInterval();
    if (newInterval == mInterval)
      return;

    Logger.i(TAG, "update refresh interval: old = " + mInterval + " new = " + newInterval);
    mInterval = newInterval;
    // It starts with the new interval when it resumes.
    if (mSystemLocationPaused)
      return;
    mLocationProvider.stop();
    mLocationProvider.start(newInterval);
  }

  /**
   * Starts polling location updates.
   */
  @RequiresPermission(anyOf = {ACCESS_COARSE_LOCATION, ACCESS_FINE_LOCATION})
  public void start()
  {
    if (NoGps.External.isEnabled())
    {
      startExternal();
      return;
    }
    if (isActive())
    {
      Logger.d(TAG, "Already started");
      return;
    }

    Logger.i(TAG);
    if (!mHeadUnit)
      checkForAgpsUpdates();

    if (LocationUtils.checkFineLocationPermission(mContext))
      mSensorHelper.start();

    final long oldInterval = mInterval;
    mInterval = calcLocationUpdatesInterval();
    Logger.i(TAG, "provider = " + mLocationProvider.getClass().getSimpleName() + " mInFirstRun = " + mInFirstRun
                      + " oldInterval = " + oldInterval + " interval = " + mInterval);
    mActive = true;
    // A log file of the day goes on over runs, maybe of another build: each run tells its version.
    Logger.i(TAG, "NonGPS Maps " + NoGps.getFullVersion());
    NoGps.nativeStart();
    mMockShare.start();
    mLocationProvider.start(mInterval);
    mHandler.postDelayed(mLocationTimeoutRunnable, LOCATION_UPDATE_TIMEOUT_MS);
    subscribeToGnssStatusUpdates();
    startNetworkUpdates();
    requestStartPosition();
  }

  /** A manually placed mark and OBD need no system location. */
  @UiThread
  public void startInertialOnly()
  {
    if (isActive())
      return;
    Logger.i(TAG, "Starting inertial sensors without system location");
    mActive = true;
    mSystemLocationPaused = true;
    mInterval = calcLocationUpdatesInterval();
    NoGps.nativeStart();
  }

  /** Restart the local sources after the peer stops sending, including when Android location is denied. */
  @UiThread
  public void startLocal()
  {
    if (LocationUtils.checkLocationPermission(mContext))
      start();
    else if (NoGps.getStatus().inertialEnabled)
      startInertialOnly();
  }

  /**
   * Starts the navigation without GPS on the sensors of another device, see {@link NoGps.External}: no system
   * location, no compass, no motion sensors of this device. Needs no location permission.
   */
  @UiThread
  public void startExternal()
  {
    if (!NoGps.External.isEnabled())
      throw new IllegalStateException("NoGps.External.setEnabled(true) must be called first");
    if (isActive())
    {
      Logger.d(TAG, "Already started");
      return;
    }
    Logger.i(TAG, "NonGPS Maps " + NoGps.getFullVersion() + ", external sensors");
    mLastPlatformLocation = null;
    mSatellites = null;
    if (mStartLocation != null)
    {
      mSavedLocation = null;
      mMyPosition = null;
      finishStartPosition();
    }
    mActive = true;
    NoGps.nativeStart();
  }

  /**
   * Stops the polling location updates.
   */
  public void stop()
  {
    if (!isActive())
    {
      Logger.d(TAG, "Already stopped");
      return;
    }

    if (NoGps.External.isEnabled())
    {
      Logger.i(TAG, "External sensors");
      if (mSavedLocation != null && mSavedLocation != mStartLocation)
        mSavedStartSource.save(mSavedLocation, System.currentTimeMillis(), true /* force */);
      NoGps.nativeStop();
      mHandler.removeCallbacks(mLocationTimeoutRunnable);
      mActive = false;
      return;
    }

    Logger.i(TAG);
    // The start position is asked anew on the next start, it is not saved as a position of the app.
    mStartRequested = false;
    for (StartPositionSource source : mStartSources)
      source.cancel();
    if (mSavedLocation != null && mSavedLocation != mStartLocation)
      mSavedStartSource.save(mSavedLocation, System.currentTimeMillis(), true /* force */);
    if (!mSystemLocationPaused)
    {
      mLocationProvider.stop();
      unsubscribeFromGnssStatusUpdates();
      stopNetworkUpdates();
    }
    mSystemLocationPaused = false;
    mMockShare.setGpsHeard(true);
    mMockShare.stop();
    NoGps.nativeStop();
    mSensorHelper.stop();
    mHandler.removeCallbacks(mLocationTimeoutRunnable);
    mActive = false;
  }

  /**
   * Stops the system location in the background while the navigation without GPS follows the car by the adapter: it
   * doesn't need GPS, and the system gives no location in the background without its permission.
   */
  public void pauseSystemLocation()
  {
    // With the external sensors the system location is not started at all.
    if (!isActive() || mSystemLocationPaused || NoGps.External.isEnabled())
      return;
    Logger.i(TAG);
    mLocationProvider.stop();
    unsubscribeFromGnssStatusUpdates();
    stopNetworkUpdates();
    mHandler.removeCallbacks(mLocationTimeoutRunnable);
    mSystemLocationPaused = true;
    mMockShare.setGpsHeard(false);
  }

  @RequiresPermission(anyOf = {ACCESS_COARSE_LOCATION, ACCESS_FINE_LOCATION})
  private void resumeSystemLocation()
  {
    if (!mSystemLocationPaused)
      return;
    Logger.i(TAG);
    mSystemLocationPaused = false;
    mMockShare.setGpsHeard(true);
    mMockShare.start();
    if (LocationUtils.checkFineLocationPermission(mContext))
      mSensorHelper.start();
    mLocationProvider.start(mInterval);
    mHandler.postDelayed(mLocationTimeoutRunnable, LOCATION_UPDATE_TIMEOUT_MS);
    subscribeToGnssStatusUpdates();
    startNetworkUpdates();
  }

  /**
   * Resume location services when entering the foreground.
   */
  public void resumeLocationInForeground()
  {
    if (isActive() && !mSystemLocationPaused)
      return;
    else if (!Map.isEngineCreated())
    {
      // LocationState.nativeGetMode() is initialized only after drape creation.
      // https://github.com/organicmaps/organicmaps/issues/1128#issuecomment-1784435190
      Logger.d(TAG, "Engine is not created yet.");
      return;
    }
    else if (LocationState.getMode() == LocationState.NOT_FOLLOW_NO_POSITION && !NoGps.getStatus().inertialEnabled)
    {
      Logger.i(TAG, "Location updates are stopped by the user manually.");
      return;
    }
    else if (!LocationUtils.checkLocationPermission(mContext))
    {
      startLocal();
      return;
    }

    if (isActive())
      resumeSystemLocation();
    else
      start();
  }

  private void checkForAgpsUpdates()
  {
    if (!NetworkPolicy.getCurrentNetworkUsageStatus())
      return;

    long previousTimestamp = Config.getAgpsTimestamp();
    long currentTimestamp = System.currentTimeMillis();
    if (previousTimestamp + AGPS_EXPIRATION_TIME_MS > currentTimestamp)
    {
      Logger.d(TAG, "A-GPS should be up to date");
      return;
    }

    Logger.d(TAG, "Requesting new A-GPS data");
    Config.setAgpsTimestamp(currentTimestamp);
    final LocationManager manager = (LocationManager) mContext.getSystemService(Context.LOCATION_SERVICE);
    manager.sendExtraCommand(LocationManager.GPS_PROVIDER, "force_xtra_injection", null);
    manager.sendExtraCommand(LocationManager.GPS_PROVIDER, "force_time_injection", null);
  }

  private void subscribeToGnssStatusUpdates()
  {
    // Subscribe to the low-level GNSS status to keep the green dot location indicator always firing.
    // https://github.com/organicmaps/organicmaps/issues/5999#issuecomment-1793713369
    if (!LocationUtils.checkFineLocationPermission(mContext) || mHeadUnit)
      return;
    final LocationManager locationManager = (LocationManager) mContext.getSystemService(Context.LOCATION_SERVICE);
    LocationManagerCompat.registerGnssStatusCallback(locationManager, ContextCompat.getMainExecutor(mContext),
                                                     mGnssStatusCallback);
  }

  private void unsubscribeFromGnssStatusUpdates()
  {
    final LocationManager locationManager = (LocationManager) mContext.getSystemService(Context.LOCATION_SERVICE);
    LocationManagerCompat.unregisterGnssStatusCallback(locationManager, mGnssStatusCallback);
  }

  @UiThread
  public boolean isInFirstRun()
  {
    return mInFirstRun;
  }

  @UiThread
  public void onEnteredIntoFirstRun()
  {
    Logger.i(TAG);
    mInFirstRun = true;
  }

  @UiThread
  public void onExitFromFirstRun()
  {
    Logger.i(TAG);
    if (!mInFirstRun)
      throw new AssertionError("Must be called only after 'onEnteredIntoFirstRun' method!");

    mInFirstRun = false;

    // If there is a location we need just to pass it to the listeners, so that
    // my position state machine will be switched to the FOLLOW state.
    if (mSavedLocation != null)
    {
      notifyLocationUpdated();
      Logger.d(TAG, "Current location is available, so play the nice zoom animation");
      Framework.nativeRunFirstLaunchAnimation();
    }
  }

  public boolean isHeadUnit()
  {
    return mHeadUnit;
  }

  public boolean isGmsLocationProviderAvailable()
  {
    return !mHeadUnit && mLocationProviderFactory.isGmsLocationProviderAvailable(mContext);
  }

  /**
   * The satellites of the last fix, see GnssStatusCompat.
   */
  public static final class Satellites
  {
    public final int used;
    public final int inView;
    // Of the satellites used, by GnssStatusCompat.CONSTELLATION_*.
    @NonNull
    public final java.util.Map<Integer, Integer> usedBySystem;
    // The mean signal of the satellites used, dB-Hz.
    public final float meanCn0DbHz;

    Satellites(int used, int inView, @NonNull java.util.Map<Integer, Integer> usedBySystem, float meanCn0DbHz)
    {
      this.used = used;
      this.inView = inView;
      this.usedBySystem = usedBySystem;
      this.meanCn0DbHz = meanCn0DbHz;
    }
  }
}
