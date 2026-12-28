package app.organicmaps.nogps;

import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.SecureRandom;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

/** Inside a secure, bonded RFCOMM socket. Both installations must also know the pairing code. */
final class PeerWire
{
  private static final int VERSION = 0x4e475001;
  private static final int IDLE = 0;
  private static final int IMU = 1;
  private static final int SPEED = 2;
  private static final int FIX = 3;

  static boolean trusted(String selected, String remote, boolean bonded)
  {
    return bonded && selected != null && !selected.isEmpty() && selected.equals(remote);
  }

  static void authenticate(DataInputStream in, DataOutputStream out, String code, boolean sender) throws IOException
  {
    if (!code.matches("[0-9]{8}"))
      throw new IOException("Invalid pairing code format");
    final byte[] nonce = new byte[32];
    new SecureRandom().nextBytes(nonce);
    out.writeInt(VERSION);
    out.write(nonce);
    out.flush();
    if (in.readInt() != VERSION)
      throw new IOException("Incompatible NonGPS protocol");
    final byte[] other = new byte[32];
    in.readFully(other);
    try
    {
      final Mac mac = Mac.getInstance("HmacSHA256");
      mac.init(new SecretKeySpec(code.getBytes(StandardCharsets.US_ASCII), "HmacSHA256"));
      mac.update((byte) (sender ? 1 : 0));
      mac.update(nonce);
      out.write(mac.doFinal(other));
      out.flush();
      final byte[] proof = new byte[32];
      in.readFully(proof);
      mac.update((byte) (sender ? 0 : 1));
      mac.update(other);
      if (!MessageDigest.isEqual(mac.doFinal(nonce), proof))
        throw new IOException("NonGPS pairing failed");
    }
    catch (GeneralSecurityException e)
    {
      throw new IOException("Cannot verify NonGPS peer", e);
    }
  }

  interface Packet
  {
    void write(DataOutputStream out) throws IOException;
  }

  interface Frame
  {
    boolean deliver(SensorFrames frames, long nowNs, boolean localObd);
  }

  static Packet idle()
  {
    return out -> out.writeByte(IDLE);
  }

  static Packet imu(long ns, float[] gyro, float[] accel)
  {
    return out -> {
      out.writeByte(IMU);
      out.writeLong(ns);
      for (int i = 0; i < 3; ++i)
        out.writeFloat(gyro[i]);
      for (int i = 0; i < 3; ++i)
        out.writeFloat(accel[i]);
    };
  }

  static Packet speed(int kmh, long ms)
  {
    return out -> {
      out.writeByte(SPEED);
      out.writeLong(ms);
      out.writeInt(kmh);
    };
  }

  static Packet fix(int source, double lat, double lon, float accuracy, long ms, float bearing, float speed)
  {
    return out -> {
      out.writeByte(FIX);
      out.writeLong(ms);
      out.writeByte(source);
      out.writeDouble(lat);
      out.writeDouble(lon);
      out.writeFloat(accuracy);
      out.writeFloat(bearing);
      out.writeFloat(speed);
    };
  }

  // The minimum observed difference approximates the clock offset without including queueing delays.
  private long mOffsetNs = Long.MAX_VALUE;

  Frame read(DataInputStream in, long sentNs, long receivedNs) throws IOException
  {
    if (sentNs <= 0)
      throw new IOException("Invalid sender clock");
    mOffsetNs = Math.min(mOffsetNs, receivedNs - sentNs);
    final long offsetMs = mOffsetNs / SensorFrames.NS_PER_MS;
    return switch (in.readUnsignedByte())
    {
      case IDLE -> null;
      case IMU ->
      {
        final long[] ns = {in.readLong() + mOffsetNs};
        final float[] gyro = {in.readFloat(), in.readFloat(), in.readFloat()};
        final float[] accel = {in.readFloat(), in.readFloat(), in.readFloat()};
        yield (frames, now, local) -> frames.imu(ns, gyro, accel, now);
      }
      case SPEED ->
      {
        final long ms = in.readLong() + offsetMs;
        final int kmh = in.readInt();
        yield (frames, now, local) -> frames.speed(kmh, ms, now / SensorFrames.NS_PER_MS, local);
      }
      case FIX ->
      {
        final long ms = in.readLong() + offsetMs;
        final int source = in.readUnsignedByte();
        final double lat = in.readDouble();
        final double lon = in.readDouble();
        final float accuracy = in.readFloat();
        final float bearing = in.readFloat();
        final float speed = in.readFloat();
        yield (frames, now, local) -> frames.fix(source, false, lat, lon, accuracy, ms, bearing, speed,
                                                  now / SensorFrames.NS_PER_MS);
      }
      default -> throw new IOException("Unknown NonGPS frame");
    };
  }
}
