package app.organicmaps.nogps;

import static app.organicmaps.nogps.NoGpsCamera.Command.NEXT;
import static app.organicmaps.nogps.NoGpsCamera.Command.NONE;
import static app.organicmaps.nogps.NoGpsCamera.Command.STOP;
import static app.organicmaps.sdk.location.LocationState.FOLLOW;
import static app.organicmaps.sdk.location.LocationState.FOLLOW_AND_ROTATE;
import static app.organicmaps.sdk.location.LocationState.NOT_FOLLOW;
import static app.organicmaps.sdk.location.LocationState.NOT_FOLLOW_NO_POSITION;
import static app.organicmaps.sdk.location.LocationState.PENDING_POSITION;
import static org.junit.Assert.assertEquals;

import org.junit.Test;

public class NoGpsCameraTest
{
  private final NoGpsCamera mCamera = new NoGpsCamera();

  @Test
  public void waitForConfirmationAndBearing()
  {
    assertEquals(NEXT, mCamera.tap(NOT_FOLLOW_NO_POSITION));
    assertEquals(NONE, mCamera.changed(PENDING_POSITION));
    assertEquals(NONE, mCamera.tap(PENDING_POSITION));
    assertEquals(NEXT, mCamera.changed(FOLLOW));
    assertEquals(NONE, mCamera.changed(FOLLOW));
    assertEquals(NONE, mCamera.tap(FOLLOW));
    assertEquals(NEXT, mCamera.bearing(FOLLOW));
    assertEquals(NONE, mCamera.changed(FOLLOW_AND_ROTATE));
    assertEquals(NONE, mCamera.bearing(FOLLOW));
    assertEquals(NEXT, mCamera.tap(FOLLOW_AND_ROTATE));
    assertEquals(NONE, mCamera.changed(FOLLOW));
  }

  @Test
  public void panOrLostPositionCancelsRequest()
  {
    for (int mode : new int[] {NOT_FOLLOW, NOT_FOLLOW_NO_POSITION})
    {
      assertEquals(NEXT, mCamera.tap(FOLLOW));
      assertEquals(NONE, mCamera.changed(mode));
      assertEquals(NONE, mCamera.bearing(FOLLOW));
    }
    assertEquals(STOP, mCamera.stop(FOLLOW));
    assertEquals(NONE, mCamera.stop(FOLLOW));
    assertEquals(NONE, mCamera.changed(NOT_FOLLOW));
  }
}
