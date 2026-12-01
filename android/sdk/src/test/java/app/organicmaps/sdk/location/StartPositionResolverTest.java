package app.organicmaps.sdk.location;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class StartPositionResolverTest
{
  private static final long NOW = 1_764_600_000_000L;
  private static final double KYIV_LAT = 50.4501;
  private static final double KYIV_LON = 30.5234;
  // Where spoofed GPS puts the phone.
  private static final double LIMA_LAT = -12.0453;
  private static final double LIMA_LON = -77.0569;

  private static StartPosition at(StartPosition.Kind kind, double lat, double lon, float accuracy, long ageMs)
  {
    return new StartPosition(kind, lat, lon, accuracy, NOW - ageMs, false);
  }

  @Test
  public void showsNetworkPosition()
  {
    final StartPositionResolver resolver = new StartPositionResolver();
    final StartPosition network = at(StartPosition.Kind.NETWORK, KYIV_LAT, KYIV_LON, 800, 60_000);
    assertEquals(StartPositionResolver.Decision.SHOWN, resolver.offer(network, NOW));
    assertSame(network, resolver.getCurrent());
  }

  @Test
  public void neverShowsTheSpoofZone()
  {
    assertTrue(StartPositionResolver.isInSpoofZone(LIMA_LAT, LIMA_LON));
    // Callao and the outskirts of Lima are in the zone too.
    assertTrue(StartPositionResolver.isInSpoofZone(-12.05, -77.15));
    assertFalse(StartPositionResolver.isInSpoofZone(KYIV_LAT, KYIV_LON));
    final StartPositionResolver resolver = new StartPositionResolver();
    for (StartPosition.Kind kind : StartPosition.Kind.values())
      assertEquals(kind.name(), StartPositionResolver.Decision.REJECTED_SPOOF_ZONE,
                   resolver.offer(at(kind, LIMA_LAT, LIMA_LON, 50, 1000), NOW));
    assertNull(resolver.getCurrent());
  }

  @Test
  public void rejectsMockPositions()
  {
    final StartPositionResolver resolver = new StartPositionResolver();
    final StartPosition mock = new StartPosition(StartPosition.Kind.NETWORK, KYIV_LAT, KYIV_LON, 30, NOW, true);
    assertEquals(StartPositionResolver.Decision.REJECTED_MOCK, resolver.offer(mock, NOW));
    assertNull(resolver.getCurrent());
  }

  @Test
  public void rejectsStaleNetworkPosition()
  {
    final StartPositionResolver resolver = new StartPositionResolver();
    final long tooOld = StartPositionResolver.MAX_FRESH_AGE_MS + 1;
    assertEquals(StartPositionResolver.Decision.REJECTED_STALE,
                 resolver.offer(at(StartPosition.Kind.NETWORK, KYIV_LAT, KYIV_LON, 800, tooOld), NOW));
    // The saved position may be days old.
    assertEquals(StartPositionResolver.Decision.SHOWN,
                 resolver.offer(at(StartPosition.Kind.SAVED, KYIV_LAT, KYIV_LON, 20, 3 * 24 * 3600_000L), NOW));
    assertEquals(StartPositionResolver.Decision.REJECTED_STALE,
                 resolver.offer(at(StartPosition.Kind.SAVED, KYIV_LAT, KYIV_LON, 20,
                                   StartPositionResolver.MAX_SAVED_AGE_MS + 1),
                                NOW));
  }

  @Test
  public void rejectsNetworkPositionWithoutAccuracy()
  {
    final StartPositionResolver resolver = new StartPositionResolver();
    assertEquals(StartPositionResolver.Decision.REJECTED_NO_ACCURACY,
                 resolver.offer(at(StartPosition.Kind.NETWORK, KYIV_LAT, KYIV_LON, 0, 1000), NOW));
  }

  @Test
  public void savedPositionIsNotShownAsAccurate()
  {
    final StartPositionResolver resolver = new StartPositionResolver();
    resolver.offer(at(StartPosition.Kind.SAVED, KYIV_LAT, KYIV_LON, 5, 60_000), NOW);
    final StartPosition shown = resolver.getCurrent();
    assertNotNull(shown);
    assertEquals(StartPositionResolver.MIN_SAVED_ACCURACY_M, shown.accuracyM, 0);
  }

  @Test
  public void networkReplacesSavedButNotTheOtherWay()
  {
    final StartPositionResolver resolver = new StartPositionResolver();
    assertEquals(StartPositionResolver.Decision.SHOWN,
                 resolver.offer(at(StartPosition.Kind.SAVED, KYIV_LAT, KYIV_LON, 20, 3600_000), NOW));
    final StartPosition network = at(StartPosition.Kind.NETWORK, KYIV_LAT + 0.01, KYIV_LON, 900, 5000);
    assertEquals(StartPositionResolver.Decision.SHOWN, resolver.offer(network, NOW));
    assertEquals(StartPositionResolver.Decision.KEPT_BETTER_KIND,
                 resolver.offer(at(StartPosition.Kind.SAVED, KYIV_LAT, KYIV_LON, 20, 1000), NOW));
    assertSame(network, resolver.getCurrent());
  }

  @Test
  public void freshNetworkReplacesLastKnown()
  {
    final StartPositionResolver resolver = new StartPositionResolver();
    resolver.offer(at(StartPosition.Kind.NETWORK, KYIV_LAT, KYIV_LON, 1500, 600_000), NOW);
    final StartPosition fresh = at(StartPosition.Kind.NETWORK, KYIV_LAT + 0.005, KYIV_LON, 40, 0);
    assertEquals(StartPositionResolver.Decision.SHOWN, resolver.offer(fresh, NOW));
    assertEquals(StartPositionResolver.Decision.KEPT_NEWER,
                 resolver.offer(at(StartPosition.Kind.NETWORK, KYIV_LAT, KYIV_LON, 1500, 600_000), NOW));
    assertSame(fresh, resolver.getCurrent());
  }

  @Test
  public void alisaphoneIsTheBest()
  {
    final StartPositionResolver resolver = new StartPositionResolver();
    resolver.offer(at(StartPosition.Kind.NETWORK, KYIV_LAT, KYIV_LON, 900, 1000), NOW);
    final StartPosition alisaphone = at(StartPosition.Kind.ALISAPHONE, KYIV_LAT, KYIV_LON + 0.01, 30, 2000);
    assertEquals(StartPositionResolver.Decision.SHOWN, resolver.offer(alisaphone, NOW));
    assertEquals(StartPositionResolver.Decision.KEPT_BETTER_KIND,
                 resolver.offer(at(StartPosition.Kind.NETWORK, KYIV_LAT, KYIV_LON, 900, 0), NOW));
    assertSame(alisaphone, resolver.getCurrent());
  }

  @Test
  public void resetForgetsTheShownPosition()
  {
    final StartPositionResolver resolver = new StartPositionResolver();
    resolver.offer(at(StartPosition.Kind.NETWORK, KYIV_LAT, KYIV_LON, 900, 1000), NOW);
    resolver.reset();
    assertNull(resolver.getCurrent());
  }
}
