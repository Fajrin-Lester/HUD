# HudDroid V8 - tema neon + perbaikan fitur

## Perbaikan fitur
- FPS di layar Monitor tidak lagi kosong: saat HudDroid sendiri yang di depan, frame HudDroid diukur (sumber ditampilkan di Live Telemetry). Saat game di depan, overlay tetap mengukur game.
- Progress bar CPU/GPU/RAM/TEMP sebelumnya tampil sebagai lingkaran kecil (style horizontal hilang) -> kini bar horizontal bergradien.
- Tombol aksi cepat tidak lagi terpotong ("Diagno stics"); profil Thermal/Battery tidak lagi terpotong di scroll horizontal.
- "Pengaturan Lanjutan" membuka SettingsActivity (sebelumnya tidak punya jalan masuk).
- "Bersihkan Memori" baru: menghentikan proses latar belakang aplikasi pengguna (KILL_BACKGROUND_PROCESSES), tanpa root dan tanpa perintah shell.
- Live Graph: pilihan rentang 1 / 5 / 15 menit (tersimpan).
- Jaringan memakai NetworkCapabilities (activeNetworkInfo sudah deprecated); Penggunaan Daya diturunkan dari daya baterai terukur.
- Nama perangkat (marketing name) dan nama SoC ditampilkan di bar perangkat.

## Tema
- Warna, kartu glass dengan border gradien neon, gauge busur, ring baterai/storage, bottom nav melengkung, ikon baru, tema dialog/tombol/slider seragam di semua layar.
