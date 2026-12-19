# HudDroid V11 - gaya overlay Dashboard (kartu ala dashboard PC)

## Baru
- **Gaya overlay "Dashboard"** (Overlay Style -> Dashboard): kartu terpisah bergaya dashboard PC.
  - **CPU**: gauge utilisasi + gauge suhu, clock tertinggi, beban core tertinggi, daya baterai.
  - **GPU**: gauge utilisasi + gauge suhu, FPS besar + frame time, clock, memori GPU, 1% low.
  - **Network**: unduh/unggah + grafik garis (TrafficStats).
  - **Storage** (pengganti SSD): terpakai / total (StatFs) + kecepatan baca/tulis (/proc/diskstats).
  - **Sound**: volume media + bar bersegmen, nama output (speaker / Bluetooth / headset).
  - **Thermal** (pengganti Fans; HP tidak punya kipas): bar suhu CPU, GPU, baterai, skin.
  - **RAM**: gauge + terpakai / total.
- **Pengaturan**: tiap kartu bisa dimatikan, jumlah kolom (Auto/1-4), tema warna (Neon/Green/Mono),
  FPS di kartu GPU, grafik network, **Eco mode**. Ukuran, opasitas teks, opasitas latar, dan posisi
  (drag) memakai pengaturan overlay yang sudah ada.

## Dibuat ringan
- Hanya metrik dari kartu yang aktif yang dibaca (kartu mati = sensor tidak disentuh). Storage dibaca
  tiap 15 dtk, rute audio tiap 5 dtk.
- Overlay tidak digambar ulang bila tidak ada nilai yang berubah; tidak ada alokasi di `draw()`;
  tata letak kartu dihitung sekali (bukan tiap frame); tanpa bitmap/shader/blur.
- **Eco mode**: sampling minimal 2 dtk, tanpa grafik, tanpa probe FPS (`dumpsys`), tanpa baca disk I/O.
- Sensor yang tidak tersedia tampil `--`, tidak pernah angka 0 palsu.

## Teknis
- `OsdStyle.DASHBOARD`, `DashTheme`, field `dash*` di `OverlayConfig`.
- `DashboardFormatter` (model terformat), `DashboardRenderer` (canvas), `StorageMonitor`, `AudioMonitor`.
- `MetricsSnapshot`/`MetricWants`: storage, disk I/O, audio. Gaya lain tidak membaca ketiganya.
- Tes baru: `DashboardFormatterTest`.
- versi 1.6.0 (versionCode 9).

## 1.6.1 - tampilan disamakan dengan referensi
- Kartu lebih lebar, huruf lebih besar dan tebal; ikon di judul tiap kartu.
- Label melengkung "UTILIZATION" / "TEMPERATURE" di atas gauge; gauge suhu bergradasi hijau-kuning-oranye-merah.
- Blok statistik (label kecil di atas nilai tebal) di sisi kanan gauge, termasuk clock/FPS besar.
- Bar Thermal dan Sound bergradasi seperti bar Fans di referensi; grafik Network lebih tinggi dengan isi transparan.
- Tetap ringan: shader dibuat sekali saat measure, tidak ada alokasi saat menggambar.
