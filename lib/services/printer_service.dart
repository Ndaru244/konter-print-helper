import 'dart:async';

import 'package:flutter/foundation.dart' show ChangeNotifier, debugPrint;
import 'package:flutter/services.dart';
import 'package:blue_thermal_printer/blue_thermal_printer.dart';
import 'package:cetak_struk/services/receipt_print.dart';
import 'package:shared_preferences/shared_preferences.dart';

class PrintJobException implements Exception {
  PrintJobException({
    required this.sentLines,
    required this.totalLines,
    required this.cause,
  });

  final int sentLines;
  final int totalLines;
  final Object cause;

  String get message {
    if (sentLines <= 0) return "Gagal mencetak: $cause";
    if (sentLines >= totalLines) {
      return "Baris struk sudah dikirim, tetapi pengiriman akhir gagal. $cause";
    }
    return "Gagal mencetak mulai baris ${sentLines + 1} dari $totalLines. "
        "Periksa hasil cetak sebelum mencoba lagi. ($cause)";
  }

  @override
  String toString() => message;
}

enum PrinterListIssue {
  bluetoothOff,
  permission,
  appSettings,
  unavailable,
  loadFailed,
}

class PrinterService with ChangeNotifier {
  static const printerAliasMaxLength = 32;

  final BlueThermalPrinter bluetooth = BlueThermalPrinter.instance;

  bool _isConnected = false;
  bool _isCancelling = false;
  bool _isPrinting = false;
  bool _disposed = false;
  String? _connectionError;
  PrinterListIssue? _listIssue;
  BluetoothDevice? _connectingPrinter;
  BluetoothDevice? _selectedPrinter;
  List<BluetoothDevice> _devices = [];
  Future<void>? _initFuture;
  Future<void>? _devicesFuture;
  SharedPreferences? _printerPreferences;
  StreamSubscription<int?>? _connectionSubscription;

  bool get isConnected => _isConnected;
  bool get isConnecting => _connectingPrinter != null || _isCancelling;
  bool get isCancelling => _isCancelling;
  bool get isLoadingDevices => _devicesFuture != null;
  bool get isPrinting => _isPrinting;
  PrinterListIssue? get listIssue => _listIssue;
  BluetoothDevice? get connectingPrinter => _connectingPrinter;
  String? get connectionError => _connectionError;
  BluetoothDevice? get selectedPrinter => _selectedPrinter;
  List<BluetoothDevice> get devices => _devices;

  String? printerAlias(BluetoothDevice? device) {
    final address = device?.address;
    if (address == null || address.isEmpty) return null;
    return _printerPreferences?.getString(_aliasKey(address));
  }

  String? printerName(BluetoothDevice? device) =>
      printerAlias(device) ?? device?.name?.trim();

  Future<void> setPrinterAlias(BluetoothDevice device, String name) async {
    final address = device.address;
    if (address == null || address.isEmpty) {
      throw ArgumentError("Alamat Bluetooth tidak tersedia.");
    }
    final alias = name.trim();
    final prefs = _printerPreferences ??= await SharedPreferences.getInstance();
    final key = _aliasKey(address);
    final saved = alias.isEmpty || alias == device.name?.trim()
        ? await prefs.remove(key)
        : await prefs.setString(key, alias);
    if (!saved) throw StateError("Nama printer gagal disimpan.");
    _notify();
  }

  String _aliasKey(String address) => 'printer_alias_${address.toUpperCase()}';

  bool isDummyMode = false; //Aktifkan untuk debug mode

  @override
  void dispose() {
    _disposed = true;
    unawaited(_connectionSubscription?.cancel());
    super.dispose();
  }

  void _notify() {
    if (!_disposed) notifyListeners();
  }

  /// Single-flight. Panggilan dari berapa layar pun berbagi satu scan bonded
  /// dan satu percobaan sambung ulang. Gagal → future direset agar bisa diulang.
  Future<void> init() {
    final existing = _initFuture;
    if (existing != null) return existing;
    final gate = Completer<void>();
    _initFuture = gate.future;
    unawaited(_finishInit(gate));
    return gate.future;
  }

  Future<void> _finishInit(Completer<void> gate) async {
    try {
      await _runInit();
      gate.complete();
    } catch (error, stack) {
      if (identical(_initFuture, gate.future)) _initFuture = null;
      gate.completeError(error, stack);
    }
  }

  Future<void> _runInit() async {
    if (isDummyMode) {
      _isConnected = true;
      _selectedPrinter = BluetoothDevice(
        "Dummy Printer 80mm",
        "00:00:00:00:00:00",
      );
      _notify();
      return;
    }

    _connectionSubscription ??= bluetooth.onStateChanged().listen((state) {
      if (state == BlueThermalPrinter.STATE_OFF ||
          state == BlueThermalPrinter.STATE_TURNING_OFF ||
          state == BlueThermalPrinter.STATE_ON) {
        unawaited(getBondedDevices());
      }
      unawaited(checkConnection());
    }, onError: (Object error) => debugPrint("Status Bluetooth: $error"));
    await getBondedDevices();
    final prefs = await SharedPreferences.getInstance();
    final address = prefs.getString("saved_printer");
    if (address == null || _selectedPrinter != null || _disposed) return;
    for (final device in _devices) {
      if (device.address != address) continue;
      await connect(device);
      break;
    }
  }

  Future<void> getBondedDevices({bool requestPermission = false}) {
    final existing = _devicesFuture;
    if (existing != null) return existing;
    final future = _loadBondedDevices(requestPermission).whenComplete(() {
      _devicesFuture = null;
      _notify();
    });
    _devicesFuture = future;
    _notify();
    return future;
  }

  Future<void> _loadBondedDevices(bool requestPermission) async {
    try {
      _printerPreferences ??= await SharedPreferences.getInstance().timeout(
        const Duration(seconds: 3),
      );
    } catch (e) {
      debugPrint("Gagal memuat nama printer: $e");
    }
    if (isDummyMode) {
      _devices = [
        BluetoothDevice(
          "Dummy Epson TM-T82",
          "00:11:22:33:44:55",
          isPrinter: true,
        ),
        BluetoothDevice(
          "Dummy Panda Printer",
          "AA:BB:CC:DD:EE:FF",
          isPrinter: true,
        ),
        BluetoothDevice("Generic BlueTooth", "12:34:56:78:90:12"),
      ];
      return;
    }

    try {
      _devices = await bluetooth
          .getBondedDevices(requestPermission: requestPermission)
          .timeout(Duration(seconds: requestPermission ? 60 : 5));
      _listIssue = null;
    } catch (e) {
      debugPrint("Error getBondedDevices: $e");
      final code = e is PlatformException ? e.code : null;
      _devices = [];
      _listIssue = switch (code) {
        'bluetooth_off' => PrinterListIssue.bluetoothOff,
        'permission_settings' => PrinterListIssue.appSettings,
        'no_permissions' || 'permission_pending' =>
          _listIssue == PrinterListIssue.appSettings
              ? PrinterListIssue.appSettings
              : PrinterListIssue.permission,
        'bluetooth_unavailable' => PrinterListIssue.unavailable,
        _ => PrinterListIssue.loadFailed,
      };
    }
  }

  Future<void> connect(BluetoothDevice device) async {
    if (isConnecting || _isPrinting || _disposed) return;
    if (isDummyMode) {
      _selectedPrinter = device;
      _isConnected = true;
      _notify();
      return;
    }

    _connectingPrinter = device;
    _connectionError = null;
    _notify();
    try {
      await bluetooth.connect(device).timeout(const Duration(seconds: 15));
      if (_isCancelling || _disposed) return;
      _selectedPrinter = device;
      await checkConnection();
      if (!_isConnected) {
        _connectionError = "Sambungan printer terputus. Coba sambungkan lagi.";
      } else {
        unawaited(_rememberPrinter(device));
      }
    } catch (e) {
      if (_isCancelling || _disposed) return;
      debugPrint("Gagal connect: $e");
      if (e is TimeoutException) {
        try {
          await bluetooth.disconnect().timeout(const Duration(seconds: 3));
        } catch (error) {
          debugPrint("Gagal menutup percobaan sambungan: $error");
        }
      }
      await checkConnection();
      if (_isCancelling || _disposed) return;
      final code = switch (e) {
        PlatformException(:final code) => code,
        TimeoutException() => 'connect_timeout',
        _ => null,
      };
      _connectionError = switch (code) {
        'bluetooth_off' => "Aktifkan Bluetooth untuk menyambungkan printer.",
        'not_paired' => "Pasangkan kembali printer di pengaturan Bluetooth.",
        'unsupported_device' =>
          "Pilih printer yang mendukung Bluetooth Classic.",
        'connect_timeout' =>
          "Printer tidak merespons. Pastikan menyala, dekat, dan coba lagi.",
        'no_permissions' =>
          "Izinkan Perangkat di sekitar untuk menyambungkan printer.",
        _ => "Tidak bisa menyambung. Periksa printer dan coba lagi.",
      };
      if (code == 'bluetooth_off' ||
          code == 'not_paired' ||
          code == 'no_permissions') {
        unawaited(getBondedDevices());
      }
    } finally {
      _connectingPrinter = null;
      _notify();
    }
  }

  Future<void> cancelConnection() async {
    if (!isConnecting || _isCancelling) return;
    _isCancelling = true;
    _connectionError = null;
    _notify();
    try {
      await bluetooth.disconnect().timeout(const Duration(seconds: 3));
      _selectedPrinter = null;
      _isConnected = false;
    } catch (e) {
      debugPrint("Gagal membatalkan sambungan: $e");
      _connectionError = "Sambungan belum bisa dibatalkan. Coba lagi.";
    } finally {
      _isCancelling = false;
      _notify();
    }
  }

  Future<void> disconnect() async {
    if (isConnecting || _isPrinting) return;
    _selectedPrinter = null;
    _isConnected = false;
    _connectionError = null;
    try {
      if (!isDummyMode) await bluetooth.disconnect();
    } catch (e) {
      debugPrint("Error disconnect: $e");
    }
    _notify();
  }

  Future<void> _rememberPrinter(BluetoothDevice device) async {
    try {
      await savePrinter(device);
    } catch (e) {
      debugPrint("Gagal menyimpan printer: $e");
    }
  }

  Future<void> openBluetoothSettings() async {
    await bluetooth.openSettings;
  }

  Future<void> openAppSettings() => bluetooth.openAppSettings();

  Future<void> savePrinter(BluetoothDevice device) async {
    final prefs = await SharedPreferences.getInstance();
    await prefs.setString("saved_printer", device.address!);
  }

  Future<void> checkConnection() async {
    final device = _selectedPrinter;
    var connected = isDummyMode;
    if (!isDummyMode && device != null) {
      try {
        connected =
            await bluetooth
                .isDeviceConnected(device)
                .timeout(const Duration(seconds: 3)) ==
            true;
      } catch (e) {
        debugPrint("Error checkConnection: $e");
      }
    }
    if (_disposed || !identical(device, _selectedPrinter)) return;
    if (connected != _isConnected) {
      _isConnected = connected;
      _notify();
    }
  }

  /// Cetak job struk. Baris berurutan dengan size/align sama digabung.
  /// Tiap panggilan plugin di-await. Gagal di tengah melempar [PrintJobException]
  /// dengan jumlah baris yang sudah terkirim (printer thermal tidak bisa rollback).
  Future<void> printLines(List<ReceiptPrintLine> lines) async {
    if (isDummyMode) {
      debugPrint(">>> DUMMY STRUK <<<");
      for (final line in lines) {
        debugPrint(line.text);
      }
      return;
    }

    if (isConnecting || _isPrinting) {
      throw PrintJobException(
        sentLines: 0,
        totalLines: lines.length,
        cause: "Tunggu proses printer yang sedang berjalan.",
      );
    }

    _isPrinting = true;
    _notify();
    var sent = 0;
    try {
      await checkConnection();
      if (!_isConnected) {
        throw StateError("Printer belum terhubung");
      }
      // ESC @ resets the printer mode and LF keeps the receipt's top spacing.
      await bluetooth.writeBytes(Uint8List.fromList([0x1B, 0x40, 0x0A]));
      for (final batch in batchPrintLines(lines)) {
        await bluetooth.printCustom(batch.text, batch.size, batch.align);
        sent += batch.sourceLines;
      }
      await bluetooth.printNewLine();
      await bluetooth.printNewLine();
    } catch (e) {
      debugPrint("Gagal kirim ke printer: $e");
      await checkConnection();
      throw PrintJobException(
        sentLines: sent,
        totalLines: lines.length,
        cause: _isPermissionError(e)
            ? "Izinkan Perangkat di sekitar untuk menggunakan printer."
            : !_isConnected
            ? "Sambungan printer terputus. Sambungkan kembali printer."
            : "Periksa printer dan coba lagi.",
      );
    } finally {
      _isPrinting = false;
      _notify();
    }
  }

  Future<void> testPrint() async {
    if (isDummyMode) {
      debugPrint(">>> DUMMY TEST PRINT BERHASIL <<<");
      return;
    }

    await printLines(const [
      ReceiptPrintLine("Tes cetak berhasil", 2, 1),
      ReceiptPrintLine("Printer siap digunakan", 1, 1),
      ReceiptPrintLine("--------------------------------", 1, 1),
    ]);
  }

  bool _isPermissionError(Object error) =>
      error is PlatformException && error.code == 'no_permissions';
}
