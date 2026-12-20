package app.organicmaps.sdk;

import android.os.Handler;
import android.os.Looper;
import androidx.annotation.AnyThread;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import java.util.Objects;

public enum MapStyle
{
  Clear(0),
  Dark(1),
  VehicleClear(3),
  VehicleDark(4),
  OutdoorsClear(5),
  OutdoorsDark(6);

  MapStyle(int value)
  {
    this.value = value;
  }

  @NonNull
  public static MapStyle get()
  {
    return valueOf(nativeGet());
  }

  public static void set(@NonNull MapStyle mapStyle)
  {
    nativeSet(mapStyle.value);
  }

  @Nullable
  private static Handler sColorHandler;
  @Nullable
  private static Runnable sPendingColorAdjustment;

  /**
   * Adjusts vector fills, lines and labels after SDK initialization, even before a surface exists.
   * The latest values survive surface recreation. Use (1, 0, 1) to restore the original style.
   * Values are clamped to [0.5, 2.5], [-0.3, 0.3] and [0.7, 1.6] respectively.
   * Positive brightness leaves the night background dark.
   */
  @AnyThread
  public static synchronized void setColorAdjustment(float saturation, float brightness, float contrast)
  {
    if (sColorHandler == null)
      sColorHandler = new Handler(Looper.getMainLooper());
    if (sPendingColorAdjustment == null && !sColorHandler.post(MapStyle::applyColorAdjustment))
      throw new IllegalStateException("Cannot schedule map color adjustment");
    sPendingColorAdjustment = () -> nativeSetColorAdjustment(saturation, brightness, contrast);
  }

  private static synchronized void applyColorAdjustment()
  {
    final Runnable adjustment = Objects.requireNonNull(sPendingColorAdjustment);
    sPendingColorAdjustment = null;
    adjustment.run();
  }

  /**
   * This method allows to set new map style without immediate applying. It can be used before
   * engine recreation instead of nativeSetMapStyle to avoid huge flow of OpenGL invocations.
   *
   * @param mapStyle style index
   */
  public static void mark(@NonNull MapStyle mapStyle)
  {
    nativeMark(mapStyle.value);
  }

  @NonNull
  public static MapStyle valueOf(int value)
  {
    for (MapStyle mapStyle : MapStyle.values())
    {
      if (mapStyle.value == value)
        return mapStyle;
    }
    throw new IllegalArgumentException("Unknown map style value: " + value);
  }

  private final int value;

  private static native void nativeSet(int mapStyle);

  private static native void nativeSetColorAdjustment(float saturation, float brightness, float contrast);

  private static native int nativeGet();

  private static native void nativeMark(int mapStyle);
}
