# HudDroid V10 - UI neon, lebih ringan, fitur dirapikan

## Dihapus (tidak berguna / kontraproduktif)
- **Bersihkan Memori** (+ daftar pengecualian, izin `KILL_BACKGROUND_PROCESSES`): menghentikan proses latar
  belakang di Android hanya memberi RAM kosong sementara; aplikasi restart sendiri dan justru menambah beban
  CPU/baterai.
- **Ping / latency** (`LatencyProbe`, `latencyEnabled`): tidak punya toggle di UI mana pun, jadi hanya kode mati
  yang masih membawa jalur jaringan.
- **Izin `INTERNET`**: hanya dipakai ping. Sekarang aplikasi tidak bisa mengirim/menerima data sama sekali.
- **OverlayPreviewActivity** + layout-nya: tidak diluncurkan dari mana pun.

## Baru
- **Kartu Jaringan** di Monitor: kecepatan unduh/unggah + grafik dua garis (TrafficStats, 1 baca/detik, hanya
  saat layar Monitor terlihat).
- **Telemetry**: CPU clock tertinggi, GPU clock, daya baterai (W, dipakai/mengisi), RAM terpakai / total.
- **Device Overview**: "Penggunaan Daya" kini menampilkan watt nyata, bukan label Hemat/Normal/Tinggi.
- Sumbu grafik FPS bersih (120 / 60 / 0).

## Lebih ringan
- FPS: cache layer SurfaceFlinger, lewati jalur `--latency` yang mati di Android 14+, dump+clear timestats
  digabung dalam 1 eksekusi (4 proses dumpsys per tick menjadi 1).
- Deteksi aplikasi foreground: UsageStats inkremental, shell hanya cadangan (maks tiap 3 dtk).
- Overlay tidak digambar ulang bila tidak ada piksel yang berubah.

## UI
- Layar Monitor disamakan dengan desain referensi dan muat satu layar; ikon launcher + logo header baru.

## Perbaikan layar hitam saat dibuka
- **Penangkap error**: exception saat startup layar utama kini menampilkan stack trace yang bisa disalin
  (bukan layar hitam). Crash di mana pun membuka layar error terpisah (proses `:crash`).
- Error saat render satu sampel tidak lagi mematikan aplikasi (dicatat, Toast sekali).
- Efek glow bayangan berwarna di tepi kartu dicabut (kosmetik, perubahan berisiko terakhir di render).
