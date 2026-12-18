package app.organicmaps.nogps;

import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;

final class LinkCaller
{
  static final String PACKAGE = "com.alisaphone";
  // Current signing certificate SHA-256 digests, in hex. No release certificate supplied yet.
  static final String[] PINS = {};

  private LinkCaller() {}

  static boolean allowed(String[] packages, byte[] certificate, String... pins)
  {
    if (packages == null || packages.length != 1 || !PACKAGE.equals(packages[0])
        || certificate == null || certificate.length == 0)
      return false;

    try
    {
      final byte[] digest = MessageDigest.getInstance("SHA-256").digest(certificate);
      final StringBuilder hex = new StringBuilder(64);
      for (byte b : digest)
        hex.append(Character.forDigit((b & 0xff) >> 4, 16)).append(Character.forDigit(b & 15, 16));
      for (String pin : pins)
        if (hex.toString().equalsIgnoreCase(pin))
          return true;
      return false;
    }
    catch (NoSuchAlgorithmException e)
    {
      throw new SecurityException("Cannot verify signing certificate", e);
    }
  }
}
