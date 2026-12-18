package app.organicmaps.nogps;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class LinkCallerTest
{
  private static final String[] PACKAGES = {"com.alisaphone"};
  private static final byte[] CERT = {97, 98, 99};
  private static final String PIN = "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad";

  @Test
  public void pinsAndPackageMustBothMatch()
  {
    assertTrue(LinkCaller.allowed(PACKAGES, CERT, "", PIN));
    assertFalse(LinkCaller.allowed(PACKAGES, CERT));
    assertFalse(LinkCaller.allowed(PACKAGES, CERT, ""));
    assertFalse(LinkCaller.allowed(PACKAGES, new byte[] {1}, PIN));
    assertFalse(LinkCaller.allowed(PACKAGES, null, PIN));
    assertFalse(LinkCaller.allowed(new String[] {"other"}, CERT, PIN));
    assertFalse(LinkCaller.allowed(null, CERT, PIN));
    assertFalse(LinkCaller.allowed(new String[] {"com.alisaphone", "other"}, CERT, PIN));
  }
}
