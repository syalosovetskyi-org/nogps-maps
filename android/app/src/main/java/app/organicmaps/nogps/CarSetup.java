package app.organicmaps.nogps;

import android.content.Context;
import android.content.pm.PackageManager;
import android.location.LocationManager;
import androidx.annotation.NonNull;
import app.organicmaps.BuildConfig;
import java.util.Locale;

public final class CarSetup
{
  private CarSetup() {}

  public static boolean isHeadUnit(@NonNull Context context)
  {
    if (BuildConfig.NOGPS_CAR || !"web".equals(BuildConfig.FLAVOR))
      return BuildConfig.NOGPS_CAR;
    final PackageManager pm = context.getPackageManager();
    final LocationManager location = (LocationManager) context.getSystemService(Context.LOCATION_SERVICE);
    // Disabled GPS is still a provider. Folding a phone or turning off location must not change its defaults.
    return HeadUnit.detect(pm.hasSystemFeature(PackageManager.FEATURE_AUTOMOTIVE),
                           location.getAllProviders().contains(LocationManager.GPS_PROVIDER),
                           pm.hasSystemFeature(PackageManager.FEATURE_TELEPHONY),
                           context.getResources().getConfiguration().smallestScreenWidthDp);
  }

  static boolean looksLikeAdapter(String name)
  {
    final String lower = name.toLowerCase(Locale.ROOT);
    return lower.contains("v-link") || lower.contains("vgate") || lower.contains("icar")
        || lower.contains("obd") || lower.contains("elm");
  }
}
