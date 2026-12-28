package app.organicmaps.nogps;

import android.os.Bundle;

// Synchronous calls from a worker thread. Times use the receiving device's elapsed realtime.
interface INoGpsLink {
  const int NETWORK = 0;
  const int GPS = 1;
  const int DEAD_RECKONING = 2;

  boolean pushImu(in long[] timestampNs, in float[] gyro, in float[] accel);
  boolean pushSpeed(int kmh, long timeMs);
  boolean pushFix(double lat, double lon, float acc, long timeMs, boolean isGps);
  Bundle getStatus();

  // CarLink callers with typed positions should use this instead of collapsing the source to a boolean.
  boolean pushPosition(double lat, double lon, float acc, long timeMs, int source, boolean rejected,
                       float bearingDeg, float speedMps);
}
