package app.organicmaps.nogps;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class HeadUnitTest
{
  @Test
  public void phonesIncludingUnfoldedFold()
  {
    assertFalse(HeadUnit.detect(false, true, true, 360));
    assertFalse(HeadUnit.detect(false, true, true, 720));
  }

  @Test
  public void independentHeadUnitSignals()
  {
    assertTrue(HeadUnit.detect(true, true, true, 360));
    assertTrue(HeadUnit.detect(false, false, true, 360));
    assertTrue(HeadUnit.detect(false, true, false, 600));
    assertFalse(HeadUnit.detect(false, true, false, 599));
  }
}
