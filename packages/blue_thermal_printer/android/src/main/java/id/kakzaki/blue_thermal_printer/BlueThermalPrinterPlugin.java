package id.kakzaki.blue_thermal_printer;

import android.Manifest;
import android.app.Activity;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothClass;
import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothManager;
import android.bluetooth.BluetoothSocket;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.PackageManager;

import androidx.annotation.NonNull;
import androidx.core.app.ActivityCompat;
import androidx.core.content.ContextCompat;

import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.net.Uri;
import android.os.Build;
import android.provider.Settings;
import android.util.Log;
import android.os.AsyncTask;
import android.os.Handler;
import android.os.Looper;

import java.io.IOException;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import io.flutter.embedding.engine.plugins.FlutterPlugin;
import io.flutter.embedding.engine.plugins.activity.ActivityAware;
import io.flutter.embedding.engine.plugins.activity.ActivityPluginBinding;
import io.flutter.plugin.common.BinaryMessenger;
import io.flutter.plugin.common.EventChannel;
import io.flutter.plugin.common.EventChannel.StreamHandler;
import io.flutter.plugin.common.EventChannel.EventSink;
import io.flutter.plugin.common.MethodCall;
import io.flutter.plugin.common.MethodChannel;
import io.flutter.plugin.common.MethodChannel.MethodCallHandler;
import io.flutter.plugin.common.MethodChannel.Result;
import io.flutter.plugin.common.PluginRegistry.RequestPermissionsResultListener;

import com.google.zxing.BarcodeFormat;
import com.google.zxing.MultiFormatWriter;
import com.google.zxing.common.BitMatrix;
import com.journeyapps.barcodescanner.BarcodeEncoder;

public class BlueThermalPrinterPlugin implements FlutterPlugin, ActivityAware,MethodCallHandler, RequestPermissionsResultListener {

  private static final String TAG = "BThermalPrinterPlugin";
  private static final String NAMESPACE = "blue_thermal_printer";
  private static final int REQUEST_BLUETOOTH_PERMISSIONS = 1452;
  private static final long CONNECT_TIMEOUT_MS = 12000;
  private static final long WRITE_TIMEOUT_MS = 10000;
  // Bluetooth SIG Class of Device, bit 7 of the Imaging minor class.
  private static final int IMAGING_PRINTER_BIT = 0x80;
  private static final UUID MY_UUID = UUID.fromString("00001101-0000-1000-8000-00805F9B34FB");
  private final Handler mainHandler = new Handler(Looper.getMainLooper());
  private final Object connectionLock = new Object();
  private volatile ConnectedThread connection;
  private ConnectAttempt connectAttempt;
  private BluetoothAdapter mBluetoothAdapter;

  private Result pendingResult;

  private EventSink readSink;
  private EventSink statusSink;

  private ActivityPluginBinding activityBinding;
  private Context context;
  private MethodChannel channel;

  private EventChannel stateChannel;
  private EventChannel readChannel;

  private Activity activity;

  public BlueThermalPrinterPlugin() {
  }

  @Override
  public void onAttachedToEngine(@NonNull FlutterPluginBinding binding) {
    context = binding.getApplicationContext();
    BinaryMessenger messenger = binding.getBinaryMessenger();
    channel = new MethodChannel(messenger, NAMESPACE + "/methods");
    channel.setMethodCallHandler(this);
    stateChannel = new EventChannel(messenger, NAMESPACE + "/state");
    stateChannel.setStreamHandler(stateStreamHandler);
    readChannel = new EventChannel(messenger, NAMESPACE + "/read");
    readChannel.setStreamHandler(readResultsHandler);
    BluetoothManager manager = context.getSystemService(BluetoothManager.class);
    mBluetoothAdapter = manager == null ? null : manager.getAdapter();
  }

  @Override
  public void onDetachedFromEngine(@NonNull FlutterPluginBinding binding) {
    stateStreamHandler.onCancel(null);
    readResultsHandler.onCancel(null);
    channel.setMethodCallHandler(null);
    stateChannel.setStreamHandler(null);
    readChannel.setStreamHandler(null);
    cancelConnect("connect_cancelled");
    closeConnection(connection);
  }

  @Override
  public void onAttachedToActivity(@NonNull ActivityPluginBinding binding) {
    activityBinding = binding;
    activity = binding.getActivity();
    binding.addRequestPermissionsResultListener(this);
  }

  @Override
  public void onDetachedFromActivityForConfigChanges() {
    onDetachedFromActivity();
  }

  @Override
  public void onReattachedToActivityForConfigChanges(@NonNull ActivityPluginBinding binding) {
    onAttachedToActivity(binding);
  }

  @Override
  public void onDetachedFromActivity() {
    activityBinding.removeRequestPermissionsResultListener(this);
    activityBinding = null;
    activity = null;
    if (pendingResult != null) {
      pendingResult.error("no_permissions", "Bluetooth permission request was interrupted", null);
      pendingResult = null;
    }
  }

  // MethodChannel.Result wrapper that responds on the platform thread.
  private static class MethodResultWrapper implements Result {
    private final Result methodResult;
    private final Handler handler;

    MethodResultWrapper(Result result) {
      methodResult = result;
      handler = new Handler(Looper.getMainLooper());
    }

    @Override
    public void success(final Object result) {
      handler.post(() -> methodResult.success(result));
    }

    @Override
    public void error(@NonNull final String errorCode, final String errorMessage, final Object errorDetails) {
      handler.post(() -> methodResult.error(errorCode, errorMessage, errorDetails));
    }

    @Override
    public void notImplemented() {
      handler.post(methodResult::notImplemented);
    }
  }

  @Override
  public void onMethodCall(@NonNull MethodCall call, @NonNull Result rawResult) {
    Result result = new MethodResultWrapper(rawResult);

    if (mBluetoothAdapter == null && !"isAvailable".equals(call.method)
        && !"openAppSettings".equals(call.method)) {
      result.error("bluetooth_unavailable", "the device does not have bluetooth", null);
      return;
    }

    final Map<String, Object> arguments = call.arguments();
    switch (call.method) {

      case "state":
        state(result);
        break;

      case "isAvailable":
        result.success(mBluetoothAdapter != null);
        break;

      case "isOn":
        try {
          result.success(mBluetoothAdapter.isEnabled());
        } catch (Exception ex) {
          result.error("Error", ex.getMessage(), exceptionToString(ex));
        }
        break;

      case "isConnected":
        ConnectedThread current = connection;
        result.success(current != null && current.isConnected());
        break;

      case "isDeviceConnected":
        if (arguments.containsKey("address")) {
          String address = (String) arguments.get("address");
          isDeviceConnected(result, address);
        } else {
          result.error("invalid_argument", "argument 'address' not found", null);
        }
        break;

      case "openSettings":
        openSettings(result, new Intent(Settings.ACTION_BLUETOOTH_SETTINGS));
        break;

      case "openAppSettings":
        openSettings(result, new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
            Uri.fromParts("package", context.getPackageName(), null)));
        break;

      case "getBondedDevices":
        try {
          if (!hasConnectPermission()) {
            if (arguments != null && Boolean.FALSE.equals(arguments.get("requestPermission"))) {
              result.error("no_permissions", "Bluetooth permission is required", null);
            } else if (pendingResult != null) {
              result.error("permission_pending", "A Bluetooth permission request is already open", null);
            } else if (activity == null) {
              result.error("no_permissions", "Bluetooth permission requires an active screen", null);
            } else {
              pendingResult = result;
              ActivityCompat.requestPermissions(activity,
                      new String[] { Manifest.permission.BLUETOOTH_CONNECT }, REQUEST_BLUETOOTH_PERMISSIONS);
            }
            break;
          }
          getBondedDevices(result);

        } catch (Exception ex) {
          if (pendingResult == result) pendingResult = null;
          result.error("Error", ex.getMessage(), exceptionToString(ex));
        }

        break;

      case "connect":
        if (arguments.containsKey("address")) {
          String address = (String) arguments.get("address");
          connect(result, address);
        } else {
          result.error("invalid_argument", "argument 'address' not found", null);
        }
        break;

      case "disconnect":
        disconnect(result);
        break;

      case "write":
        if (arguments.containsKey("message")) {
          String message = (String) arguments.get("message");
          write(result, message);
        } else {
          result.error("invalid_argument", "argument 'message' not found", null);
        }
        break;

      case "writeBytes":
        if (arguments.containsKey("message")) {
          byte[] message = (byte[]) arguments.get("message");
          writeBytes(result, message);
        } else {
          result.error("invalid_argument", "argument 'message' not found", null);
        }
        break;

      case "printCustom":
        if (arguments.containsKey("message")) {
          String message = (String) arguments.get("message");
          int size = (int) arguments.get("size");
          int align = (int) arguments.get("align");
          String charset = (String) arguments.get("charset");
          printCustom(result, message, size, align, charset);
        } else {
          result.error("invalid_argument", "argument 'message' not found", null);
        }
        break;

      case "printNewLine":
        printNewLine(result);
        break;

      case "paperCut":
        paperCut(result);
        break;

      case "drawerPin2":
        drawerPin2(result);
        break;

      case "drawerPin5":
        drawerPin5(result);
        break;

      case "printImage":
        if (arguments.containsKey("pathImage")) {
          String pathImage = (String) arguments.get("pathImage");
          printImage(result, pathImage);
        } else {
          result.error("invalid_argument", "argument 'pathImage' not found", null);
        }
        break;

        case "printImageBytes":
        if (arguments.containsKey("bytes")) {
          byte[] bytes = (byte[]) arguments.get("bytes");
          printImageBytes(result, bytes);
        } else {
          result.error("invalid_argument", "argument 'bytes' not found", null);
        }
        break;

      case "printQRcode":
        if (arguments.containsKey("textToQR")) {
          String textToQR = (String) arguments.get("textToQR");
          int width = (int) arguments.get("width");
          int height = (int) arguments.get("height");
          int align = (int) arguments.get("align");
          printQRcode(result, textToQR, width, height, align);
        } else {
          result.error("invalid_argument", "argument 'textToQR' not found", null);
        }
        break;
      case "printLeftRight":
        if (arguments.containsKey("string1")) {
          String string1 = (String) arguments.get("string1");
          String string2 = (String) arguments.get("string2");
          int size = (int) arguments.get("size");
          String charset = (String) arguments.get("charset");
          String format = (String) arguments.get("format");
          printLeftRight(result, string1, string2, size, charset,format);
        } else {
          result.error("invalid_argument", "argument 'message' not found", null);
        }
        break;
      case "print3Column":
        if (arguments.containsKey("string1")) {
          String string1 = (String) arguments.get("string1");
          String string2 = (String) arguments.get("string2");
          String string3 = (String) arguments.get("string3");
          int size = (int) arguments.get("size");
          String charset = (String) arguments.get("charset");
          String format = (String) arguments.get("format");
          print3Column(result, string1, string2,string3, size, charset,format);
        } else {
          result.error("invalid_argument", "argument 'message' not found", null);
        }
        break;
      case "print4Column":
        if (arguments.containsKey("string1")) {
          String string1 = (String) arguments.get("string1");
          String string2 = (String) arguments.get("string2");
          String string3 = (String) arguments.get("string3");
          String string4 = (String) arguments.get("string4");
          int size = (int) arguments.get("size");
          String charset = (String) arguments.get("charset");
          String format = (String) arguments.get("format");
          print4Column(result, string1, string2,string3,string4, size, charset,format);
        } else {
          result.error("invalid_argument", "argument 'message' not found", null);
        }
        break;
      default:
        result.notImplemented();
        break;
    }
  }

  private void openSettings(Result result, Intent intent) {
    try {
      context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
      result.success(true);
    } catch (RuntimeException ex) {
      result.error("settings_unavailable", ex.getMessage(), null);
    }
  }

  /**
   * @param requestCode  requestCode
   * @param permissions  permissions
   * @param grantResults grantResults
   * @return boolean
   */
  @Override
  public boolean onRequestPermissionsResult(int requestCode, @NonNull String[] permissions, @NonNull int[] grantResults) {

    if (requestCode != REQUEST_BLUETOOTH_PERMISSIONS) return false;
    Result result = pendingResult;
    pendingResult = null;
    if (result != null) {
      if (hasConnectPermission()) {
        try {
          getBondedDevices(result);
        } catch (Exception ex) {
          result.error("bluetooth_unavailable", ex.getMessage(), null);
        }
      } else {
        boolean canRequestAgain = activity != null && ActivityCompat.shouldShowRequestPermissionRationale(
            activity, Manifest.permission.BLUETOOTH_CONNECT);
        result.error(grantResults.length == 0 || canRequestAgain ? "no_permissions" : "permission_settings",
            "Bluetooth permission is required to use a paired printer", null);
      }
    }
    return true;
  }

  private void state(Result result) {
    try {
      result.success(mBluetoothAdapter.getState());
    } catch (SecurityException e) {
      result.success(-1);
    }
  }

  private boolean hasConnectPermission() {
    return Build.VERSION.SDK_INT < Build.VERSION_CODES.S
        || ContextCompat.checkSelfPermission(context, Manifest.permission.BLUETOOTH_CONNECT)
            == PackageManager.PERMISSION_GRANTED;
  }

  private void getBondedDevices(Result result) {
    if (!mBluetoothAdapter.isEnabled()) {
      result.error("bluetooth_off", "Bluetooth is off", null);
      return;
    }
    List<Map<String, Object>> list = new ArrayList<>();

    for (BluetoothDevice device : mBluetoothAdapter.getBondedDevices()) {
      Map<String, Object> ret = new HashMap<>();
      ret.put("address", device.getAddress());
      ret.put("name", device.getName());
      ret.put("type", device.getType());
      BluetoothClass deviceClass = device.getBluetoothClass();
      ret.put("isPrinter", deviceClass != null
          && deviceClass.getMajorDeviceClass() == BluetoothClass.Device.Major.IMAGING
          && (deviceClass.getDeviceClass() & IMAGING_PRINTER_BIT) != 0);
      list.add(ret);
    }

    result.success(list);
  }


  /**
   * @param result  result
   * @param address address
   */
  private void isDeviceConnected(Result result, String address) {

    ConnectedThread current = connection;
    result.success(current != null && current.isConnected()
        && current.address.equalsIgnoreCase(address));
  }

  private String exceptionToString(Exception ex) {
    StringWriter sw = new StringWriter();
    PrintWriter pw = new PrintWriter(sw);
    ex.printStackTrace(pw);
    return sw.toString();
  }

  /**
   * @param result  result
   * @param address address
   */
  private final class ConnectAttempt {
    final Result result;
    final Runnable timeout;
    BluetoothSocket socket;

    ConnectAttempt(Result result) {
      this.result = result;
      timeout = () -> failConnect(this, "connect_timeout", "Printer did not respond");
    }
  }

  private void connect(Result result, String address) {
    if (!BluetoothAdapter.checkBluetoothAddress(address)) {
      result.error("invalid_argument", "Invalid Bluetooth address", null);
      return;
    }
    if (!hasConnectPermission()) {
      result.error("no_permissions", "Bluetooth permission is required to connect", null);
      return;
    }
    if (!mBluetoothAdapter.isEnabled()) {
      result.error("bluetooth_off", "Bluetooth is off", null);
      return;
    }

    ConnectedThread current = connection;
    if (current != null && current.isConnected() && current.address.equalsIgnoreCase(address)) {
      result.success(true);
      return;
    }

    ConnectAttempt attempt = new ConnectAttempt(result);
    synchronized (connectionLock) {
      if (connectAttempt != null) {
        result.error("connect_busy", "Another connection is in progress", null);
        return;
      }
      connectAttempt = attempt;
    }

    mainHandler.postDelayed(attempt.timeout, CONNECT_TIMEOUT_MS);
    closeConnection(current);
    AsyncTask.execute(() -> connectOnWorker(attempt, address));
  }

  private void connectOnWorker(ConnectAttempt attempt, String address) {
    try {
      BluetoothDevice device = mBluetoothAdapter.getRemoteDevice(address);
      if (device.getBondState() != BluetoothDevice.BOND_BONDED) {
        failConnect(attempt, "not_paired", "Printer is no longer paired");
        return;
      }
      if (device.getType() == BluetoothDevice.DEVICE_TYPE_LE) {
        failConnect(attempt, "unsupported_device", "Printer requires Bluetooth Classic");
        return;
      }
      if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S
          || ContextCompat.checkSelfPermission(context, Manifest.permission.BLUETOOTH_SCAN)
              == PackageManager.PERMISSION_GRANTED) {
        mBluetoothAdapter.cancelDiscovery();
      }

      BluetoothSocket socket;
      try {
        socket = openSocket(attempt, device.createRfcommSocketToServiceRecord(MY_UUID));
      } catch (IOException secureError) {
        synchronized (connectionLock) {
          if (connectAttempt != attempt) return;
        }
        // Some paired ESC/POS printers only accept insecure RFCOMM.
        try {
          socket = openSocket(attempt, device.createInsecureRfcommSocketToServiceRecord(MY_UUID));
        } catch (IOException insecureError) {
          insecureError.addSuppressed(secureError);
          throw insecureError;
        }
      }

      ConnectedThread current = new ConnectedThread(socket, address);
      synchronized (connectionLock) {
        if (connectAttempt != attempt) return;
        connection = current;
        connectAttempt = null;
      }
      mainHandler.removeCallbacks(attempt.timeout);
      current.start();
      publishConnectionState(true);
      attempt.result.success(true);
    } catch (SecurityException ex) {
      failConnect(attempt, "no_permissions", ex.getMessage());
    } catch (Exception ex) {
      Log.d(TAG, "Could not connect to printer", ex);
      failConnect(attempt, "connect_error", ex.getMessage());
    }
  }

  private BluetoothSocket openSocket(ConnectAttempt attempt, BluetoothSocket socket) throws IOException {
    synchronized (connectionLock) {
      if (connectAttempt != attempt) {
        closeSocket(socket);
        throw new IOException("Printer connection was cancelled");
      }
      attempt.socket = socket;
    }
    try {
      socket.connect();
      return socket;
    } catch (IOException | RuntimeException ex) {
      closeSocket(socket);
      throw ex;
    }
  }

  private void failConnect(ConnectAttempt attempt, String code, String message) {
    synchronized (connectionLock) {
      if (connectAttempt != attempt) return;
      connectAttempt = null;
    }
    mainHandler.removeCallbacks(attempt.timeout);
    closeSocket(attempt.socket);
    attempt.result.error(code, message, null);
  }

  private void cancelConnect(String code) {
    ConnectAttempt attempt;
    synchronized (connectionLock) {
      attempt = connectAttempt;
    }
    if (attempt != null) failConnect(attempt, code, "Printer connection ended");
  }

  private void disconnect(Result result) {
    cancelConnect("connect_cancelled");
    closeConnection(connection);
    result.success(true);
  }

  private void closeConnection(ConnectedThread current) {
    if (current == null) return;
    synchronized (connectionLock) {
      if (connection != current) return;
      connection = null;
    }
    closeSocket(current.socket);
    publishConnectionState(false);
  }

  private void closeSocket(BluetoothSocket socket) {
    if (socket == null) return;
    try {
      socket.close();
    } catch (IOException ex) {
      Log.d(TAG, "Could not close printer socket", ex);
    }
  }

  private void publishConnectionState(boolean connected) {
    mainHandler.post(() -> {
      ConnectedThread current = connection;
      if (statusSink != null && connected == (current != null && current.isConnected())) {
        statusSink.success(connected ? 1 : 0);
      }
    });
  }

  private void write(Result result, String message) {
    writeBytes(result, message.getBytes());
  }

  private void writeBytes(Result result, byte[] message) {
    ConnectedThread current = connection;
    if (current == null) {
      result.error("not_connected", "Printer is not connected", null);
      return;
    }

    AsyncTask.execute(() -> {
      Runnable timeout = () -> closeConnection(current);
      mainHandler.postDelayed(timeout, WRITE_TIMEOUT_MS);
      try {
        current.write(message);
        result.success(true);
      } catch (IOException ex) {
        Log.w(TAG, "Could not write to printer", ex);
        result.error("write_error", ex.getMessage(), null);
      } catch (SecurityException ex) {
        closeConnection(current);
        result.error("no_permissions", ex.getMessage(), null);
      } finally {
        mainHandler.removeCallbacks(timeout);
      }
    });
  }

  private void printCustom(Result result, String message, int size, int align, String charset) {
    int[] printModes = {0x03, 0x08, 0x20, 0x10, 0x30, 0x50};
    try {
      ByteArrayOutputStream payload = new ByteArrayOutputStream();
      if (size >= 0 && size < printModes.length) {
        payload.write(new byte[] {0x1B, 0x21, (byte) printModes[size]});
      }
      if (align >= 0 && align <= 2) {
        payload.write(new byte[] {0x1B, 'a', (byte) align});
      }
      payload.write(charset == null ? message.getBytes() : message.getBytes(charset));
      payload.write(PrinterCommands.FEED_LINE);
      writeBytes(result, payload.toByteArray());
    } catch (IOException ex) {
      result.error("write_error", ex.getMessage(), null);
    }
  }

  private void printLeftRight(Result result, String msg1, String msg2, int size ,String charset,String format) {
    byte[] cc = new byte[] { 0x1B, 0x21, 0x03 }; // 0- normal size text
    // byte[] cc1 = new byte[]{0x1B,0x21,0x00}; // 0- normal size text
    byte[] bb = new byte[] { 0x1B, 0x21, 0x08 }; // 1- only bold text
    byte[] bb2 = new byte[] { 0x1B, 0x21, 0x20 }; // 2- bold with medium text
    byte[] bb3 = new byte[] { 0x1B, 0x21, 0x10 }; // 3- bold with large text
    byte[] bb4 = new byte[] { 0x1B, 0x21, 0x30 }; // 4- strong text
    ConnectedThread current = connection;
    if (current == null) {
      result.error("write_error", "not connected", null);
      return;
    }
    try {
      switch (size) {
        case 0:
          current.write(cc);
          break;
        case 1:
          current.write(bb);
          break;
        case 2:
          current.write(bb2);
          break;
        case 3:
          current.write(bb3);
          break;
        case 4:
          current.write(bb4);
          break;
      }
      current.write(PrinterCommands.ESC_ALIGN_CENTER);
      String line = String.format("%-15s %15s %n", msg1, msg2);
      if(format != null) {
        line = String.format(format, msg1, msg2);
      }
      if(charset != null) {
        current.write(line.getBytes(charset));
      } else {
        current.write(line.getBytes());
      }
      result.success(true);
    } catch (Exception ex) {
      Log.e(TAG, ex.getMessage(), ex);
      result.error("write_error", ex.getMessage(), exceptionToString(ex));
    }

  }

  private void print3Column(Result result, String msg1, String msg2, String msg3, int size ,String charset, String format) {
    byte[] cc = new byte[] { 0x1B, 0x21, 0x03 }; // 0- normal size text
    // byte[] cc1 = new byte[]{0x1B,0x21,0x00}; // 0- normal size text
    byte[] bb = new byte[] { 0x1B, 0x21, 0x08 }; // 1- only bold text
    byte[] bb2 = new byte[] { 0x1B, 0x21, 0x20 }; // 2- bold with medium text
    byte[] bb3 = new byte[] { 0x1B, 0x21, 0x10 }; // 3- bold with large text
    byte[] bb4 = new byte[] { 0x1B, 0x21, 0x30 }; // 4- strong text
    ConnectedThread current = connection;
    if (current == null) {
      result.error("write_error", "not connected", null);
      return;
    }
    try {
      switch (size) {
        case 0:
          current.write(cc);
          break;
        case 1:
          current.write(bb);
          break;
        case 2:
          current.write(bb2);
          break;
        case 3:
          current.write(bb3);
          break;
        case 4:
          current.write(bb4);
          break;
      }
      current.write(PrinterCommands.ESC_ALIGN_CENTER);
      String line = String.format("%-10s %10s %10s %n", msg1, msg2  , msg3);
      if(format != null) {
        line = String.format(format, msg1, msg2, msg3);
      }
      if(charset != null) {
        current.write(line.getBytes(charset));
      } else {
        current.write(line.getBytes());
      }
      result.success(true);
    } catch (Exception ex) {
      Log.e(TAG, ex.getMessage(), ex);
      result.error("write_error", ex.getMessage(), exceptionToString(ex));
    }

  }

  private void print4Column(Result result, String msg1, String msg2,String msg3,String msg4, int size, String charset, String format) {
    byte[] cc = new byte[] { 0x1B, 0x21, 0x03 }; // 0- normal size text
    // byte[] cc1 = new byte[]{0x1B,0x21,0x00}; // 0- normal size text
    byte[] bb = new byte[] { 0x1B, 0x21, 0x08 }; // 1- only bold text
    byte[] bb2 = new byte[] { 0x1B, 0x21, 0x20 }; // 2- bold with medium text
    byte[] bb3 = new byte[] { 0x1B, 0x21, 0x10 }; // 3- bold with large text
    byte[] bb4 = new byte[] { 0x1B, 0x21, 0x30 }; // 4- strong text
    ConnectedThread current = connection;
    if (current == null) {
      result.error("write_error", "not connected", null);
      return;
    }
    try {
      switch (size) {
        case 0:
          current.write(cc);
          break;
        case 1:
          current.write(bb);
          break;
        case 2:
          current.write(bb2);
          break;
        case 3:
          current.write(bb3);
          break;
        case 4:
          current.write(bb4);
          break;
      }
      current.write(PrinterCommands.ESC_ALIGN_CENTER);
      String line = String.format("%-8s %7s %7s %7s %n", msg1, msg2,msg3,msg4);
      if(format != null) {
        line = String.format(format, msg1, msg2,msg3,msg4);
      }
      if(charset != null) {
        current.write(line.getBytes(charset));
      } else {
        current.write(line.getBytes());
      }
      result.success(true);
    } catch (Exception ex) {
      Log.e(TAG, ex.getMessage(), ex);
      result.error("write_error", ex.getMessage(), exceptionToString(ex));
    }

  }

  private void printNewLine(Result result) {
    writeBytes(result, PrinterCommands.FEED_LINE);
  }

  private void paperCut(Result result) {
    ConnectedThread current = connection;
    if (current == null) {
      result.error("write_error", "not connected", null);
      return;
    }
    try {
      current.write(PrinterCommands.FEED_PAPER_AND_CUT);
      result.success(true);
    } catch (Exception ex) {
      Log.e(TAG, ex.getMessage(), ex);
      result.error("write_error", ex.getMessage(), exceptionToString(ex));
    }
  }

  private void drawerPin2(Result result) {
    ConnectedThread current = connection;
    if (current == null) {
      result.error("write_error", "not connected", null);
      return;
    }
    try {
      current.write(PrinterCommands.ESC_DRAWER_PIN2);
      result.success(true);
    } catch (Exception ex) {
      Log.e(TAG, ex.getMessage(), ex);
      result.error("write_error", ex.getMessage(), exceptionToString(ex));
    }
  }

  private void drawerPin5(Result result) {
    ConnectedThread current = connection;
    if (current == null) {
      result.error("write_error", "not connected", null);
      return;
    }
    try {
      current.write(PrinterCommands.ESC_DRAWER_PIN5);
      result.success(true);
    } catch (Exception ex) {
      Log.e(TAG, ex.getMessage(), ex);
      result.error("write_error", ex.getMessage(), exceptionToString(ex));
    }
  }

  private void printImage(Result result, String pathImage) {
    ConnectedThread current = connection;
    if (current == null) {
      result.error("write_error", "not connected", null);
      return;
    }
    try {
      Bitmap bmp = BitmapFactory.decodeFile(pathImage);
      if (bmp != null) {
        byte[] command = Utils.decodeBitmap(bmp);
        current.write(PrinterCommands.ESC_ALIGN_CENTER);
        current.write(command);
      } else {
        Log.e("Print Photo error", "the file isn't exists");
      }
      result.success(true);
    } catch (Exception ex) {
      Log.e(TAG, ex.getMessage(), ex);
      result.error("write_error", ex.getMessage(), exceptionToString(ex));
    }
  }

  private void printImageBytes(Result result, byte[] bytes) {
    ConnectedThread current = connection;
    if (current == null) {
      result.error("write_error", "not connected", null);
      return;
    }
    try {
      Bitmap bmp = BitmapFactory.decodeByteArray(bytes, 0, bytes.length);
      if (bmp != null) {
        byte[] command = Utils.decodeBitmap(bmp);
        current.write(PrinterCommands.ESC_ALIGN_CENTER);
        current.write(command);
      } else {
        Log.e("Print Photo error", "the file isn't exists");
      }
      result.success(true);
    } catch (Exception ex) {
      Log.e(TAG, ex.getMessage(), ex);
      result.error("write_error", ex.getMessage(), exceptionToString(ex));
    }
  }

  private void printQRcode(Result result, String textToQR, int width, int height, int align) {
    MultiFormatWriter multiFormatWriter = new MultiFormatWriter();
    ConnectedThread current = connection;
    if (current == null) {
      result.error("write_error", "not connected", null);
      return;
    }
    try {
      switch (align) {
        case 0:
          // left align
          current.write(PrinterCommands.ESC_ALIGN_LEFT);
          break;
        case 1:
          // center align
          current.write(PrinterCommands.ESC_ALIGN_CENTER);
          break;
        case 2:
          // right align
          current.write(PrinterCommands.ESC_ALIGN_RIGHT);
          break;
      }
      BitMatrix bitMatrix = multiFormatWriter.encode(textToQR, BarcodeFormat.QR_CODE, width, height);
      BarcodeEncoder barcodeEncoder = new BarcodeEncoder();
      Bitmap bmp = barcodeEncoder.createBitmap(bitMatrix);
      if (bmp != null) {
        byte[] command = Utils.decodeBitmap(bmp);
        current.write(command);
      } else {
        Log.e("Print Photo error", "the file isn't exists");
      }
      result.success(true);
    } catch (Exception ex) {
      Log.e(TAG, ex.getMessage(), ex);
      result.error("write_error", ex.getMessage(), exceptionToString(ex));
    }
  }

  private class ConnectedThread extends Thread {
    private final BluetoothSocket socket;
    private final String address;
    private final InputStream inputStream;
    private final OutputStream outputStream;

    ConnectedThread(BluetoothSocket socket, String address) throws IOException {
      this.socket = socket;
      this.address = address;
      inputStream = socket.getInputStream();
      outputStream = socket.getOutputStream();
    }

    boolean isConnected() {
      return socket.isConnected();
    }

    @Override
    public void run() {
      byte[] buffer = new byte[1024];
      try {
        int bytes;
        while ((bytes = inputStream.read(buffer)) != -1) {
          String message = new String(buffer, 0, bytes);
          mainHandler.post(() -> {
            if (connection == this && readSink != null) readSink.success(message);
          });
        }
      } catch (IOException ex) {
        if (connection == this) Log.d(TAG, "Printer socket stopped receiving", ex);
      } finally {
        closeConnection(this);
      }
    }

    synchronized void write(byte[] bytes) throws IOException {
      if (connection != this) throw new IOException("Printer connection closed");
      try {
        if (!isConnected()) throw new IOException("Printer connection closed");
        outputStream.write(bytes);
        outputStream.flush();
      } catch (IOException ex) {
        closeConnection(this);
        throw ex;
      }
    }
  }

  private final StreamHandler stateStreamHandler = new StreamHandler() {
    private boolean registered;
    private final BroadcastReceiver receiver = new BroadcastReceiver() {
      @Override
      public void onReceive(Context context, Intent intent) {
        int state = mBluetoothAdapter.getState();
        if (state == BluetoothAdapter.STATE_OFF || state == BluetoothAdapter.STATE_TURNING_OFF) {
          cancelConnect("bluetooth_off");
          closeConnection(connection);
        }
        if (statusSink != null) statusSink.success(state);
      }
    };

    @Override
    public void onListen(Object arguments, EventSink eventSink) {
      statusSink = eventSink;
      if (!registered && mBluetoothAdapter != null) {
        ContextCompat.registerReceiver(context, receiver,
            new IntentFilter(BluetoothAdapter.ACTION_STATE_CHANGED), ContextCompat.RECEIVER_EXPORTED);
        registered = true;
      }
      ConnectedThread current = connection;
      eventSink.success(current != null && current.isConnected() ? 1 : 0);
    }

    @Override
    public void onCancel(Object arguments) {
      statusSink = null;
      if (registered) {
        context.unregisterReceiver(receiver);
        registered = false;
      }
    }
  };

  private final StreamHandler readResultsHandler = new StreamHandler() {
    @Override
    public void onListen(Object o, EventSink eventSink) {
      readSink = eventSink;
    }

    @Override
    public void onCancel(Object o) {
      readSink = null;
    }
  };
}
