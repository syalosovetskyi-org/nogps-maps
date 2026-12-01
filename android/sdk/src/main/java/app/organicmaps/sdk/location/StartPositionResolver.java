package app.organicmaps.sdk.location;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

/**
 * Chooses the start position from what the sources give: the best kind wins, a newer position of the same kind
 * replaces the older one. Rejects what can't be where the user is. Without Android, every decision is logged by the
 * caller.
 */
public final class StartPositionResolver
{
  /**
   * Where spoofed GPS puts the phone around Kyiv: Lima, Peru. The same zone as GpsSpoofingDetector::kSpoofZoneLat
   * in the core.
   */
  static final double SPOOF_ZONE_LAT = -12.05;
  static final double SPOOF_ZONE_LON = -77.04;
  static final double SPOOF_ZONE_RADIUS_M = 300_000;

  // Cell towers or Alisaphone: older positions are not about where the user is now.
  static final long MAX_FRESH_AGE_MS = 15 * 60 * 1000L;
  static final long MAX_SAVED_AGE_MS = 30L * 24 * 60 * 60 * 1000;
  // The user may have gone anywhere since the last position: it is not shown as accurate.
  static final float MIN_SAVED_ACCURACY_M = 1000;
  // The clock of a position from another device may be a little ahead.
  static final long MAX_FUTURE_MS = 60 * 1000L;

  private static final double EARTH_RADIUS_M = 6_371_000;

  public enum Decision
  {
    SHOWN,
    REJECTED_MOCK,
    REJECTED_SPOOF_ZONE,
    REJECTED_NO_ACCURACY,
    REJECTED_STALE,
    // A better kind is already shown.
    KEPT_BETTER_KIND,
    // A newer position of the same kind is already shown.
    KEPT_NEWER,
  }

  @Nullable
  private StartPosition mCurrent;

  /**
   * @return the position to show, its accuracy as shown.
   */
  @Nullable
  public StartPosition getCurrent()
  {
    return mCurrent;
  }

  public void reset()
  {
    mCurrent = null;
  }

  @NonNull
  public Decision offer(@NonNull StartPosition position, long nowUnixMs)
  {
    if (position.mock)
      return Decision.REJECTED_MOCK;
    if (isInSpoofZone(position.lat, position.lon))
      return Decision.REJECTED_SPOOF_ZONE;
    final boolean saved = position.kind == StartPosition.Kind.SAVED;
    // The saved position is shown as not accurate anyway.
    if ((!saved && !(position.accuracyM > 0)) || Double.isNaN(position.lat) || Double.isNaN(position.lon))
      return Decision.REJECTED_NO_ACCURACY;
    final long ageMs = nowUnixMs - position.unixTimeMs;
    final long maxAgeMs = saved ? MAX_SAVED_AGE_MS : MAX_FRESH_AGE_MS;
    if (ageMs > maxAgeMs || ageMs < -MAX_FUTURE_MS)
      return Decision.REJECTED_STALE;
    if (mCurrent != null)
    {
      if (position.kind.ordinal() > mCurrent.kind.ordinal())
        return Decision.KEPT_BETTER_KIND;
      if (position.kind == mCurrent.kind && position.unixTimeMs < mCurrent.unixTimeMs)
        return Decision.KEPT_NEWER;
    }
    mCurrent = saved && !(position.accuracyM >= MIN_SAVED_ACCURACY_M)
                 ? new StartPosition(position.kind, position.lat, position.lon, MIN_SAVED_ACCURACY_M,
                                     position.unixTimeMs, false)
                 : position;
    return Decision.SHOWN;
  }

  public static boolean isInSpoofZone(double lat, double lon)
  {
    return distanceM(lat, lon, SPOOF_ZONE_LAT, SPOOF_ZONE_LON) <= SPOOF_ZONE_RADIUS_M;
  }

  static double distanceM(double lat1, double lon1, double lat2, double lon2)
  {
    final double dLat = Math.toRadians(lat2 - lat1);
    final double dLon = Math.toRadians(lon2 - lon1);
    final double a = Math.sin(dLat / 2) * Math.sin(dLat / 2) + Math.cos(Math.toRadians(lat1))
                                                                   * Math.cos(Math.toRadians(lat2))
                                                                   * Math.sin(dLon / 2) * Math.sin(dLon / 2);
    return 2 * EARTH_RADIUS_M * Math.asin(Math.min(1, Math.sqrt(a)));
  }
}
