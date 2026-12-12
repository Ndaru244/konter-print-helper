import "package:blue_thermal_printer/blue_thermal_printer.dart";
import "package:flutter/material.dart";
import "package:provider/provider.dart";
import "package:cetak_struk/services/printer_service.dart";
import "package:cetak_struk/widgets/app_bottom_bar.dart";
import "package:cetak_struk/widgets/app_button.dart";
import "package:cetak_struk/widgets/app_empty_state.dart";
import "package:cetak_struk/widgets/app_icon_tile.dart";
import "package:cetak_struk/widgets/app_list_tile.dart";
import "package:cetak_struk/widgets/app_section_label.dart";
import "package:cetak_struk/widgets/app_snackbar.dart";
import "package:cetak_struk/widgets/app_status_banner.dart";

class PrinterSettingPage extends StatefulWidget {
  const PrinterSettingPage({super.key});

  @override
  State<PrinterSettingPage> createState() => _PrinterSettingPageState();
}

String _deviceName(String? name, {String empty = "Tidak diketahui"}) {
  final trimmed = name?.trim();
  if (trimmed == null || trimmed.isEmpty) return empty;
  return trimmed;
}

class _PrinterSettingPageState extends State<PrinterSettingPage>
    with WidgetsBindingObserver {
  @override
  void initState() {
    super.initState();
    WidgetsBinding.instance.addObserver(this);
    WidgetsBinding.instance.addPostFrameCallback((_) {
      if (!mounted) return;
      context.read<PrinterService>().init();
    });
  }

  @override
  void dispose() {
    WidgetsBinding.instance.removeObserver(this);
    super.dispose();
  }

  @override
  void didChangeAppLifecycleState(AppLifecycleState state) {
    if (state == AppLifecycleState.resumed && mounted) {
      context.read<PrinterService>().getBondedDevices();
    }
  }

  Future<void> _openSettings(Future<void> Function() open) async {
    try {
      await open();
    } catch (_) {
      if (!mounted) return;
      ScaffoldMessenger.of(context).showSnackBar(
        appSnackBar(context, "Buka pengaturan langsung dari ponsel."),
      );
    }
  }

  Widget _emptyDevices(PrinterService service) {
    if (service.isLoadingDevices) {
      return const Center(
        child: Column(
          mainAxisSize: MainAxisSize.min,
          children: [
            CircularProgressIndicator(),
            SizedBox(height: 16),
            Text("Memuat daftar perangkat…"),
          ],
        ),
      );
    }

    final (title, description, label, action) = switch (service.listIssue) {
      PrinterListIssue.bluetoothOff => (
        "Bluetooth nonaktif",
        "Aktifkan Bluetooth untuk melihat perangkat yang sudah dipasangkan.",
        "Buka Bluetooth",
        () => _openSettings(service.openBluetoothSettings),
      ),
      PrinterListIssue.permission => (
        "Izin Bluetooth diperlukan",
        "Izinkan Perangkat di sekitar untuk melihat dan menyambungkan printer.",
        "Izinkan Bluetooth",
        () => service.getBondedDevices(requestPermission: true),
      ),
      PrinterListIssue.appSettings => (
        "Izin Bluetooth belum diberikan",
        "Aktifkan izin Perangkat di sekitar di pengaturan aplikasi.",
        "Buka pengaturan aplikasi",
        () => _openSettings(service.openAppSettings),
      ),
      PrinterListIssue.unavailable => (
        "Bluetooth tidak tersedia",
        "Gunakan ponsel dengan Bluetooth Classic untuk menyambungkan printer.",
        null,
        null,
      ),
      PrinterListIssue.loadFailed => (
        "Daftar perangkat gagal dimuat",
        "Periksa Bluetooth lalu coba muat ulang.",
        "Muat ulang",
        () => service.getBondedDevices(),
      ),
      null => (
        "Belum ada perangkat",
        "Nyalakan dan pasangkan printer di pengaturan Bluetooth ponsel.",
        "Pasangkan printer",
        () => _openSettings(service.openBluetoothSettings),
      ),
    };

    return Center(
      child: SingleChildScrollView(
        padding: const EdgeInsets.all(16),
        child: Column(
          mainAxisSize: MainAxisSize.min,
          children: [
            AppEmptyState(
              icon: Icons.bluetooth_searching,
              title: title,
              description: description,
            ),
            if (label != null && action != null) ...[
              const SizedBox(height: 16),
              AppButton.secondary(
                label: label,
                onPressed: action,
                expand: false,
              ),
            ],
          ],
        ),
      ),
    );
  }

  Future<void> _testPrint(PrinterService printerService) async {
    String message;
    try {
      await printerService.testPrint();
      message = "Tes cetak terkirim ke printer.";
    } on PrintJobException catch (error) {
      message = error.message;
    }
    if (!mounted) return;
    ScaffoldMessenger.of(context).showSnackBar(appSnackBar(context, message));
  }

  Future<void> _editPrinterName(
    PrinterService service,
    BluetoothDevice device,
  ) async {
    final alias = service.printerAlias(device);
    var name = alias ?? device.name?.trim() ?? "";
    final editedName = await showDialog<String>(
      context: context,
      builder: (dialogContext) => AlertDialog(
        title: const Text("Ubah nama printer"),
        content: SingleChildScrollView(
          child: Column(
            mainAxisSize: MainAxisSize.min,
            crossAxisAlignment: CrossAxisAlignment.start,
            children: [
              Text("${_deviceName(device.name)} · ${device.address}"),
              const SizedBox(height: 16),
              TextFormField(
                initialValue: name,
                autofocus: true,
                maxLength: PrinterService.printerAliasMaxLength,
                decoration: const InputDecoration(labelText: "Nama panggilan"),
                onChanged: (value) => name = value,
                onFieldSubmitted: (_) => Navigator.pop(dialogContext, name),
              ),
            ],
          ),
        ),
        actions: [
          TextButton(
            onPressed: () => Navigator.pop(dialogContext),
            child: const Text("Batal"),
          ),
          if (alias != null)
            TextButton(
              onPressed: () => Navigator.pop(dialogContext, ""),
              child: const Text("Pakai nama asli"),
            ),
          FilledButton(
            onPressed: () => Navigator.pop(dialogContext, name),
            child: const Text("Simpan"),
          ),
        ],
      ),
    );
    if (editedName == null || !mounted) return;

    try {
      await service.setPrinterAlias(device, editedName);
    } catch (_) {
      if (!mounted) return;
      ScaffoldMessenger.of(context).showSnackBar(
        appSnackBar(context, "Nama printer gagal disimpan. Coba lagi."),
      );
    }
  }

  Widget _deviceTile(
    PrinterService service,
    BluetoothDevice device, {
    required bool busy,
  }) {
    final selected =
        service.isConnected &&
        service.selectedPrinter?.address == device.address;
    final canConnect = !selected && !busy && !device.isLowEnergyOnly;
    final connect = canConnect ? () => service.connect(device) : null;
    final canEdit = !busy && (device.address?.isNotEmpty ?? false);

    return AppListTile(
      selected: selected,
      leading: AppIconTile(
        icon: device.isPrinter ? Icons.print_outlined : Icons.bluetooth,
      ),
      title: _deviceName(
        service.printerName(device),
        empty: "Perangkat tidak diketahui",
      ),
      subtitle: device.isLowEnergyOnly
          ? "Khusus BLE. Aplikasi memerlukan Bluetooth Classic."
          : device.address,
      trailing: device.isLowEnergyOnly
          ? null
          : Row(
              mainAxisSize: MainAxisSize.min,
              children: [
                IconButton(
                  tooltip: "Ubah nama",
                  onPressed: canEdit
                      ? () => _editPrinterName(service, device)
                      : null,
                  icon: const Icon(Icons.edit_outlined),
                ),
                if (selected)
                  SizedBox(
                    width: 48,
                    child: Icon(
                      Icons.check_circle,
                      semanticLabel: "Terhubung",
                      color: Theme.of(context).colorScheme.primary,
                    ),
                  )
                else
                  IconButton(
                    tooltip: "Sambung",
                    onPressed: connect,
                    icon: const Icon(Icons.link),
                  ),
              ],
            ),
      onTap: connect,
    );
  }

  Widget _deviceList(PrinterService service, {required bool busy}) {
    final printers = <BluetoothDevice>[];
    final others = <BluetoothDevice>[];
    for (final device in service.devices) {
      if (device.isPrinter && !device.isLowEnergyOnly) {
        printers.add(device);
      } else {
        others.add(device);
      }
    }

    return ListView(
      padding: const EdgeInsets.symmetric(horizontal: 16),
      children: [
        if (printers.isEmpty)
          const Padding(
            padding: EdgeInsets.symmetric(vertical: 8),
            child: Text(
              "Belum ada printer yang dikenali. Cek Perangkat lain jika printer sudah dipasangkan.",
            ),
          )
        else ...[
          const AppSectionLabel(label: "PRINTER TERDETEKSI"),
          const SizedBox(height: 8),
          for (final device in printers)
            _deviceTile(service, device, busy: busy),
        ],
        if (others.isNotEmpty)
          ExpansionTile(
            key: const PageStorageKey<String>("perangkat-lain"),
            tilePadding: EdgeInsets.zero,
            title: Text("Perangkat lain (${others.length})"),
            children: [
              for (final device in others)
                _deviceTile(service, device, busy: busy),
            ],
          ),
      ],
    );
  }

  @override
  Widget build(BuildContext context) {
    final printerService = context.watch<PrinterService>();
    final devices = printerService.devices;
    final connected = printerService.isConnected;
    final connecting = printerService.isConnecting;
    final busy = connecting || printerService.isPrinting;

    return Scaffold(
      appBar: AppBar(title: const Text("Printer")),
      body: Column(
        children: [
          Padding(
            padding: const EdgeInsets.fromLTRB(16, 8, 16, 16),
            child: AppStatusBanner(
              inset: true,
              tone: connecting
                  ? AppStatusTone.info
                  : connected
                  ? AppStatusTone.success
                  : AppStatusTone.danger,
              icon: connected
                  ? Icons.bluetooth_connected
                  : Icons.bluetooth_disabled,
              message: connecting
                  ? printerService.isCancelling
                        ? "Membatalkan…"
                        : "Menyambungkan printer…"
                  : connected
                  ? "Printer Terhubung"
                  : "Printer Terputus",
              subtitle: connecting
                  ? _deviceName(
                      printerService.printerName(
                        printerService.connectingPrinter,
                      ),
                    )
                  : printerService.connectionError ??
                        (connected
                            ? _deviceName(
                                printerService.printerName(
                                  printerService.selectedPrinter,
                                ),
                              )
                            : null),
              trailing: connecting
                  ? AppButton.text(
                      label: "Batal",
                      onPressed: printerService.isCancelling
                          ? null
                          : printerService.cancelConnection,
                    )
                  : connected
                  ? IconButton(
                      onPressed: busy ? null : printerService.disconnect,
                      tooltip: "Putuskan",
                      icon: Icon(
                        Icons.close,
                        size: 20,
                        color: Theme.of(context).colorScheme.error,
                      ),
                    )
                  : null,
            ),
          ),
          Padding(
            padding: const EdgeInsets.fromLTRB(16, 0, 4, 8),
            child: Row(
              children: [
                const Expanded(
                  child: AppSectionLabel(label: "DAFTAR PERANGKAT"),
                ),
                IconButton(
                  onPressed: busy || printerService.isLoadingDevices
                      ? null
                      : () => printerService.getBondedDevices(),
                  icon: const Icon(Icons.refresh, size: 24),
                  tooltip: "Muat ulang perangkat",
                ),
              ],
            ),
          ),
          Expanded(
            child: devices.isEmpty
                ? _emptyDevices(printerService)
                : _deviceList(printerService, busy: busy),
          ),
        ],
      ),
      bottomNavigationBar: AppBottomBar(
        child: AppButton.secondary(
          icon: Icons.receipt_outlined,
          label: printerService.isPrinting ? "Mengirim…" : "Tes cetak",
          onPressed: connected && !busy
              ? () => _testPrint(printerService)
              : null,
        ),
      ),
    );
  }
}
