package app.organicmaps.nogps;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.io.PipedInputStream;
import java.io.PipedOutputStream;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import org.junit.Test;

public class PeerWireTest implements SensorFrames.Sink
{
  private static final long MS = SensorFrames.NS_PER_MS;
  private static final long NOW = 9000 * MS;
  private static final float[] XYZ = {1, 2, 3};
  private final SensorFrames mFrames = new SensorFrames(this);
  private final PeerWire mWire = new PeerWire();
  private long mTime;
  private int mCount;
  private int mSpeed = -1;
  private boolean mGps;
  private float mBearing;

  @Override
  public void imu(long ns, float[] gyro, float[] accel, int offset)
  {
    assertEquals(1, gyro[offset], 0);
    assertEquals(3, accel[offset + 2], 0);
    mTime = ns;
    ++mCount;
  }

  @Override
  public void speed(int kmh, long ms)
  {
    mSpeed = kmh;
    mTime = ms;
  }

  @Override
  public void fix(boolean gps, double lat, double lon, float accuracy, long ms, float bearing, float speed)
  {
    mGps = gps;
    mTime = ms;
    mBearing = bearing;
  }

  private PeerWire.Frame frame(PeerWire.Packet packet) throws IOException
  {
    final ByteArrayOutputStream bytes = new ByteArrayOutputStream();
    packet.write(new DataOutputStream(bytes));
    return mWire.read(new DataInputStream(new ByteArrayInputStream(bytes.toByteArray())), 30000 * MS, NOW);
  }

  @Test
  public void missingGyroAndFallback()
  {
    assertEquals(SensorFrames.Motion.MISSING, SensorFrames.motion(false, true, false, false));
    assertEquals(SensorFrames.Motion.WAITING, SensorFrames.motion(true, true, false, false));
    assertEquals(SensorFrames.Motion.OFF, SensorFrames.motion(true, false, false, false));
    assertEquals(SensorFrames.Motion.LIVE, SensorFrames.motion(true, true, true, false));
    assertTrue(mFrames.imu(new long[] {NOW}, XYZ, XYZ, NOW));
    assertEquals(SensorFrames.Motion.LIVE, SensorFrames.motion(false, true, false, mFrames.active(9000)));
    assertEquals(SensorFrames.Motion.MISSING, SensorFrames.motion(false, true, false, mFrames.active(11000)));
  }

  @Test
  public void bondedAndSelected()
  {
    assertTrue(PeerWire.trusted("a", "a", true));
    assertFalse(PeerWire.trusted("a", "b", true));
    assertFalse(PeerWire.trusted("a", "a", false));
    assertFalse(PeerWire.trusted(null, "a", true));
  }

  private void handshake(String receiverCode, boolean receiverSends) throws Exception
  {
    try (PipedInputStream a = new PipedInputStream(); PipedInputStream b = new PipedInputStream();
         DataOutputStream toA = new DataOutputStream(new PipedOutputStream(a));
         DataOutputStream toB = new DataOutputStream(new PipedOutputStream(b)))
    {
      final FutureTask<Void> sender = new FutureTask<>(() -> {
        PeerWire.authenticate(new DataInputStream(a), toB, "01234567", true);
        return null;
      });
      new Thread(sender).start();
      try
      {
        PeerWire.authenticate(new DataInputStream(b), toA, receiverCode, receiverSends);
      }
      catch (IOException e)
      {
        assertThrows(ExecutionException.class, () -> sender.get(2, TimeUnit.SECONDS));
        throw e;
      }
      sender.get(2, TimeUnit.SECONDS);
    }
  }

  @Test(timeout = 5000)
  public void mutualPairing() throws Exception
  {
    handshake("01234567", false);
    assertThrows(IOException.class, () -> handshake("01234568", false));
    assertThrows(IOException.class, () -> handshake("01234567", true));
  }

  @Test
  public void remoteAndLocalObd() throws IOException
  {
    final PeerWire.Frame speed = frame(PeerWire.speed(36, 29850));
    assertFalse(speed.deliver(mFrames, NOW, false));
    assertTrue(frame(PeerWire.imu(29980 * MS, XYZ, XYZ)).deliver(mFrames, NOW, false));
    assertEquals(8980 * MS, mTime);
    assertFalse(speed.deliver(mFrames, NOW, true));
    assertEquals(-1, mSpeed);
    assertTrue(speed.deliver(mFrames, NOW, false));
    assertEquals(8850, mTime);
    assertEquals(36, mSpeed);
    assertFalse(speed.deliver(mFrames, NOW, false));
    assertFalse(frame(PeerWire.speed(-1, 29999)).deliver(mFrames, NOW, false));
    assertFalse(frame(PeerWire.speed(256, 29999)).deliver(mFrames, NOW, false));
    assertFalse(frame(PeerWire.speed(30, 27000)).deliver(mFrames, NOW, false));
    assertTrue(frame(PeerWire.speed(0, 29999)).deliver(mFrames, NOW, false));
    assertNull(frame(PeerWire.idle()));
    assertTrue(mFrames.active(10979));
    assertFalse(mFrames.active(10980));
    assertFalse(mFrames.speed(36, 10980, 10980, false));
  }

  @Test
  public void onlyGpsAndNetwork() throws IOException
  {
    assertTrue(mFrames.imu(new long[] {NOW}, XYZ, XYZ, NOW));
    for (int source : new int[] {2 /* DEAD_RECKONING */, 3, 255})
      assertFalse(frame(PeerWire.fix(source, 50, 30, 10, 30000, 90, 10)).deliver(mFrames, NOW, false));
    assertFalse(mFrames.fix(1, true, 50, 30, 10, 9000, 90, 10, 9000));
    assertFalse(mFrames.fix(1, false, 91, 30, 10, 9000, 90, 10, 9000));
    assertFalse(mFrames.fix(1, false, 50, Double.NaN, 10, 9000, 90, 10, 9000));
    assertFalse(mFrames.fix(1, false, 50, 30, 0, 9000, 90, 10, 9000));
    assertTrue(frame(PeerWire.fix(1, 50, 30, 10, 29900, 90, 10)).deliver(mFrames, NOW, false));
    assertEquals(8900, mTime);
    assertTrue(mGps);
    assertEquals(90, mBearing, 0);
    assertTrue(frame(PeerWire.fix(0, 50, 30, 10, 29900, 90, 10)).deliver(mFrames, NOW, true));
    assertFalse(mGps);
    assertTrue(Float.isNaN(mBearing));
  }

  @Test
  public void atomicImuValidation()
  {
    final float[] pair = {1, 2, 3, 1, 2, 3};
    final long[] times = {NOW - 20 * MS, NOW};
    assertFalse(mFrames.imu(times, XYZ, pair, NOW));
    assertFalse(mFrames.imu(null, pair, pair, NOW));
    assertFalse(mFrames.imu(new long[] {NOW, NOW}, pair, pair, NOW));
    assertFalse(mFrames.imu(new long[] {NOW, NOW - 1}, pair, pair, NOW));
    assertFalse(mFrames.imu(new long[] {NOW + 1}, XYZ, XYZ, NOW));
    assertFalse(mFrames.imu(new long[] {NOW - 2000 * MS}, XYZ, XYZ, NOW));
    assertFalse(mFrames.imu(times, pair, new float[] {1, 2, 3, 1, 2, Float.NaN}, NOW));
    assertFalse(mFrames.imu(new long[65], new float[195], new float[195], NOW));
    assertEquals(0, mCount);
    assertTrue(mFrames.imu(times, pair, pair, NOW));
    assertEquals(2, mCount);
    assertFalse(mFrames.imu(times, pair, pair, NOW));
    assertFalse(mFrames.active(11000));
    assertTrue(mFrames.imu(new long[] {12000 * MS}, XYZ, XYZ, 12000 * MS));
    assertTrue(mFrames.active(12000));
  }

  @Test
  public void invalidPacketFailsClosed()
  {
    assertThrows(IOException.class, () -> frame(out -> out.writeByte(99)));
    assertThrows(IOException.class, () -> frame(out -> out.writeByte(1)));
  }
}
