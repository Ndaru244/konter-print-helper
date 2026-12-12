import 'dart:async';

import 'package:blue_thermal_printer/blue_thermal_printer.dart';
import 'package:cetak_struk/services/printer_service.dart';
import 'package:flutter/services.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:shared_preferences/shared_preferences.dart';

void main() {
  TestWidgetsFlutterBinding.ensureInitialized();
  const channel = MethodChannel('blue_thermal_printer/methods');
  final messenger =
      TestDefaultBinaryMessengerBinding.instance.defaultBinaryMessenger;
  final device = BluetoothDevice('Printer', '00:11:22:33:44:55');
  late PrinterService service;

  setUp(() {
    SharedPreferences.setMockInitialValues({});
    service = PrinterService();
  });

  tearDown(() {
    service.dispose();
    messenger.setMockMethodCallHandler(channel, null);
  });

  test('Bluetooth off clears the device list and allows refresh', () async {
    var bluetoothOn = false;
    messenger.setMockMethodCallHandler(channel, (call) async {
      expect(call.method, 'getBondedDevices');
      expect(call.arguments['requestPermission'], false);
      if (!bluetoothOn) throw PlatformException(code: 'bluetooth_off');
      return [device.toMap()];
    });

    await service.getBondedDevices();
    expect(service.listIssue, PrinterListIssue.bluetoothOff);
    expect(service.devices, isEmpty);
    expect(service.isLoadingDevices, isFalse);

    bluetoothOn = true;
    await service.getBondedDevices();
    expect(service.listIssue, isNull);
    expect(service.devices, [device]);
  });

  test('a denied permission offers app settings after a request', () async {
    messenger.setMockMethodCallHandler(channel, (call) async {
      throw PlatformException(
        code: call.arguments['requestPermission'] == true
            ? 'permission_settings'
            : 'no_permissions',
      );
    });

    await service.getBondedDevices();
    expect(service.listIssue, PrinterListIssue.permission);
    await service.getBondedDevices(requestPermission: true);
    await service.getBondedDevices();
    expect(service.listIssue, PrinterListIssue.appSettings);
  });

  test('a timed-out connection leaves the printer ready to retry', () async {
    var responds = false;
    messenger.setMockMethodCallHandler(channel, (call) async {
      if (call.method == 'connect' && !responds) {
        throw PlatformException(code: 'connect_timeout');
      }
      return true;
    });

    await service.connect(device);
    expect(service.isConnecting, isFalse);
    expect(service.isConnected, isFalse);
    expect(service.connectionError, contains('tidak merespons'));

    responds = true;
    await service.connect(device);
    expect(service.isConnected, isTrue);
    expect(service.connectionError, isNull);
  });

  test(
    'cancel closes the connection attempt without showing an error',
    () async {
      final nativeConnect = Completer<bool>();
      messenger.setMockMethodCallHandler(channel, (call) async {
        if (call.method == 'connect') return nativeConnect.future;
        expect(call.method, 'disconnect');
        nativeConnect.completeError(
          PlatformException(code: 'connect_cancelled'),
        );
        return true;
      });

      final connecting = service.connect(device);
      expect(service.isConnecting, isTrue);
      expect(service.connectingPrinter, device);
      await service.cancelConnection();
      await connecting;
      expect(service.isConnecting, isFalse);
      expect(service.isConnected, isFalse);
      expect(service.connectionError, isNull);
    },
  );
}
