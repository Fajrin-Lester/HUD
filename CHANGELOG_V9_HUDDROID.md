# HudDroid V9 (1.5.0) - overlay gaya Apple, Bersihkan Memori diperbaiki, lebih ringan

## Overlay gaya Apple (baru)
- Style baru **Apple** di Overlay Style, terinspirasi "Apple-Style RTSS Overlays".
- 3 tema: **Dark**, **White**, **Clear** (tanpa panel, teks dengan bayangan).
- 5 layout: **Pill** (ringkas), **Ring**, **Bars** (dengan bar progres), **Percent** (donat beban + suhu), **Card** (vertikal dengan sparkline).
- Blok: CPU (beban, suhu, clock, RAM, suhu baterai), GPU (beban, suhu, clock, VRAM bila ada), FPS (+ 1% low, frame time, grafik), Baterai (tegangan; pengganti "12V cable" di PC).
- Pengaturan: tema, layout, kebulatan sudut, tampilkan grafik, tampilkan baterai, ditambah ukuran / opacity teks / opacity latar yang sudah ada.
- Lebar overlay otomatis diperkecil bila lebih lebar dari layar. Angka memakai digit tabular agar tidak bergeser.

## Bersihkan Memori (diperbaiki)
- Tidak lagi menghitung aplikasi yang sebenarnya tidak berjalan (aplikasi berstatus *stopped* dilewati).
- Dilindungi otomatis: HudDroid, aplikasi di depan, launcher, keyboard, layanan aksesibilitas, notification listener (smartwatch / kontrol media), live wallpaper, Google Play services.
- **Tahan lama tombol Bersihkan Memori** untuk memilih daftar pengecualian (tidak pernah dihentikan).
- Angka "tersedia +X MB" kini hasil ukur bersih RAM tersedia selama ~2 detik (bukan tebakan), berhenti lebih awal bila sudah stabil.
- Tap berulang saat proses berjalan diabaikan dengan aman (kunci Mutex), tombol selalu kembali normal walau terjadi error.
- Batasan Android: tanpa root hanya proses *background* yang bisa dihentikan, dan sistem boleh menjalankan ulang sebagian.

## Optimasi
- Sampling hanya mengumpulkan metrik yang benar-benar ditampilkan (`MetricWants`): tanpa GPU/FPS/baterai bila tidak dipakai, sehingga proses shell `dumpsys` dan pembacaan sysfs berkurang. Nilai terakhir dipertahankan, tidak berkedip jadi N/A.
- Sampling dijeda saat layar mati (cek tiap 2 detik).
- Overlay Apple: semua Paint/Path/RectF dibuat sekali, tanpa alokasi per frame; ukuran hanya dihitung ulang bila jumlah karakter berubah.
- Perubahan pengaturan (tema, layout) langsung tampil tanpa menunggu sampel berikutnya.
