package app.organicmaps.sdk.location;

import android.location.Location;
import android.location.LocationManager;
import androidx.annotation.Keep;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.annotation.UiThread;
import androidx.core.location.LocationCompat;
import app.organicmaps.sdk.BuildConfig;
import app.organicmaps.sdk.util.Config;
import app.organicmaps.sdk.util.log.Logger;
import java.util.Locale;

/**
 * Navigation without GPS, done in the core (libs/map/nogps): it chooses the position to show from GPS, cell towers,
 * the marks of the user and the inertial navigation by the car speed and turns. The platform gives it the positions,
 * the sensors and the connections to the car. Everything is called on the UI thread.
 */
public final class NoGps
{
  // The orders of the enums are the same as in the core.

  public enum PositionSource
  {
    NONE,
    GPS,
    // Cell towers and Wi-Fi.
    NETWORK,
    MANUAL,
    // Car speed and turns.
    INERTIAL,
  }

  // What GPS is worth now, whether the car follows it or not.
  public enum GpsState
  {
    NONE,
    // Only Wi-Fi and cell towers, or not accurate positions.
    COARSE,
    SPOOFED,
    // Good positions not trusted yet after GPS was bad, or the satellites are searched after the start.
    CHECKING,
    GOOD,
  }

  public enum SourceState
  {
    DISCONNECTED,
    CONNECTING,
    // The ELM327 adapter doesn't answer: it is not plugged in, switched off or broken.
    NO_ADAPTER,
    // Connected, but the car doesn't tell its speed (ignition off, protocol search).
    NO_CAR_DATA,
    CONNECTED,
  }

  public enum CalibrationState
  {
    NONE,
    CALIBRATING,
    DONE,
    // The phone or the car moved during the calibration.
    FAILED_MOVING,
  }

  public enum Event
  {
    MANUAL_MODE_CHANGED,
    // The manual mode has been left by itself: GPS is trusted again.
    GPS_BACK,
    // The manual mode has been turned on by itself: GPS is lost or wrong while driving.
    GPS_LOST,
    GPS_SPOOFED,
    GPS_RESTORED,
    // The inertial navigation has left the roads: the car is stopped on the road, the user should mark it.
    ROAD_LOST,
    // The gyroscope turns the car the other way than GPS: the inertial navigation would turn it wrong.
    TURNS_REVERSED,
    // The car speed has stopped coming while the car is followed without GPS. Repeated while it lasts.
    MOTION_SOURCE_STOPPED,
    // The user has tapped the map in the manual mode where there is no road: the car is always on a road.
    MARK_NO_ROAD,
    // The car drives without GPS, but the gyroscope is not calibrated: the position stands still. Repeated while it
    // lasts.
    NOT_CALIBRATED,
  }

  // nogps::Provider.
  static final int PROVIDER_GPS = 0;
  static final int PROVIDER_NETWORK = 1;
  static final int PROVIDER_FUSED = 2;
  static final int PROVIDER_MANUAL = 3;
  static final int PROVIDER_INERTIAL = 4;

  public static final String MANUAL_PROVIDER = "manual";
  public static final String INERTIAL_PROVIDER = "inertial";
  // The speed table ranges, as in SpeedTable of the core.
  public static final int SPEED_TABLE_RANGE_KMH = 10;
  public static final int SPEED_TABLE_MIN_KMH = 5;
  // A range is measured after this distance.
  public static final int SPEED_TABLE_MIN_DISTANCE_M = 300;

  public static int speedTableFromKmh(int range)
  {
    return Math.max(SPEED_TABLE_MIN_KMH, range * SPEED_TABLE_RANGE_KMH);
  }

  public static int speedTableToKmh(int range)
  {
    return (range + 1) * SPEED_TABLE_RANGE_KMH;
  }

  /**
   * Everything the UI shows, taken at once. Filled by the core.
   */
  @Keep
  public static final class Status
  {
    @Keep
    int source;
    // Of the shown position.
    @Keep
    public float accuracyM;
    @Keep
    public boolean manualMode;
    // The next tap on the map shows where the car is.
    @Keep
    public boolean markByTap;
    // Since the user has set the position in the manual mode.
    @Keep
    public long manualAgeMs;
    @Keep
    public boolean gpsSpoofed;
    @Keep
    public boolean gpsDisabled;
    @Keep
    int gpsState;
    // The age of the last good GPS position, -1 if there is none.
    @Keep
    public long lastGoodGpsAgeMs;
    // GPS works now, also in the manual mode where it is not used. The accuracy is negative if it doesn't.
    @Keep
    public float workingGpsAccuracyM;
    @Keep
    public float workingNetworkAccuracyM;
    // The position is not from GPS: the user corrects it with the buttons.
    @Keep
    public boolean movedByHand;

    @Keep
    public boolean inertialEnabled;
    // Empty if no adapter is chosen.
    @Keep
    public String elm327Address = "";
    // The rest is known while the inertial navigation works.
    @Keep
    public boolean inertialStarted;
    @Keep
    int sourceState;
    @Keep
    public String deviceName = "";
    // -1 if unknown.
    @Keep
    public int speedKmh = -1;
    @Keep
    public long speedTimeMs = -1;
    // The limit of the road the mark is on, the way it goes, in km/h: 0 if there is none, -1 if unknown.
    @Keep
    public int speedLimitKmh = -1;
    @Keep
    public double speedScale = 1;
    @Keep
    public int speedTableRanges;
    // The ranges of the rough table learned from the roads, it is used while GPS has measured none.
    @Keep
    public int roughSpeedTableRanges;
    // The ranges of the table in use, the rough one while speedTableRanges is 0: the distance driven by the car
    // speed and the ratio, 0 until the range is measured.
    @Keep
    public float[] speedTableCarM = new float[0];
    @Keep
    public float[] speedTableScale = new float[0];
    @Keep
    public double speedLagSec;
    @Keep
    public boolean speedLagMeasured;
    @Keep
    int calibration;
    @Keep
    public int calibrationProgress;
    @Keep
    public boolean hasInertialPosition;
    // The mark waits for the user to put it on a road: the road is lost.
    @Keep
    public boolean roadLost;
    // How many other roads the car may be on after a turn that fitted several: the mark can be switched to them.
    @Keep
    public int otherMarks;
    // Not from the core: the approximate start position is shown while the source is NONE, see StartPosition.
    // The accuracy is of it then.
    @Nullable
    public StartPosition.Kind startKind;

    /**
     * The adapter tells the speed of the car: the car is followed by it. Without the car data, e.g. on a
     * parking with the engine stopped, the car stands where it is.
     */
    public boolean hasCarData()
    {
      return inertialStarted && speedKmh >= 0;
    }

    @NonNull
    public PositionSource getSource()
    {
      return PositionSource.values()[source];
    }

    @NonNull
    public GpsState getGpsState()
    {
      return GpsState.values()[gpsState];
    }

    @NonNull
    public SourceState getSourceState()
    {
      return SourceState.values()[sourceState];
    }

    @NonNull
    public CalibrationState getCalibration()
    {
      return CalibrationState.values()[calibration];
    }

  }

  /**
   * What the platform does for the core.
   */
  @Keep
  interface Delegate {
    /**
     * The accelerometer, and the gyroscope if asked, to {@link #onAccel} and {@link #onGyro}.
     */
    @Keep
    void startMotionSensors(boolean gyroscope);

    @Keep
    void stopMotionSensors();

    /**
     * The ELM327 adapter over Bluetooth SPP: {@link #onElm327Connected} or {@link #onElm327Closed} follows.
     */
    @Keep
    void elm327Connect(@NonNull String address);

    @Keep
    void elm327Write(@NonNull byte[] data);

    @Keep
    void elm327Close();

    /**
     * The position to show and to navigate by.
     */
    @Keep
    void onPosition(@NonNull Location location);

    @Keep
    void onEvent(int event);
  }

  private NoGps() {}

  // The core has the navigation without GPS: create() has been called once the framework is initialized.
  private static boolean sCreated;

  @UiThread
  static void create(@NonNull Delegate delegate)
  {
    nativeCreate(delegate);
    sCreated = true;
  }

  /**
   * The sensors of another device instead of the own ones (serg/tasks#3416): an application that has GPS, the
   * motion sensors and the car speed from elsewhere, e.g. a head unit that gets them from the phone of the driver.
   * {@link #setEnabled} goes before {@link LocationHelper#startExternal}: then the core doesn't touch SensorManager,
   * the system location and its own ELM327 adapter, and takes the positions and sensors only from here.
   * Everything is called on the UI thread, the times are in the base of SystemClock.elapsedRealtime().
   */
  public static final class External
  {
    private static final String TAG = External.class.getSimpleName();

    private static boolean sEnabled;
    private static boolean sLocalObd;
    // What has been dropped before the core was created, logged once a kind.
    private static boolean sDropLogged;

    private External() {}

    public static boolean isEnabled()
    {
      return sEnabled;
    }

    @UiThread
    public static void setEnabled(boolean enabled)
    {
      setEnabled(enabled, false);
    }

    public static boolean usesExternalSpeed()
    {
      return sEnabled && !sLocalObd;
    }

    @UiThread
    public static void setEnabled(boolean enabled, boolean localObd)
    {
      sLocalObd = localObd;
      if (sEnabled != enabled)
        Logger.i(TAG, "External sensors = " + enabled);
      sEnabled = enabled;
    }

    /**
     * @return false if the core can't take it yet: it is not created or the external sensors are off.
     */
    @UiThread
    public static boolean isReady()
    {
      return sEnabled && sCreated;
    }

    /**
     * A position as from GPS or the cell towers: the provider of the location tells which, see
     * {@link LocationManager#GPS_PROVIDER} and {@link LocationManager#NETWORK_PROVIDER}. The elapsed realtime of
     * the location is in the clock of this device.
     */
    @UiThread
    public static boolean onFix(@NonNull Location location)
    {
      if (!checkReady("fix"))
        return false;
      onLocation(location, false /* lastKnownNetwork */);
      return true;
    }

    /// The rotation rate, rad/s, in the axes of the device that measures it, counter-clockwise positive.
    @UiThread
    public static boolean onGyro(long timestampNs, float x, float y, float z)
    {
      if (!checkReady("gyroscope"))
        return false;
      nativeOnGyro(timestampNs, x, y, z);
      return true;
    }

    /// The acceleration, m/s², in the axes of the same device as the gyroscope, the reaction to gravity points up.
    @UiThread
    public static boolean onAccel(long timestampNs, float x, float y, float z)
    {
      if (!checkReady("accelerometer"))
        return false;
      nativeOnAccel(timestampNs, x, y, z);
      return true;
    }

    /// The speed of the car, e.g. read by OBD on another device. The inertial navigation follows the car by it.
    @UiThread
    public static boolean onCarSpeed(int speedKmh, long timeMs)
    {
      if (speedKmh < 0)
      {
        Logger.w(TAG, "Car speed ignored: " + speedKmh + " km/h");
        return false;
      }
      if (!checkReady("car speed") || sLocalObd)
        return false;
      nativeOnExternalSpeed(speedKmh, timeMs);
      return true;
    }

    private static boolean checkReady(@NonNull String what)
    {
      if (isReady())
        return true;
      if (!sDropLogged)
      {
        sDropLogged = true;
        Logger.w(TAG, "Dropped: " + what + ", enabled = " + sEnabled + ", core created = " + sCreated);
      }
      return false;
    }
  }

  @UiThread
  static void onLocation(@NonNull Location location, boolean lastKnownNetwork)
  {
    final int provider;
    if (LocationManager.GPS_PROVIDER.equals(location.getProvider()))
      provider = PROVIDER_GPS;
    else if (LocationManager.NETWORK_PROVIDER.equals(location.getProvider()))
      provider = PROVIDER_NETWORK;
    else
      provider = PROVIDER_FUSED;
    final LocationCompatExtractor.Altitude altitude = LocationCompatExtractor.getAltitude(location);
    nativeOnFix(provider, location.getLatitude(), location.getLongitude(), location.getAccuracy(),
                location.hasBearing(), location.getBearing(), LocationCompat.hasBearingAccuracy(location),
                LocationCompat.hasBearingAccuracy(location) ? LocationCompat.getBearingAccuracyDegrees(location) : 0,
                location.hasSpeed(), location.getSpeed(), altitude != null, altitude != null ? altitude.altitude() : 0,
                altitude != null ? altitude.accuracy() : -1, location.getElapsedRealtimeNanos() / 1_000_000,
                location.getTime(), lastKnownNetwork);
  }

  /**
   * @return the location the core has sent to the platform.
   */
  @NonNull
  @Keep
  @SuppressWarnings("unused") // Called from JNI.
  static Location createLocation(int provider, double lat, double lon, float accuracy, boolean hasBearing,
                                 float bearing, boolean hasSpeed, float speed, boolean hasAltitude, double altitude,
                                 float altitudeAccuracy, long elapsedMs, long unixMs)
  {
    final String name = switch (provider)
    {
      case PROVIDER_GPS -> LocationManager.GPS_PROVIDER;
      case PROVIDER_NETWORK -> LocationManager.NETWORK_PROVIDER;
      case PROVIDER_MANUAL -> MANUAL_PROVIDER;
      case PROVIDER_INERTIAL -> INERTIAL_PROVIDER;
      default -> LocationUtils.FUSED_PROVIDER;
    };
    final Location location = new Location(name);
    location.setLatitude(lat);
    location.setLongitude(lon);
    location.setAccuracy(accuracy);
    if (hasBearing)
      location.setBearing(bearing);
    if (hasSpeed)
      location.setSpeed(speed);
    if (hasAltitude)
      location.setAltitude(altitude);
    if (altitudeAccuracy >= 0)
      LocationCompat.setVerticalAccuracyMeters(location, altitudeAccuracy);
    location.setTime(unixMs);
    location.setElapsedRealtimeNanos(elapsedMs * 1_000_000);
    return location;
  }

  // Shown while the core has no position, see LocationHelper.
  @Nullable
  private static StartPosition sStartPosition;

  @NonNull
  public static Status getStatus()
  {
    final Status status = new Status();
    nativeGetStatus(status);
    if (status.getSource() == PositionSource.NONE && sStartPosition != null)
    {
      status.startKind = sStartPosition.kind;
      status.accuracyM = sStartPosition.accuracyM;
    }
    return status;
  }

  @UiThread
  static void setStartPosition(@Nullable StartPosition position)
  {
    sStartPosition = position;
  }

  /// The Organic Maps version the build is based on, "2026.10.27-10", see tools/unix/nogps_version.sh.
  @NonNull
  public static String getUpstreamVersion()
  {
    return BuildConfig.UPSTREAM_VERSION;
  }

  /// "2026.11.08-7-Google (26110807, abcdef12)", with the commit of the build: tells which build it is.
  @NonNull
  public static String getVersion()
  {
    return String.format(Locale.ROOT, "%s (%d, %s)", Config.getVersionName(), Config.getVersionCode(),
                         BuildConfig.GIT_HASH);
  }

  /// "2026.11.08-7-Google (26110807, abcdef12), Organic Maps 2026.10.27-10", in About and the trip log.
  @NonNull
  public static String getFullVersion()
  {
    return getVersion() + ", Organic Maps " + BuildConfig.UPSTREAM_VERSION;
  }

  @Nullable
  static Event toEvent(int event)
  {
    final Event[] events = Event.values();
    return event >= 0 && event < events.length ? events[event] : null;
  }

  private static native void nativeCreate(@NonNull Delegate delegate);

  static native void nativeStart();

  static native void nativeStop();

  private static native void nativeOnFix(int provider, double lat, double lon, float accuracy, boolean hasBearing,
                                         float bearing, boolean hasBearingAccuracy, float bearingAccuracy,
                                         boolean hasSpeed, float speed, boolean hasAltitude, double altitude,
                                         float altitudeAccuracy, long elapsedMs, long unixMs, boolean lastKnownNetwork);

  static native void nativeOnGyro(long timestampNs, float x, float y, float z);

  static native void nativeOnAccel(long timestampNs, float x, float y, float z);

  static native void nativeOnExternalSpeed(int speedKmh, long timeMs);

  static native void nativeOnElm327Connected();

  static native void nativeOnElm327Bytes(@NonNull byte[] data);

  static native void nativeOnElm327Closed(@NonNull String reason);

  /// The next tap on the map shows where the car is, it ends this: the user has pressed the button for it.
  public static native void nativeSetMarkByTap(boolean armed);

  /// The car is at the point: the mark goes to the nearest road, the map follows the car.
  /// @return false if there is no road near, the core sends MARK_NO_ROAD then.
  public static native boolean nativePlaceMark(double lat, double lon);

  public static native void nativeReverseDirection();

  /// Shows the car on the next of the other roads it may be on, see Status.otherMarks.
  public static native void nativeSwitchMark();

  /// Drives a recorded trip again through a navigation of its own and writes its trip log to the file, for
  /// debug builds. The input is made from a trip log by a script, see NoGpsReplay.cpp. Called on the UI thread.
  public static native void nativeReplay(@NonNull String inputPath, @NonNull String outputPath);

  public static native void nativeSetGpsDisabled(boolean disabled);

  public static native void nativeSetInertialNavigationEnabled(boolean enabled);

  public static native void nativeSetElm327Address(@NonNull String address);

  public static native void nativeCalibrate();

  public static native void nativeClearSpeedCalibration();

  private static native void nativeGetStatus(@NonNull Status status);
}
