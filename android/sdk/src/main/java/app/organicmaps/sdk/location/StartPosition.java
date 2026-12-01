package app.organicmaps.sdk.location;

import androidx.annotation.NonNull;
import java.util.Locale;

/**
 * An approximate position shown when the app opens, until the navigation without GPS has a position of its own
 * (serg/tasks#3412): the user sees about where he is at once, with the circle of its accuracy. Plain values, without
 * Android, to be checked in unit tests.
 */
public final class StartPosition
{
  /**
   * Where the position comes from, the best first.
   */
  public enum Kind
  {
    // From Alisaphone over the direct channel (serg/tasks#3171), not connected yet.
    ALISAPHONE,
    // Cell towers and Wi-Fi: NETWORK_PROVIDER of the system.
    NETWORK,
    // The last position the app has shown.
    SAVED,
  }

  @NonNull
  public final Kind kind;
  public final double lat;
  public final double lon;
  public final float accuracyM;
  // Wall clock time of the position.
  public final long unixTimeMs;
  // A test provider: a spoofing app or another one sharing its position.
  public final boolean mock;

  public StartPosition(@NonNull Kind kind, double lat, double lon, float accuracyM, long unixTimeMs, boolean mock)
  {
    this.kind = kind;
    this.lat = lat;
    this.lon = lon;
    this.accuracyM = accuracyM;
    this.unixTimeMs = unixTimeMs;
    this.mock = mock;
  }

  @NonNull
  @Override
  public String toString()
  {
    return String.format(Locale.ROOT, "%s %.5f,%.5f ±%.0f m at %d%s", kind, lat, lon, accuracyM, unixTimeMs,
                         mock ? " mock" : "");
  }
}
