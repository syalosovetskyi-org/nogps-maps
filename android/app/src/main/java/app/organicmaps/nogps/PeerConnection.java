package app.organicmaps.nogps;

import android.annotation.SuppressLint;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothServerSocket;
import android.bluetooth.BluetoothSocket;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import app.organicmaps.sdk.util.log.Logger;
import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.Closeable;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.util.UUID;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.TimeUnit;

/** One worker per selected peer. Closing the server/socket unblocks accept, connect and stream I/O. */
@SuppressLint("MissingPermission") // Granted before selection. Revocation is handled on the worker.
final class PeerConnection
{
  private static final String TAG = "NonGPS peer";
  private static final UUID SERVICE = UUID.fromString("47df1327-5477-48f0-aa44-58c276214798");
  private final Handler mMain = new Handler(Looper.getMainLooper());
  private final ArrayBlockingQueue<PeerWire.Packet> mQueue = new ArrayBlockingQueue<>(25);
  private final SensorLink mLink;
  private final String mAddress;
  private final String mCode;
  private final boolean mSender;
  private volatile boolean mStopped;
  private volatile BluetoothServerSocket mServer;
  private volatile BluetoothSocket mSocket;
  private volatile long mLastIo;
  private final Runnable mWatchdog = this::checkTimeout;

  PeerConnection(SensorLink link, String address, String code, boolean sender)
  {
    mLink = link;
    mAddress = address;
    mCode = code;
    mSender = sender;
  }

  void start()
  {
    new Thread(this::run, TAG).start();
    mMain.postDelayed(mWatchdog, 1000);
  }

  void stop()
  {
    mStopped = true;
    mMain.removeCallbacks(mWatchdog);
    close(mServer);
    close(mSocket);
  }

  private void checkTimeout()
  {
    final BluetoothSocket socket = mSocket;
    if (socket != null && SystemClock.elapsedRealtime() - mLastIo > 10000)
    {
      Logger.w(TAG, "Peer timed out");
      close(socket);
    }
    mMain.postDelayed(mWatchdog, 1000);
  }

  private static void close(Closeable socket)
  {
    if (socket == null)
      return;
    try
    {
      socket.close();
    }
    catch (IOException e)
    {
      Logger.w(TAG, "Closing Bluetooth connection", e);
    }
  }

  void send(PeerWire.Packet packet)
  {
    if (!mQueue.offer(packet))
    {
      mQueue.poll();
      mQueue.offer(packet);
    }
  }

  private BluetoothSocket open() throws IOException
  {
    final BluetoothAdapter adapter = BluetoothAdapter.getDefaultAdapter();
    if (adapter == null || !adapter.isEnabled())
      throw new IOException("Bluetooth unavailable");
    final BluetoothDevice peer = adapter.getRemoteDevice(mAddress);
    if (peer.getBondState() != BluetoothDevice.BOND_BONDED)
      throw new IOException("Selected device is no longer paired");
    if (mSender)
      return peer.createRfcommSocketToServiceRecord(SERVICE);
    try (BluetoothServerSocket server = adapter.listenUsingRfcommWithServiceRecord("NonGPS Maps", SERVICE))
    {
      mServer = server;
      while (!mStopped)
      {
        final BluetoothSocket socket = server.accept();
        final BluetoothDevice remote = socket.getRemoteDevice();
        if (PeerWire.trusted(mAddress, remote.getAddress(), remote.getBondState() == BluetoothDevice.BOND_BONDED))
          return socket;
        Logger.w(TAG, "Rejected unselected Bluetooth device");
        close(socket);
      }
      throw new IOException("Receiver stopped");
    }
    finally
    {
      mServer = null;
    }
  }

  private void run()
  {
    while (!mStopped)
    {
      try (BluetoothSocket socket = open())
      {
        mLastIo = SystemClock.elapsedRealtime();
        mSocket = socket;
        if (mStopped)
          return;
        if (mSender)
          socket.connect();
        final DataInputStream in = new DataInputStream(new BufferedInputStream(socket.getInputStream()));
        final DataOutputStream out = new DataOutputStream(new BufferedOutputStream(socket.getOutputStream()));
        PeerWire.authenticate(in, out, mCode, mSender);
        mQueue.clear();
        mMain.post(() -> mLink.connected(this));
        final PeerWire wire = new PeerWire();
        while (!mStopped)
        {
          if (mSender)
          {
            final PeerWire.Packet packet = mQueue.poll(500, TimeUnit.MILLISECONDS);
            out.writeLong(SystemClock.elapsedRealtimeNanos());
            (packet == null ? PeerWire.idle() : packet).write(out);
            out.flush();
          }
          else
          {
            final PeerWire.Frame frame = wire.read(in, in.readLong(), SystemClock.elapsedRealtimeNanos());
            if (frame != null)
              mMain.post(() -> mLink.receive(this, frame));
          }
          mLastIo = SystemClock.elapsedRealtime();
        }
      }
      catch (IOException | SecurityException | IllegalArgumentException e)
      {
        if (!mStopped)
          Logger.w(TAG, "Connection failed, retrying in 3 s", e);
      }
      catch (InterruptedException e)
      {
        Logger.w(TAG, "Peer worker interrupted", e);
        Thread.currentThread().interrupt();
        return;
      }
      finally
      {
        mSocket = null;
        mMain.post(() -> mLink.disconnected(this));
      }
      if (!mStopped)
        SystemClock.sleep(3000);
    }
  }
}
