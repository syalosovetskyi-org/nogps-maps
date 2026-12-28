package app.organicmaps.nogps;

/** Times are monotonic, on the receiver clock. Only IMU data can take ownership of the sensors. */
final class SensorFrames
{
  static final long TIMEOUT_MS = 2000;
  static final long NS_PER_MS = 1_000_000;
  static final int MAX_BATCH = 64;
  static final int NETWORK = 0;
  static final int GPS = 1;

  enum Role
  {
    LOCAL, SEND, RECEIVE, RECEIVE_LOCAL_OBD;

    boolean receives()
    {
      return this == RECEIVE || this == RECEIVE_LOCAL_OBD;
    }
  }

  enum Motion
  {
    LIVE, MISSING, WAITING, OFF
  }

  static Motion motion(boolean hasGyro, boolean enabled, boolean localSamples, boolean remoteSamples)
  {
    if (!enabled)
      return hasGyro ? Motion.OFF : Motion.MISSING;
    if (remoteSamples || localSamples)
      return Motion.LIVE;
    return hasGyro ? Motion.WAITING : Motion.MISSING;
  }

  interface Sink
  {
    void imu(long ns, float[] gyro, float[] accel, int offset);
    void speed(int kmh, long ms);
    void fix(boolean gps, double lat, double lon, float accuracy, long ms, float bearing, float speed);
  }

  private final Sink mSink;
  private long mLastNs;
  private long mSpeedMs;
  private long mGpsMs;
  private long mNetworkMs;

  SensorFrames(Sink sink)
  {
    mSink = sink;
  }

  static boolean fresh(long time, long now)
  {
    return time > 0 && time <= now && now - time < TIMEOUT_MS;
  }

  boolean active(long nowMs)
  {
    return fresh(mLastNs / NS_PER_MS, nowMs);
  }

  boolean imu(long[] ns, float[] gyro, float[] accel, long nowNs)
  {
    if (ns == null || gyro == null || accel == null || ns.length == 0 || ns.length > MAX_BATCH
        || gyro.length != 3 * ns.length || accel.length != gyro.length)
      return false;
    long previous = mLastNs;
    for (long t : ns)
    {
      if (t <= previous || t > nowNs || nowNs - t >= TIMEOUT_MS * NS_PER_MS)
        return false;
      previous = t;
    }
    for (int i = 0; i < gyro.length; ++i)
      if (!Float.isFinite(gyro[i]) || !Float.isFinite(accel[i]))
        return false;
    mLastNs = previous;
    for (int i = 0; i < ns.length; ++i)
      mSink.imu(ns[i], gyro, accel, i * 3);
    return true;
  }

  boolean speed(int kmh, long ms, long nowMs, boolean localObd)
  {
    if (localObd || !active(nowMs) || !fresh(ms, nowMs) || ms <= mSpeedMs || kmh < 0 || kmh > 255)
      return false;
    mSpeedMs = ms;
    mSink.speed(kmh, ms);
    return true;
  }

  boolean fix(int source, boolean rejected, double lat, double lon, float accuracy, long ms, float bearing,
              float speed, long nowMs)
  {
    final boolean gps = source == GPS;
    if ((!gps && source != NETWORK) || rejected || !active(nowMs) || !fresh(ms, nowMs)
        || ms <= (gps ? mGpsMs : mNetworkMs) || !(Math.abs(lat) <= 90 && Math.abs(lon) <= 180)
        || !Float.isFinite(accuracy) || accuracy <= 0)
      return false;
    if (gps)
      mGpsMs = ms;
    else
      mNetworkMs = ms;
    mSink.fix(gps, lat, lon, accuracy, ms, gps && bearing >= 0 && bearing < 360 ? bearing : Float.NaN,
              gps && Float.isFinite(speed) && speed >= 0 ? speed : Float.NaN);
    return true;
  }
}
