package app.organicmaps.nogps;

import static app.organicmaps.sdk.location.LocationState.FOLLOW;
import static app.organicmaps.sdk.location.LocationState.FOLLOW_AND_ROTATE;
import static app.organicmaps.sdk.location.LocationState.NOT_FOLLOW;
import static app.organicmaps.sdk.location.LocationState.NOT_FOLLOW_NO_POSITION;
import static app.organicmaps.sdk.location.LocationState.PENDING_POSITION;

/** One command per confirmed SDK mode. A pan cancels any pending return to course-up. */
public final class NoGpsCamera
{
  public enum Command
  {
    NONE, NEXT, STOP
  }

  private int mOrientation = FOLLOW_AND_ROTATE;
  private int mTarget = -1;
  private int mFrom = -1;

  public Command tap(int mode)
  {
    if (mFrom == mode || mode == PENDING_POSITION)
      return Command.NONE;
    mTarget = mode == FOLLOW ? FOLLOW_AND_ROTATE : mode == FOLLOW_AND_ROTATE ? FOLLOW : mOrientation;
    return advance(mode);
  }

  public Command stop(int mode)
  {
    if (mode == NOT_FOLLOW || mode == NOT_FOLLOW_NO_POSITION || mTarget == NOT_FOLLOW)
      return Command.NONE;
    mTarget = NOT_FOLLOW;
    mFrom = mode;
    return Command.STOP;
  }

  public Command changed(int mode)
  {
    if (mode == FOLLOW || mode == FOLLOW_AND_ROTATE)
      mOrientation = mode;
    if (mode == NOT_FOLLOW || mode == NOT_FOLLOW_NO_POSITION || mode == mTarget)
    {
      cancel();
      return Command.NONE;
    }
    return advance(mode);
  }

  public Command bearing(int mode)
  {
    if (mTarget != FOLLOW_AND_ROTATE || mode != FOLLOW)
      return Command.NONE;
    // NEXT may have been ignored until the SDK received its first bearing.
    mFrom = -1;
    return advance(mode);
  }

  public void cancel()
  {
    mTarget = mFrom = -1;
  }

  private Command advance(int mode)
  {
    if (mTarget == -1 || mTarget == NOT_FOLLOW || mode == PENDING_POSITION || mFrom == mode)
      return Command.NONE;
    mFrom = mode;
    return Command.NEXT;
  }
}
