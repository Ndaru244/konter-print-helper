# Struk Konter

Struk Konter adalah aplikasi Android untuk membantu konter pulsa dan PPOB mencetak ulang bukti transaksi. Bagikan gambar bukti transfer atau pembelian token PLN ke aplikasi, periksa hasil pembacaan teks, lalu cetak struk dengan printer thermal Bluetooth.

## Preview

| Beranda | Edit struk | Pengaturan printer | Hasil cetak |
| --- | --- | --- | --- |
| <img src="assets/preview/beranda.jpg" alt="Beranda" width="200"> | <img src="assets/preview/edit-struk.jpg" alt="Edit struk" width="200"> | <img src="assets/preview/pengaturan-printer.jpg" alt="Pengaturan printer" width="200"> | <img src="assets/preview/hasil-cetak.jpg" alt="Struk yang sudah dicetak" width="200"> |

Galeri ini memakai tangkapan layar dari versi sebelumnya.

## Unduh APK

Pilih APK yang sesuai dengan ponsel Anda di [GitHub Releases](https://github.com/Ndaru244/konter-print-helper/releases/latest).

| Android | APK |
|---|---|
| Android 7–11 | Legacy |
| Android 12 ke atas | Modern |

## Yang dibutuhkan

- Perangkat Android 7.0 (API 24) atau lebih baru.
- Printer thermal dengan **Bluetooth Classic (SPP/RFCOMM)** yang mendukung **ESC/POS**.
- Gambar bukti transaksi dari aplikasi pembayaran atau galeri.

## Cara memakai Struk Konter

1. Nyalakan printer dan pasangkan dari pengaturan Bluetooth Android.
2. Buka tab **Printer** di Struk Konter. Di Android 12 ke atas, beri izin **Perangkat di sekitar** saat diminta. Jika model printer tidak muncul di **Printer terdeteksi**, buka **Perangkat lain**.
3. Pilih printer, lalu tekan **Tes cetak**. Pastikan teks tercetak di kertas.
4. Di aplikasi pembayaran atau galeri, pilih **Bagikan** pada gambar resi, lalu pilih **Struk Konter**.
5. Periksa jenis transaksi, nominal, dan rincian struk. Isi **Total bayar** sesuai jumlah yang dibayar pelanggan, termasuk biaya admin konter bila ada. Lalu cetak struk.

Untuk dua printer yang namanya sama, cocokkan alamat Bluetooth di daftar dan ketuk ikon pensil **Ubah nama** untuk memberi nama panggilan, misalnya *Kasir Depan* dan *Kasir Belakang*.

## Jalankan dari kode sumber

Siapkan [Flutter SDK](https://docs.flutter.dev/install) 3.50 atau lebih baru, JDK 17 atau lebih baru, Android SDK Platform 36, dan NDK (Side by side) `28.2.13676358`. Pasang Android SDK Platform-Tools dan Command-line Tools dari SDK Manager. [Panduan setup Android untuk Flutter](https://docs.flutter.dev/platform-integration/android/setup)

1. Pastikan Flutter bisa menemukan SDK Android. Tinjau dan terima lisensi SDK jika diminta.

   ```sh
   flutter doctor
   flutter doctor --android-licenses
   ```

2. Aktifkan **USB debugging** di ponsel, sambungkan lewat USB, dan setujui dialog debugging di ponsel.

3. Clone repositori dan jalankan aplikasi.

   ```sh
   git clone https://github.com/Ndaru244/konter-print-helper.git
   cd konter-print-helper
   flutter pub get
   flutter devices
   flutter run -d ID_PERANGKAT
   ```

   Ganti `ID_PERANGKAT` dengan ID Android yang muncul dari `flutter devices`. Flutter membuat konfigurasi SDK lokal saat build. Plugin printer sudah disertakan di repositori.

### Buat APK untuk pengujian lokal

```sh
flutter build apk --debug --target-platform android-arm,android-arm64,android-x64
```

APK default ada di `build/app/outputs/flutter-apk/app-legacy-debug.apk`. Salin ke ponsel dan buka file tersebut, atau jalankan `adb install -r build/app/outputs/flutter-apk/app-legacy-debug.apk` saat perangkat tersambung. Tambahkan `--flavor modern` ke perintah build untuk menguji varian Android 12 ke atas. Untuk menimpa instalasi yang ada, kedua APK harus memakai tanda tangan yang sama.

### Jika printer belum bisa mencetak

- **Printer tidak ada di daftar.** Pastikan printer sudah dipasangkan di pengaturan Android, lalu muat ulang perangkat di tab **Printer**. Cek juga **Perangkat lain**.
- **Sambungan gagal atau habis waktu.** Dekatkan printer, pastikan printer menyala, dan putuskan koneksi dari ponsel lain sebelum mencoba lagi.
- **Terhubung tetapi kertas tidak keluar.** Periksa kertas dan jalankan **Tes cetak**. Pastikan printer mendukung Bluetooth Classic dan ESC/POS.

Laporan masalah dapat dikirim melalui [GitHub Issues](https://github.com/Ndaru244/konter-print-helper/issues). Sertakan model printer, versi Android, dan pesan yang tampil. Gunakan contoh struk tanpa data pribadi.

## Kode sumber dan privasi

Aplikasi dibuat dengan Flutter dan menggunakan Google ML Kit untuk membaca gambar di perangkat. Koneksi printer ditangani oleh [plugin printer yang disertakan](packages/blue_thermal_printer). Gambar dan teks struk diproses di ponsel. Kebijakan privasi tersedia di menu **Pengaturan** aplikasi.

Proyek ini menggunakan [lisensi MIT](LICENSE).
