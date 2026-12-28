package app.organicmaps.nogps;

import android.Manifest;
import android.annotation.SuppressLint;
import android.app.ActivityManager;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothDevice;
import android.content.ActivityNotFoundException;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Build;
import android.os.PowerManager;
import android.provider.Settings;
import android.text.InputFilter;
import android.text.InputType;
import android.view.View;
import android.widget.EditText;
import android.widget.TextView;
import android.widget.Toast;
import androidx.core.app.NotificationManagerCompat;
import androidx.core.content.ContextCompat;
import app.organicmaps.MwmActivity;
import app.organicmaps.MwmApplication;
import app.organicmaps.R;
import app.organicmaps.maplayer.StatusBar;
import app.organicmaps.sdk.Map;
import app.organicmaps.sdk.location.LocationState;
import app.organicmaps.sdk.location.LocationUtils;
import app.organicmaps.sdk.location.NoGps;
import app.organicmaps.sdk.util.log.Logger;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.function.Consumer;

/** Live setup checklist at the top of the sensors sheet, also used to change cars and peers. */
final class SensorSetup
{
  private static final String TAG = "SensorSetup";
  private final Context mContext;
  private final SensorLink mLink;
  private final TextView mAccess;
  private final TextView mPair;
  private final TextView mMotion;
  private final TextView mPosition;
  private final Consumer<Runnable> mWithBluetooth;

  SensorSetup(View view, SensorsBottomSheet sheet, Consumer<Runnable> withBluetooth)
  {
    mContext = view.getContext();
    mWithBluetooth = withBluetooth;
    mLink = MwmApplication.from(mContext).getSensorLink();
    mAccess = view.findViewById(R.id.nogps_access);
    mPair = view.findViewById(R.id.nogps_pair);
    mMotion = view.findViewById(R.id.nogps_motion);
    mPosition = view.findViewById(R.id.nogps_start);
    mAccess.setOnClickListener(v -> permissions(sheet));
    mPair.setOnClickListener(v -> roles());
    mPosition.setOnClickListener(v -> {
      if (Map.isEngineCreated() && LocationState.getMode() == LocationState.NOT_FOLLOW_NO_POSITION
          && NoGps.getStatus().inertialEnabled)
        LocationState.nativeSwitchToNextMode();
      NoGps.nativeSetMarkByTap(true);
      Toast.makeText(mContext, R.string.nogps_mark_by_tap, Toast.LENGTH_LONG).show();
      sheet.dismiss();
    });
  }

  private boolean bluetoothAllowed()
  {
    return Build.VERSION.SDK_INT < Build.VERSION_CODES.S
        || ContextCompat.checkSelfPermission(mContext, Manifest.permission.BLUETOOTH_CONNECT)
               == PackageManager.PERMISSION_GRANTED;
  }

  private void settings(Intent intent)
  {
    try
    {
      mContext.startActivity(intent);
    }
    catch (ActivityNotFoundException | SecurityException e)
    {
      Logger.w(TAG, "Settings unavailable for " + intent.getAction(), e);
      Toast.makeText(mContext, R.string.nogps_settings_failed, Toast.LENGTH_LONG).show();
    }
  }

  private void appSettings()
  {
    final Uri app = Uri.parse("package:" + mContext.getPackageName());
    settings(new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, app));
  }

  private void permissions(SensorsBottomSheet sheet)
  {
    final String[] steps = {mContext.getString(R.string.nogps_bluetooth),
                            mContext.getString(R.string.location_settings),
                            mContext.getString(R.string.nogps_notifications),
                            mContext.getString(R.string.nogps_app_settings)};
    new MaterialAlertDialogBuilder(mContext).setTitle(R.string.nogps_setup).setItems(steps, (dialog, index) -> {
      switch (index)
      {
      case 0 -> mWithBluetooth.accept(() -> settings(new Intent(Settings.ACTION_BLUETOOTH_SETTINGS)));
      case 1 -> {
        if (LocationUtils.checkLocationPermission(mContext))
          settings(new Intent(Settings.ACTION_LOCATION_SOURCE_SETTINGS));
        else
          appSettings();
      }
      case 2 -> {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && sheet.getActivity() instanceof MwmActivity activity
            && ContextCompat.checkSelfPermission(mContext, Manifest.permission.POST_NOTIFICATIONS)
                   != PackageManager.PERMISSION_GRANTED)
          activity.requestPostNotificationsPermission();
        else
          appSettings();
      }
      case 3 -> appSettings();
      }
    }).show();
  }

  private String state(boolean enabled)
  {
    return mContext.getString(enabled ? R.string.nogps_step_ok : R.string.nogps_step_check);
  }

  @SuppressLint("MissingPermission")
  boolean update(NoGps.Status status)
  {
    final BluetoothAdapter bt = BluetoothAdapter.getDefaultAdapter();
    final PowerManager power = (PowerManager) mContext.getSystemService(Context.POWER_SERVICE);
    final ActivityManager activity = (ActivityManager) mContext.getSystemService(Context.ACTIVITY_SERVICE);
    final boolean background = !power.isPowerSaveMode()
        && (Build.VERSION.SDK_INT < Build.VERSION_CODES.P || !activity.isBackgroundRestricted());
    final boolean location = LocationUtils.checkLocationPermission(mContext)
        && LocationUtils.areLocationServicesTurnedOn(mContext);
    final boolean notifications = NotificationManagerCompat.from(mContext).areNotificationsEnabled();
    mAccess.setText(mContext.getString(R.string.nogps_access, state(bluetoothAllowed() && bt != null && bt.isEnabled()),
                                       state(location), state(notifications), state(background)));
    final String role = mContext.getString(switch (mLink.role())
    {
      case LOCAL -> R.string.nogps_device;
      case SEND -> R.string.nogps_role_send;
      case RECEIVE -> R.string.nogps_role_receive;
      case RECEIVE_LOCAL_OBD -> R.string.nogps_role_mixed;
    });
    mPair.setText(mContext.getString(R.string.nogps_pair, role, mContext.getString(mLink.stateText())));
    final SensorFrames.Motion motion = mLink.motion(status);
    mMotion.setText(switch (motion)
    {
      case LIVE -> R.string.nogps_motion_ok;
      case MISSING -> R.string.nogps_no_gyroscope;
      case WAITING -> R.string.nogps_motion_wait;
      case OFF -> R.string.nogps_motion_off;
    });
    mPosition.setText(mContext.getString(R.string.nogps_start, StatusBar.getSourceWord(mContext, status)));
    mPosition.setEnabled(status.getSource() != NoGps.PositionSource.GPS);
    return motion == SensorFrames.Motion.LIVE;
  }

  private void roles()
  {
    final String[] roles = {mContext.getString(R.string.nogps_role_local),
                            mContext.getString(R.string.nogps_role_send),
                            mContext.getString(R.string.nogps_role_receive),
                            mContext.getString(R.string.nogps_role_mixed)};
    new MaterialAlertDialogBuilder(mContext).setTitle(R.string.nogps_roles).setItems(roles, (dialog, index) -> {
      final SensorFrames.Role role = SensorFrames.Role.values()[index];
      if (role == SensorFrames.Role.LOCAL)
        mLink.configure(role, "", "");
      else
        mWithBluetooth.accept(() -> devices(false, address -> pair(role, address)));
    }).show();
  }

  private void pair(SensorFrames.Role role, String address)
  {
    final MaterialAlertDialogBuilder dialog = new MaterialAlertDialogBuilder(mContext)
        .setTitle(R.string.nogps_roles).setNegativeButton(R.string.cancel, null);
    if (role == SensorFrames.Role.SEND)
    {
      final String code = String.format(Locale.ROOT, "%08d", new SecureRandom().nextInt(100_000_000));
      dialog.setMessage(mContext.getString(R.string.nogps_code_show, code))
          .setPositiveButton(R.string.ok, (d, which) -> mLink.configure(role, address, code)).show();
      return;
    }
    final EditText input = new EditText(mContext);
    input.setInputType(InputType.TYPE_CLASS_NUMBER);
    input.setFilters(new InputFilter[] {new InputFilter.LengthFilter(8)});
    dialog.setMessage(R.string.nogps_code_enter).setView(input).setPositiveButton(R.string.ok, (d, which) -> {
      final String code = input.getText().toString();
      if (code.matches("[0-9]{8}"))
        mLink.configure(role, address, code);
      else
        Toast.makeText(mContext, R.string.nogps_code_enter, Toast.LENGTH_LONG).show();
    }).show();
  }

  @SuppressLint("MissingPermission")
  void devices(boolean obd, Consumer<String> choose)
  {
    final BluetoothAdapter bt = BluetoothAdapter.getDefaultAdapter();
    try
    {
      final List<BluetoothDevice> devices = bt == null || !bt.isEnabled() ? new ArrayList<>()
                                                                        : new ArrayList<>(bt.getBondedDevices());
      if (devices.isEmpty())
      {
        new MaterialAlertDialogBuilder(mContext).setMessage(R.string.nogps_pair_first)
            .setPositiveButton(R.string.settings, (d, i) -> settings(new Intent(Settings.ACTION_BLUETOOTH_SETTINGS)))
            .setNegativeButton(R.string.cancel, null).show();
        return;
      }
      final boolean canRemove = obd && !NoGps.getStatus().elm327Address.isEmpty();
      final String[] names = new String[devices.size() + (canRemove ? 1 : 0)];
      for (int i = 0; i < devices.size(); ++i)
      {
        final BluetoothDevice device = devices.get(i);
        final String name = device.getName() == null ? "?" : device.getName();
        names[i] = name + " (" + device.getAddress() + ")";
        if (obd && CarSetup.looksLikeAdapter(name))
          names[i] = mContext.getString(R.string.nogps_suggest, names[i]);
      }
      if (canRemove)
        names[devices.size()] = mContext.getString(R.string.nogps_remove_adapter);
      new MaterialAlertDialogBuilder(mContext).setTitle(obd ? R.string.nogps_choose_adapter : R.string.nogps_peer)
          .setItems(names, (dialog, i) -> choose.accept(i == devices.size() ? "" : devices.get(i).getAddress())).show();
    }
    catch (SecurityException e)
    {
      Logger.w(TAG, "Cannot read bonded devices", e);
      Toast.makeText(mContext, R.string.nogps_bt_permission_denied, Toast.LENGTH_LONG).show();
    }
  }
}
