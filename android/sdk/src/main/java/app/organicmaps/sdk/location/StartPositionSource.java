package app.organicmaps.sdk.location;

import androidx.annotation.NonNull;
import androidx.annotation.UiThread;

/**
 * Where a start position comes from. Only reads the position: a source never becomes a mock provider and never
 * changes the location of the system. Alisaphone over the direct channel (serg/tasks#3171) is connected as another
 * source of {@link StartPosition.Kind#ALISAPHONE}, see {@link LocationHelper#addStartPositionSource}.
 */
public interface StartPositionSource
{
  interface Callback
  {
    /**
     * May be called several times, e.g. the last known position at once and a fresh one later. On the UI thread.
     */
    @UiThread
    void onStartPosition(@NonNull StartPosition position);

    /**
     * The source has no position: the reason is logged, the next source is used.
     */
    @UiThread
    void onStartPositionUnavailable(@NonNull StartPositionSource source, @NonNull String reason);
  }

  @NonNull
  String getName();

  /**
   * Asks for the position. Called with the location permission.
   */
  @UiThread
  void request(@NonNull Callback callback);

  /**
   * Stops the request: the callback is not called after it.
   */
  @UiThread
  void cancel();
}
