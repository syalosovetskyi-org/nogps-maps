package app.organicmaps.nogps;

final class HeadUnit
{
  private HeadUnit() {}

  static boolean detect(boolean automotive, boolean hasGpsProvider, boolean telephony, int smallestWidthDp)
  {
    return automotive || !hasGpsProvider || (!telephony && smallestWidthDp >= 600);
  }
}
