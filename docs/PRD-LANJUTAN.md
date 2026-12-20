# EnWave · PRD lanjutan v4.7.1–v5.1

**Tujuan produk** — Pengguna dapat langsung mendengarkan musik, mengatur arah rekomendasi, berpindah perangkat dan melanjutkan sesi tanpa kehilangan pilihan mereka. Tema hitam monokrom adalah keputusan desain pemilik produk. Pertahankan keputusan ini walaupun PRD lama menyebut biru dan ungu.

**Cara kerja** — Satu dokumen, dua sesi Antigravity. Sesi 1 mengerjakan A1–A6. Sesi 2 membaca hasil sesi 1 lalu mengerjakan B1–B6. Gunakan bagian verifikasi dan catatan kemajuan yang sama. Nomor versi di sini adalah urutan perencanaan, bukan instruksi mengubah versi rilis.

## Kontrak untuk kedua sesi

- Mulai di folder yang memuat dokumen ini, `Cargo.toml`, `package.json` dan `PRD.md`. Baca instruksi repositori yang berlaku. Periksa `git status --short` dan `git diff --stat`, termasuk berkas baru yang belum masuk Git. Ada pekerjaan pengguna yang belum di-commit. Jangan reset, checkout ulang, membersihkan direktori, menimpa perubahan atau mengulang implementasi PRD lama.
- Implementasikan dan uji tiap ID secara berurutan dalam cakupan sesi. Sebelum mengedit, petakan kebutuhan ke file, fungsi, pemanggil dan tes aktual. Jika sudah terpenuhi, tunjukkan buktinya dan tandai terverifikasi. Jika sebagian, lengkapi kekurangannya. Jangan membuat mesin, tabel atau kontrol kedua untuk kemampuan yang sama.
- Untuk bug, tambahkan uji yang gagal sebelum perbaikan bila memungkinkan. Gunakan data sintetis tetap, jam dan pengacak yang dapat dikendalikan. Jangan menjadikan hasil katalog daring tertentu sebagai syarat tes otomatis.
- Pertahankan ID lagu, ID entri antrean, favorit, playlist, unduhan, blokir, riwayat, offset lirik dan pengaturan. Periksa versi skema aktual sebelum migrasi. Gunakan migrasi inkremental dan uji salinan database sementara. Jangan memakai database pengguna untuk tes.
- Jaga kompatibilitas pesan lama. Field baru opsional dengan nilai default yang mempertahankan perilaku lama. Jangan mengirim riwayat pribadi ke penyedia baru atau menambahkan telemetri eksternal. Hindari layanan baru, API berbayar dan dependensi besar tanpa kebutuhan terukur.
- Jika API, data, perangkat atau dukungan audio tidak tersedia, selesaikan jalur yang bisa diuji, sediakan perilaku cadangan yang jujur dan catat bagian yang belum terbukti. Jangan membuat keluaran palsu, metrik rekaan atau tombol yang tak bekerja. Lanjutkan tugas independen.
- Batasi perubahan pada produk ini. Jangan commit, push, publish, menandatangani rilis atau memasang aplikasi ke perangkat pribadi tanpa permintaan pengguna.

## Acuan awal yang wajib dicek ulang

Basis Git saat penyusunan adalah `d2c9df2` dengan perubahan lokal yang substansial. Isi direktori kerja lebih baru dari commit. PRD lama memuat riwayat pekerjaan. Dokumen ini memandu perubahan lanjutan.

Path Android berikut relatif terhadap `apps/enwave-android/app/src/main/java/com/enwave/music/`.

| Area | Titik masuk yang sudah ditemukan |
| --- | --- |
| Antrean dan sesi | `player/QueueEngine.kt`, `player/ListeningSessionTracker.kt`, `player/PlaybackRepository.kt`, `player/EnwavePlaybackService.kt` |
| Profil dan katalog | `data/EnwaveDatabase.kt` versi 4 saat diperiksa, `listening_sessions`, `data/RecommendationEngine.kt`, `data/MetadataSanitizer.kt`, `data/MusicApiRepository.kt`, `model/Models.kt` |
| Android UI | `ui/EnwaveViewModel.kt`, `ui/EnwaveApp.kt`, `ui/screens/`, `ui/components/CommonComponents.kt`, `ui/theme/Theme.kt` |
| Sinkronisasi | `data/DesktopSyncClient.kt`, `data/WearSyncBridge.kt`, modul `apps/enwave-android/wear` |
| Desktop dari root | `apps/ui/src/main.ts`, `styles.css`, `audio/playerEngine.ts`, `services/syncClient.ts`, `utils/syncLogic.ts` di bawah `apps/ui/src/` |
| Rust dari root | `crates/enwave-core/src/` untuk rekomendasi, pencarian dan penyimpanan. `crates/enwave-sync/src/` untuk server dan sinkronisasi |

Sudah ada antrean manual dan otomatis, pelacakan waktu aktif, konteks sesi, blokir lagu, tiga mode rekomendasi, onboarding, cache, preferensi crossfade dan normalisasi. Periksa efek aktual setiap fitur dari UI sampai pemutar. Sakelar aktif dan nama fungsi saja belum membuktikan perilakunya.

## Sesi 1 · Pengalaman utama dan personalisasi

Lingkup usulan v4.7.1–v4.9. Android dan desktop menjadi target utama. Jaga kompatibilitas jam. Serahkan pengolahan sinyal audio, tampilan pemutar lanjutan, Recall dan sinkronisasi lanjutan ke sesi 2.

### A1 · Beranda hitam yang mengutamakan musik

- Pertahankan hitam `#000000`, permukaan sekitar `#101010`, hover `#1A1A1A`, teks utama `#FAFAFA`, sekunder `#A1A1A1`, aksi utama putih dengan teks hitam. Artwork mempertahankan warna asli. Kesalahan dan peringatan boleh memakai warna fungsional disertai teks atau ikon.
- Hilangkan glow, gradient dekoratif, ikon sparkle, kartu bertumpuk, border pada setiap album, label mutu berulang dan penghitung kosong yang tidak membantu. Gunakan jarak dan bobot huruf. Radius 6–12 px atau dp untuk permukaan biasa. Pertahankan lingkaran pada tombol putar dan foto artis. Gunakan font yang tersedia. Coba Inter atau Geist hanya bila keterbacaan membaik dan aplikasi tetap bekerja offline.
- Sediakan satu aksi musik utama di atas. Saat ada sesi tersimpan tampilkan sampul, judul, progres dan “Lanjutkan”. Jika tidak ada, tampilkan “Mulai Wave” dengan konteks musik konkret. Hilangkan teks promosi. Saat daftar kosong dan offline arahkan ke unduhan jika tersedia.
- Urutan konten setelah aksi utama adalah Baru diputar, Dibuat untuk kamu, Karena kamu mendengarkan [artis], Temukan artis baru, lalu Trending. Hilangkan judul “Lanjutkan Mendengar” ganda. Jika sebuah bagian kosong, sembunyikan. Hindari mengulang karya yang sama di beberapa bagian personal. Gunakan identitas artis utuh. Artis yang dipilih dalam onboarding saja memakai label “Pilihanmu”, tanpa klaim pernah diputar.
- Tampilan awal pengguna baru harus memperlihatkan musik siap pilih. Jadikan onboarding ringkas, dapat dilewati dan dapat dibuka kembali. Tombol Simpan ketika nonaktif terlihat berbeda. Panel antrean desktop kosong dilipat pada pemakaian pertama, kemudian hormati pilihan pengguna. Pertahankan satu kolom pencarian dan slider volume yang terlihat utuh.

**Penerimaan** — Periksa pengguna baru, pengguna lama, pustaka kosong, offline dan judul panjang. Pada 1280×720 dan Android 360 dp, sampul pertama terlihat tanpa menggulir ketika konten tersedia. Uji keterbacaan teks biasa dengan rasio kontras minimal 4,5 banding 1, fokus keyboard, TalkBack dan target sentuh 48 dp. Simpan bukti visual bila tersedia.

### A2 · Pulihkan sesi secara akurat

- Simpan identitas lagu, posisi media, durasi, asal dan urutan entri, mode, status repeat serta waktu pembaruan secara lokal. Simpan saat pause, seek selesai, perubahan antrean dan secara berkala ketika bermain. Batasi penulisan berkala maksimal sekali per 10 detik. Hindari menyimpan URL sementara sebagai satu-satunya identitas.
- Setelah proses dimulai ulang, pulihkan dalam keadaan jeda. Mulai hanya setelah tindakan pengguna. Pada radio live buka siaran saat ini. Jika file hilang, coba sumber setara. Jika gagal, jelaskan dan pertahankan antrean manual. Sesi selesai tidak boleh melanjutkan dari milidetik terakhir.
- Gunakan posisi media untuk melanjutkan lagu dan waktu dengar aktif untuk profil. Hindari sesi atau riwayat ganda ketika memulihkan.

**Penerimaan** — Jeda pada 01:23, tutup proses dan buka kembali. Posisi setelah pengguna menekan Lanjutkan meleset maksimal dua detik untuk media yang dapat dicari. Saat proses mati mendadak, toleransi sesuai interval simpan. Dua entri manual untuk lagu yang sama tetap berbeda. Tidak ada audio spontan saat aplikasi dibuka.

### A3 · Smart Shuffle

- Pertahankan acak biasa dan tambahkan pilihan Smart. Acak hanya entri koleksi mendatang. Jangan ubah lagu aktif, histori, pilihan manual, atau masukkan rekomendasi baru ke dalam koleksi.
- Smart menghindari artis berurutan bila ada alternatif dan menyebar karya yang sama. Untuk koleksi satu artis, tetap putar semua entri. Ketika shuffle dimatikan, pulihkan urutan asli entri yang masih menunggu tanpa menghidupkan kembali lagu yang dihapus.
- Siapkan kontrak opsional untuk tempo dan energi beserta sumber datanya. Mode Flow baru diaktifkan di B3 saat datanya cukup.

**Penerimaan** — Gunakan pengacak deterministik. Uji 0, 1, 2 dan 100 entri, album satu artis, duplikat manual, sisipan ketika shuffle aktif serta repeat. Himpunan ID entri koleksi tetap sama sebelum dan sesudah pengacakan.

### A4 · Wave, Radio Lagu dan Radio Artis

| Titik masuk | Perilaku |
| --- | --- |
| Mulai Wave di beranda | Mulai sesi personal dengan konteks terbaru, favorit atau pilihan onboarding. Jika profil kosong gunakan koleksi siap putar yang bervariasi. |
| Radio Lagu di menu lagu | Gunakan rekaman pilihan sebagai acuan. Jika sedang diputar, lanjutkan tanpa mengulang dari awal. |
| Radio Artis di menu artis atau lagu | Gunakan artis utama dan artis terkait. Variasikan artis saat kandidat cukup. |
| Favorit lama di beranda | Ambil lagu disukai yang terakhir diputar setidaknya 30 hari lalu. Pisahkan lagu tanpa bukti waktu terakhir diputar. Sembunyikan bagian kosong. |

Gunakan satu alur pemilihan kandidat dan pemuatan antrean. Bedakan sesi rekomendasi ini dari stasiun radio live. Pertahankan pilihan manual. Saat memulai radio dari koleksi, jelaskan jika sisa koleksi akan diganti dan sediakan urungkan. Jika putar otomatis sebelumnya mati, tindakan Mulai Wave mengaktifkan kelanjutan untuk sesi tersebut tanpa mengganti preferensi global.

Isi otomatis secara bertahap ketika tersisa maksimal dua lagu. Batalkan hasil lama saat berganti sesi, mode atau perangkat. Hindari permintaan tanpa batas jika kandidat habis. Saat offline gunakan koleksi lokal yang dapat dimainkan. Hentikan dengan pesan wajar bila tidak ada kandidat.

**Penerimaan** — Simulasikan 30 perpindahan dengan katalog tetap. Tidak ada duplikasi entri akibat permintaan bersamaan, lompatan ke sesi lama atau pilihan manual yang hilang. Uji Wave → Radio Lagu → Radio Artis saat respons pertama terlambat.

### A5 · Konteks sesi, eksplorasi adaptif dan umpan balik

- Gunakan 5–10 lagu layak terakhir dalam sesi. Awali dengan batas sesi 30 menit tanpa aktivitas. Beri bobot lebih besar pada pilihan eksplisit dan lagu yang benar-benar didengar. Uji pendengar yang biasanya mendengar EDM lalu memilih Hindia, Kunto Aji dan Nadin Amizah. Konteks terbaru harus memengaruhi urutan tanpa menghapus profil lama.
- Gunakan mode yang ada, Senada, Seimbang dan Eksplorasi. Sasaran awal masing-masing sekitar 1, 2 dan 4 artis baru per 10 lagu saat data memadai. Jangan menambah mode sinonim. Adaptasi maksimal satu slot tiap evaluasi setelah 10 lagu otomatis yang valid. Kurangi eksplorasi setelah penolakan berulang terhadap artis baru dan naikkan jika lagu baru sering dituntaskan atau disukai. Dokumentasikan ambang dalam satu konfigurasi yang diuji. Hormati pilihan mode.
- Pertahankan batas maksimal dua lagu per artis dalam 10 dan satu karya dalam 20 lagu otomatis bila memungkinkan. Jendela melintasi beberapa kelompok hasil. Jika katalog kecil, longgarkan variasi artis sebelum pengulangan karya. Jangan longgarkan blokir eksplisit. Jangan masukkan preview, stream gagal yang masih dalam masa tunggu atau radio live.
- Bedakan Ganti lagu, Kurangi lagu seperti ini, Kurangi artis ini, dan Jangan putar lagi. Ganti hanya memengaruhi antrean saat ini. Kurangi memberi penalti lunak yang memudar. Gunakan blokir karya yang ada untuk pengecualian eksplisit dan sediakan pembatalan. Pilihan putar manual tetap dapat dilakukan. Jangan menganggap gangguan jaringan sebagai skip.
- Tampilkan alasan singkat berdasarkan sinyal yang benar-benar dipakai. Jangan menyebut genre, tempo atau kedekatan artis jika tidak ada bukti.

**Penerimaan** — Tambahkan fixture bersama Kotlin dan Rust untuk profil kosong, pergantian suasana, pengulangan lintas kelompok, katalog minim, artis dengan nama mirip, respons positif dan negatif, serta pembatalan blokir. Uji urutan relatif dan batas perilaku tanpa mengharuskan dua platform memperoleh katalog daring identik.

### A6 · Serah terima

Jalankan verifikasi, perbarui tabel kemajuan dan isi catatan serah terima di akhir dokumen. Cantumkan kontrak penyimpanan, sumber data sesi, API untuk antrean dan radio, lokasi fixture, dukungan tempo/energi yang benar-benar tersedia dan utang pengujian. Jangan menandai sesi 2 selesai.

## Sesi 2 · Pemutar, audio, Recall dan perangkat

Lingkup usulan v5.0–v5.1. Baca serah terima A6. Verifikasi kontrak dari kode aktual. Bila satu prasyarat A belum ada, selesaikan hanya dependensi minimum yang dibutuhkan atau catat hambatan spesifik sambil mengerjakan bagian independen.

### B1 · Now Playing dan interaksi

| Mode | Isi dan perilaku |
| --- | --- |
| Classic | Sampul dominan, judul, artis, seek, kontrol utama, akses antrean, lirik dan audio. |
| Lyrics | Lirik memenuhi area utama. Sorot baris aktif dengan kecerahan. Pertahankan karaoke per kata, offset dan seek. Saat pengguna menggulir manual, sediakan kembali ke baris aktif. |
| Focus | Latar hitam, artwork, judul dan kontrol ringkas. Tombol keluar mudah ditemukan. |

Pertahankan mode pilihan terakhir. Pergantian mode tidak memulai ulang audio atau menghapus antrean. Sediakan jalur untuk lirik kosong, belum tersedia, tidak sinkron dan radio live. Gunakan transisi halus sekitar 120–220 ms dan hormati pengurangan gerak. Hindari animasi dekoratif terus-menerus.

Pada Android, usap horizontal di artwork untuk sebelumnya/berikutnya, usap turun untuk menutup pemutar, ketuk ganda untuk menyukai, tahan untuk opsi, usap baris untuk menambah antrean dengan urungkan. Batasi gesture agar tidak merebut seek, gulir lirik atau navigasi sistem. Gunakan getaran singkat bila didukung dan diizinkan pengaturan perangkat. Semua aksi memiliki tombol atau menu alternatif. Pertahankan pintasan keyboard desktop.

**Penerimaan** — Beralih mode 10 kali saat lagu berjalan tanpa reset posisi, duplikasi audio atau kehilangan antrean. Uji 320/360/412 dp, font besar, judul panjang, TalkBack, desktop 1280×720 dan 1366×768.

### B2 · Audio yang dapat dibuktikan

1. Telusuri jalur pemutar yang benar-benar aktif di setiap platform. Periksa kode fade yang sudah ada. Label crossfade mensyaratkan dua sumber yang saling tumpang tindih. Jika hanya ada perubahan gain pada satu sumber, beri label fade yang sesuai sampai dukungan penuh tersedia.
2. Default 0 detik mempertahankan gapless untuk media kompatibel. Sediakan pilihan crossfade 0–12 detik. Batasi terhadap durasi lagu, ketersediaan sumber dan dukungan output. Abaikan untuk siaran live, timer akhir lagu dan perpindahan perangkat. Batalkan transisi aman saat seek, pause, skip cepat, audio focus hilang atau sumber gagal.
3. Gunakan ReplayGain valid jika tersedia, atau pengukuran loudness yang dapat diverifikasi. Lindungi headroom dan hindari penguatan ganda. Tanpa data yang cukup, pertahankan gain semula. Jangan mengubah volume sistem. Tampilkan codec, bitrate dan sample rate aktual jika tersedia. Bedakan format file dari format keluaran perangkat.
4. Sediakan EQ hingga 10 band sesuai kemampuan perangkat. Gunakan band asli saat jumlahnya berbeda. Simpan preset per output bila identitas stabil tersedia, gunakan preset umum pada kasus lain. Uji perpindahan speaker, headset dan Bluetooth.

**Penerimaan** — Gunakan dua sinyal atau file uji lokal yang boleh digunakan. Ukur jeda dan tumpang tindih, pastikan 0 detik tidak menambah fade dan pengaturan 3 detik menghasilkan overlap pada sumber yang didukung. Catat hasil pengukuran serta platform. Jangan menyimpulkan kualitas suara dari unit test. Transisi hanya menghasilkan satu perpindahan antrean dan tidak menggandakan statistik waktu dengar.

### B3 · Flow dan pemuatan awal

- Gunakan tempo dan energi yang terverifikasi untuk mengurutkan entri koleksi yang tersisa dengan perubahan bertahap. Pertahankan aturan A3. Jangan menebak BPM dari judul. Jika data kurang, gunakan Smart dan jelaskan keterbatasannya. Jangan menampilkan Flow sebagai tersedia bila seluruh pustaka tidak didukung.
- Utamakan metadata lokal. Jika analisis audio diperlukan, batasi pada audio lokal yang dapat diakses aplikasi. Kerjakan di luar thread UI, simpan hasil berdasarkan versi algoritma dan identitas file, hormati baterai dan batalkan saat file berubah.
- Pisahkan pemuatan metadata rekomendasi dari buffer audio. Dahulukan lagu aktif. Siapkan lagu berikutnya secara terbatas berdasarkan jaringan dan preferensi hemat data. Batalkan saat antrean berubah. Jangan memuat satu playlist audio penuh.

**Penerimaan** — Pada fixture tempo dan energi lengkap, selisih tempo rata-rata antarlagu Flow lebih rendah dari Random dengan seed tetap. Pada fixture tanpa data, hasil mengikuti Smart. Di jaringan terbatas, ukur jumlah permintaan audio yang dibatalkan dan pastikan tidak ada prefetch setelah otomatis dimatikan kecuali lagu berikutnya memang dipilih pengguna.

### B4 · EnWave Recall lokal

- Gunakan sesi dengar aktual untuk statistik 7 hari, 30 hari dan per bulan. Tampilkan total waktu aktif, artis teratas, lagu paling sering diputar ulang, genre yang diketahui, pola jam dengar dan perubahan terhadap bulan sebelumnya. Gunakan visual sederhana monokrom. Sembunyikan perbandingan tanpa pembanding.
- Untuk hitungan pemutaran, gunakan ambang 20 detik aktif atau 70% durasi untuk lagu di bawah 20 detik. Putar ulang berarti sesi valid kedua dan berikutnya untuk karya yang sama dalam rentang. Jumlah waktu menggunakan interval aktif aktual, tidak memasukkan jeda, buffering, seek atau waktu tumpang tindih dua kali.
- Periksa data yang tersedia. Bila riwayat lama hanya memiliki agregat, jangan membuat distribusi jam atau genre fiktif. Tampilkan cakupan data sejak tanggal yang bisa diverifikasi. Jika perlu, simpan agregat menit aktif per jam untuk sesi baru. Gunakan zona waktu lokal secara konsisten.
- Simpan data di perangkat. Sediakan pilihan menonaktifkan pencatatan statistik baru dan menghapus data Recall dengan konfirmasi. Jelaskan dampaknya terhadap personalisasi. Jangan menghapus favorit, playlist atau unduhan.

**Penerimaan** — Uji data kosong, sesi melewati tengah malam, batas bulan, seek, pause, crossfade, duplikat handoff dan genre tidak diketahui. Hitung hasil fixture secara eksplisit lalu bandingkan dengan tampilan. Tidak ada pembagian dengan nol atau statistik produksi rekaan.

### B5 · Perpindahan perangkat

- Pertahankan mekanisme sinkronisasi lokal yang ada. Alihkan rekaman, posisi, status jeda, urutan dan ID entri manual, asal sesi Wave/Radio, mode serta preferensi repeat dan shuffle yang kompatibel. Selesaikan sumber audio pada perangkat tujuan. Jangan mengirim path lokal sebagai sumber yang diasumsikan dapat dibaca perangkat lain.
- Gunakan identitas sesi dan urutan pembaruan untuk mencegah pesan lama mengambil alih. Siapkan tujuan sebelum melepas sumber. Pastikan satu output aktif. Jika tujuan gagal, pertahankan atau pulihkan pemutar asal dan tampilkan status yang dapat dipahami.
- Jam tetap berfungsi sebagai pengontrol. Jaga pembaruan parsial, daftar kosong yang disengaja, kondisi offline, koneksi ulang dan perintah ganda. Jangan mengirim seluruh pustaka untuk setiap perubahan posisi.

**Penerimaan** — Uji desktop → ponsel → desktop saat berjalan dan jeda, seek lagu sama, duplikat manual, tujuan gagal, pesan terlambat dan kontrol jam. Sasaran awal selisih posisi maksimal dua detik pada LAN stabil untuk sumber seekable. Laporkan hasil fisik terpisah dari simulasi.

### B6 · Ketahanan dan pemeliharaan

- Offline-first untuk pencarian, pustaka, sampul dan sesi tersimpan. Cache artwork serta data sementara dengan batas ukuran, penghapusan berdasarkan penggunaan terakhir dan kontrol bersihkan cache. Jangan menghapus unduhan eksplisit.
- Saat sumber audio gagal, coba sumber alternatif untuk rekaman dan versi yang sesuai. Batasi percobaan, pertahankan posisi bila bisa, cegah loop dan hormati blokir. Tawarkan coba lagi saat jaringan kembali.
- Periksa query riwayat dan Recall dengan data sintetis besar. Tambahkan indeks berdasarkan bukti kebutuhan. Hindari pemeliharaan berat pada thread UI dan penghapusan riwayat diam-diam.
- Ekspor dan impor pustaka dengan format JSON berversi untuk playlist, urutan, favorit dan preferensi yang dapat dipindah. Hindari token, URL sementara, kredensial, path privat dan berkas musik. Validasi sebelum menulis, sediakan ringkasan, gabung tanpa menggandakan data, lakukan dalam transaksi dan batalkan bila gagal. Pertahankan entri duplikat yang sengaja dibuat di playlist.
- Pecah tanggung jawab `apps/ui/src/main.ts` secara bertahap saat bagian terkait dikerjakan. Pisahkan pengendali pemutaran, antrean, beranda dan Recall. Jaga kontrak event dan hindari registrasi listener ganda. Jangan menulis ulang framework.

**Penerimaan** — Uji tanpa jaringan, cache penuh, file hilang, impor rusak, versi tidak didukung, ekspor → impor dua kali dan pemulihan transaksi. Data awal tetap utuh. Ulangi uji inti A1–A5.

## Verifikasi bersama

Acuan sebelum implementasi lanjutan adalah 31 tes Android, 4 Wear OS, 17 Rust Core, 6 Rust Sync dan 7 UI. Angka ini hanya pembanding. Periksa hasil aktual, termasuk tes yang dilewati atau menggunakan cache. Jangan mengurangi tes untuk mencapai status lulus.

Perintah PowerShell dari root EnWave. Jalankan bertahap, catat exit code tiap perintah. Bila suatu langkah gagal, diagnosis dan ulangi langkah terkait. Jalankan tes terarah setelah setiap ID dan rangkaian lengkap pada akhir tiap sesi.

```powershell
git status --short
git diff --stat
if (-not (Test-Path .\node_modules)) { npm ci }
npm run test:ui
npm run build:ui
cargo test --locked --workspace
Push-Location .\apps\enwave-android
try {
    .\gradlew.bat :app:testDebugUnitTest :wear:testDebugUnitTest --console=plain
    .\gradlew.bat :app:lintDebug :wear:lintDebug --console=plain
    .\gradlew.bat :app:assembleDebug :wear:assembleDebug --console=plain
} finally {
    Pop-Location
}
git diff --check
git status --short
```

Jika mengubah kode khusus Tauri, periksa juga build wrapper yang sesuai. Build Vite hanya memverifikasi frontend. Uji browser menggunakan data sementara. Untuk pengujian perangkat tanpa akses, catat langkah manual yang tepat beserta hasil yang diharapkan.

**Ukuran evaluasi** — Bandingkan perubahan dengan baseline pada fixture dan jaringan setara. Pantau waktu ke audio pertama, jeda antarrekaman, jumlah karya berulang dan artis unik per 20 lagu, skip manual sebelum 20 detik serta persentase lagu otomatis yang didengarkan minimal 70%. Pisahkan kegagalan teknis. Laporkan p50/p95 hanya jika benar-benar diukur dan sertakan jumlah sampel.

## Catatan kemajuan dan serah terima

Antigravity memperbarui satu baris setelah setiap ID. Nilai status yang diperbolehkan adalah Belum, Berjalan, Sebagian, Terhambat dan Terverifikasi. Status Terverifikasi memerlukan bukti untuk seluruh kriteria terkait. Catat hasil yang telah lulus meski pengujian fisik masih tertunda.

| ID | Status | File atau simbol yang berubah | Perintah dan bukti | Sisa pekerjaan |
| --- | --- | --- | --- | --- |
| A1 | Sebagian | Android: `HomeFeedBuilder.kt`, `HomeScreen.kt`, `EnwaveViewModel.kt`, `EnwaveApp.kt`, `NowPlayingScreen.kt`, `Theme.kt`, `A1HomeFeedTests.kt`; Desktop: `syncLogic.ts`, `styles.css`, `main.ts`, `syncLogic.test.js` | `npm run test:ui` (8/8 pass), `npm run build:ui` (exit 0), `:app:testDebugUnitTest` (34/34 pass) | Verifikasi visual/fisik viewport 1280×720 & 360dp, kontras/fokus keyboard & TalkBack pada perangkat nyata |
| A2 | Sebagian | Android: `PlaybackSessionStore.kt`, `QueueEngine.kt`, `EnwaveDatabase.kt`, `PlaybackRepository.kt`, `EnwavePlaybackService.kt`, `EnwaveViewModel.kt`, `A2SessionRestoreTests.kt`; Rust: `models.rs`, `storage.rs`, `ws_sync.rs`, `server.rs`; Desktop: `syncLogic.ts`, `syncClient.ts`, `main.ts`, `syncLogic.test.js` | `npm run test:ui` (9/9 pass), `npm run build:ui` (exit 0), `cargo test --locked --workspace` (18 core + 6 sync pass, temp SQLite DB), `:app:testDebugUnitTest` (39/39 pass) | Uji cold process-kill fisik pada perangkat Android & reload desktop nyata untuk mengukur drift posisi audio nyata (<= 2 detik) |
| A3 | Terverifikasi | Android: `Models.kt`, `QueueEngine.kt`, `PlaybackRepository.kt`, `EnwavePlaybackService.kt`, `NowPlayingScreen.kt`, `A3SmartShuffleTests.kt`; Rust: `models.rs`, `ws_sync.rs`, `server.rs`; Desktop: `types.ts`, `syncLogic.ts`, `syncClient.ts`, `main.ts`, `syncLogic.test.js` | `npm run test:ui` (10/10 pass), `npm run build:ui` (exit 0), `cargo test --locked --workspace` (18 core + 7 sync pass), `:app:testDebugUnitTest` (43/43 pass; 0/1/2/100 entri, album 1 artis, duplikat manual, sisipan, repeat, restore urutan tanpa menghidupkan item terhapus, kontrak `AudioFeatureHint`) | — |
| A4 | Terverifikasi | Android: `Models.kt`, `QueueEngine.kt`, `HomeFeedBuilder.kt`, `EnwavePlaybackService.kt`, `PlaybackRepository.kt`, `EnwaveViewModel.kt`, `CommonComponents.kt`, `HomeScreen.kt`, `EnwaveApp.kt`, `A4WaveAndRadioTests.kt`; Rust: `server.rs`; Desktop: `syncLogic.ts`, `syncClient.ts`, `main.ts`, `syncLogic.test.js` | `npm run test:ui` (11/11 pass), `npm run build:ui` (exit 0), `cargo test --locked --workspace` (18 core + 7 sync pass), `:app:testDebugUnitTest` (47/47 pass; simulasi 30 perpindahan + late response Wave→Radio Lagu→Radio Artis, Wave tanpa mengubah preferensi global autoplay, Radio Lagu tanpa restart + urungkan, Favorit lama >= 30 hari terpisah dari tanpa timestamp, fallback offline & guard kandidat habis) | — |
| A5 | Terverifikasi | Shared fixture: `tests/fixtures/a5_personalization_cases.json`; Android: `Models.kt`, `RecommendationEngine.kt`, `EnwaveDatabase.kt`, `CommonComponents.kt`, `EnwaveViewModel.kt`, `EnwaveApp.kt`, `A5PersonalizationTests.kt`; Rust: `models.rs`, `recommendations.rs`, `storage.rs`, `server.rs`; Desktop: `syncClient.ts`, `main.ts` | `npm run test:ui` (11/11 pass), `npm run build:ui` (exit 0), `cargo test --locked --workspace` (20 core + 7 sync pass; fixture bersama + SQLite sementara), `:app:testDebugUnitTest` (51/51 pass; semua 7 skenario fixture bersama: profil kosong, mood shift EDM→Hindia/Kunto Aji/Nadin Amizah batas 30 mnt, lintas kelompok 2/10 & 1/20, katalog minim, Noah vs Noah Kahan, adaptasi ±1/10 & penalti lunak memudar, batal blokir) | — |
| A6 | Terverifikasi | `PRD-LANJUTAN.md` (tabel kemajuan A1–A6 & Handoff sesi 1 → 2) | Rangkaian verifikasi bersama penuh (exit 0 semua): `npm run test:ui` (11/11), `npm run build:ui`, `cargo test --locked --workspace` (20 core + 7 sync), `:app:testDebugUnitTest :wear:testDebugUnitTest --rerun-tasks` (51 app + 4 wear), `:app:lintDebug :wear:lintDebug`, `:app:assembleDebug :wear:assembleDebug`, `git diff --check` | Sesi 1 selesai; sesi 2 (B1–B6) belum dimulai |
| B1 | Sebagian | Android: `Models.kt` (`NowPlayingMode`), `NowPlayingLogic.kt`, `EnwaveDatabase.kt`, `EnwavePlaybackService.kt`, `PlaybackRepository.kt`, `EnwaveViewModel.kt`, `CommonComponents.kt`, `NowPlayingScreen.kt`, `EnwaveApp.kt`, `HomeScreen.kt`, `SearchScreen.kt`, `LibraryAndDetailScreens.kt`, `B1NowPlayingTests.kt`; Desktop: `syncLogic.ts`, `main.ts`, `styles.css`, `syncLogic.test.js` | `npm run test:ui` (12/12 pass; 10x ganti mode tanpa reset posisi/antrean, status lirik, reduced-motion), `npm run build:ui` (exit 0), `:app:testDebugUnitTest` (54/54 pass; 10x ganti mode + persistensi, manual scroll `Kembali ke baris aktif`, edge guard gesture, transisi 120–220ms & 0ms reduced-motion, tanpa animasi dekoratif terus-menerus) | Uji visual/fisik Android 320/360/412 dp, font besar, judul panjang, TalkBack, getaran perangkat nyata & desktop 1280×720 / 1366×768 |
| B2 | Sebagian | Rust: `audio_engine.rs`, `lib.rs`, `server.rs` (`GET /api/audio/inspect`); Android: `AudioProcessingLogic.kt`, `Models.kt`, `EnwaveDatabase.kt`, `EnwavePlaybackService.kt`, `PlaybackRepository.kt`, `NowPlayingScreen.kt`, `EnwaveApp.kt`, `B2AudioTests.kt`; Desktop: `audioProcessing.ts`, `playerEngine.ts` (dual-deck Web Audio crossfade), `main.ts`, `audioCrossfade.test.js` | Pengukuran 2 berkas WAV lokal sintetis (48 kHz mono PCM16, 10 dtk 440 Hz + 10 dtk 880 Hz) pada Windows host (Rust `cargo test`: 21 core + 7 sync pass; Node `npm run test:ui`: 14/14 pass; JVM `:app:testDebugUnitTest`: 57/57 pass; `npm run build:ui` exit 0): **0 dtk** → `gap = 0 ms`, `overlap = 0 ms`, `fade = false`, total `20.000 ms`, `1` transisi antrean; **3 dtk** → `gap = 0 ms`, `overlap = 3.000 ms` (440 Hz & 880 Hz terdeteksi bersamaan via Goertzel), `peak <= 0.98`, total `17.000 ms` (tanpa double-count waktu dengar), `1` transisi antrean. Guard live/END_OF_TRACK/handoff, headroom ReplayGain & fallback 0.0 dB teruji. | Uji audio fisik pada perangkat nyata: perpindahan output speaker/headset/Bluetooth, native hardware EQ band count Android, dan uji dengar langsung dual-ExoPlayer/Web Audio (unit test tidak menyimpulkan kualitas suara) |
| B3 | Terverifikasi | Rust: `models.rs` (`ShuffleMode::Flow`), `audio_engine.rs` (`analyze_local_audio_features`), `storage.rs` (`audio_feature_cache`), `ws_sync.rs` (`flow_order_entries`, `is_flow_available_for`); Android: `Models.kt`, `QueueEngine.kt`, `LocalAudioFeatureAnalyzer.kt`, `PrefetchBudgetController.kt`, `EnwavePlaybackService.kt`, `NowPlayingScreen.kt`, `B3FlowAndPrefetchTests.kt`; Desktop: `types.ts`, `syncLogic.ts`, `prefetchBudget.ts`, `syncClient.ts`, `main.ts`, `syncLogic.test.js` | `cargo test --locked --workspace` (22 core + 8 sync pass: deteksi BPM 120 WAV lokal + invalidasi cache SQLite, Flow avg `|Δbpm|` < Random seed tetap, fallback identik ke Smart tanpa data); `npm run test:ui` (15/15 pass) + `npm run build:ui` (exit 0); `:app:testDebugUnitTest` (60/60 pass: Flow vs Random, guard baterai/signature analyzer lokal, prefetch terbatas maks 1 lagu + hitungan pembatalan saat antrean/hemat data berubah & 0 prefetch autoplay saat auto-play nonaktif kecuali pilihan manual) | — |
| B4 | Terverifikasi | Rust: `recall.rs`, `lib.rs`, `storage.rs` (`is_recall_recording_enabled`, `set_recall_recording_enabled`, `clear_recall_data`, `get_recall_summary`), `server.rs` (`GET`/`DELETE /api/recall`, `POST /api/recall/settings`); Android: `RecallEngine.kt`, `EnwaveDatabase.kt`, `RecallScreen.kt`, `EnwaveViewModel.kt`, `LibraryAndDetailScreens.kt`, `EnwaveApp.kt`, `B4RecallTests.kt`; Desktop: `recallLogic.ts`, `recallView.ts`, `syncClient.ts`, `main.ts`, `syncLogic.test.js` | `cargo test --locked --workspace` (24 core + 8 sync pass; uji data kosong, lintas tengah malam & batas bulan UTC+7, dedup handoff <= 3 dtk, genre UNKNOWN dikecualikan, tanpa pembagian nol, jeda pencatatan & hapus Recall tanpa menghapus favorit/playlist/unduhan pada SQLite sementara); `npm run test:ui` (16/16 pass) + `npm run build:ui` (exit 0); `:app:testDebugUnitTest` (61/61 pass; hasil fixture hitungan tangan identik: 503.000 ms Des vs 300.000 ms Nov = +67.7%, 3 putar valid, 1 ulang) | — |
| B5 | Sebagian | Rust: `models.rs` (`PendingHandoff`, `session_id`, `state_seq`, `session_kind`, `session_seed_label`, `recommendation_mode`), `ws_sync.rs` (`sanitize_track_for_wire`, `PrepareHandoff`/`CommitHandoff`/`AbortHandoff`, monotonic `state_seq`, rollback tujuan gagal); Android & Wear OS: `DeviceHandoffLogic.kt`, `DesktopSyncClient.kt`, `EnwavePlaybackService.kt`, `WearSyncBridge.kt`, `WatchSyncRepository.kt`, `B5DeviceHandoffTests.kt`, `WatchSyncRepositoryTests.kt`; Desktop: `types.ts`, `syncLogic.ts`, `syncClient.ts`, `syncLogic.test.js` | `cargo test --locked --workspace` (24 core + 9 sync pass: two-phase prepare-before-release, rollback asal saat tujuan gagal, penolakan pesan `state_seq` lama, sanitasi path lokal `file://`/`content://`/path OS); `npm run test:ui` (17/17 pass) + `npm run build:ui` (exit 0); `:app:testDebugUnitTest :wear:testDebugUnitTest` (64 app + 5 wear pass: dedup perintah jam, pembaruan parsial, daftar kosong disengaja, offline/reconnect, penolakan `stateSeq` usang, handoff duplikat manual & Wave/Radio) | Uji fisik multi-perangkat Desktop ↔ Android ↔ Xiaomi Watch 2 pada LAN stabil untuk mengukur drift posisi audio nyata `<= 2 detik` dan kontrol Bluetooth jam tangan secara langsung |
| B6 | Terverifikasi | Rust: `storage.rs` (`LibraryBackupV1`, `export_library_json`, `import_library_json`, migrasi non-destruktif `playlist_items` + indeks `idx_listening_sessions_ended_at`/`idx_play_history_last_played`/`idx_playlist_items_pl_pos`), `lib.rs`, `server.rs` (`GET /api/library/export`, `POST /api/library/import`); Android: `BoundedCacheManager.kt`, `AudioFallbackPlanner.kt`, `LibraryBackupCodec.kt`, `EnwaveDatabase.kt` (`DB_VERSION = 5`, `MIGRATION_4_TO_5_STATEMENTS`, `clearCatalogCache`, `exportLibraryJson`, `importLibraryJson`), `Models.kt`, `EnwavePlaybackService.kt`, `PlaybackRepository.kt`, `EnwaveViewModel.kt`, `CommonComponents.kt`, `EnwaveApp.kt`, `RecallScreen.kt`, `B2AudioTests.kt`, `ListeningSessionTrackerTests.kt`, `B6ResilienceAndBackupTests.kt`; Desktop: `libraryBackup.ts`, `homeView.ts`, `playbackQueueController.ts`, `syncClient.ts`, `main.ts`, `syncLogic.test.js` | Rangkaian verifikasi bersama penuh (exit 0 semua, segar tanpa skip): `npm run test:ui` (18/18), `npm run build:ui` (exit 0), `cargo test --locked --workspace` (27 core + 10 sync; bukti `EXPLAIN QUERY PLAN` indeks pada 5.000 `listening_sessions` + 1.000 `play_history` tanpa penghapusan diam-diam, sanitasi API key/path privat, rollback transaksi gagal, impor ganda idempoten mempertahankan duplikat playlist), `:app:testDebugUnitTest :wear:testDebugUnitTest --rerun-tasks` (67 app + 5 wear; cache LRU terbatas melindungi unduhan eksplisit, fallback multi-sumber kompatibel versi + batas 2 percobaan + hormati blokir + offline retry, impor/ekspor v1), `:app:lintDebug :wear:lintDebug` (exit 0), `:app:assembleDebug :wear:assembleDebug` (exit 0), `git diff --check` (exit 0) | Uji perangkat fisik & browser live dirangkum pada Laporan akhir sesi 2 (bukan blocker B6 otomatis) |

### Handoff sesi 1 → 2

- **Revisi dan kondisi perubahan lokal** — Basis Git `d2c9df2` dengan seluruh perubahan lokal dan berkas untracked dipertahankan utuh (35 berkas terlacak dimodifikasi + berkas baru termasuk `PRD.md`, `PRD-LANJUTAN.md`, `PROMPT-ANTIGRAVITY.md`, `HomeFeedBuilder.kt`, `PlaybackSessionStore.kt`, `QueueEngine.kt`, `ListeningSessionTracker.kt`, suite tes A1–A5, `tests/fixtures/`). Tema hitam monokrom (`#000000`, `#101010`, `#1A1A1A`, `#FAFAFA`, `#A1A1A1`, CTA putih berteks hitam) aktif di seluruh platform. Tidak ada `git commit`, `git push`, publikasi, atau instalasi ke perangkat pribadi.
- **Kontrak data, migrasi dan nama fungsi untuk dipakai sesi 2** —
  - **Skema & penyimpanan**: Android `EnwaveDatabase.DB_VERSION = 4` (tanpa migrasi destruktif; sesi tersimpan di `kv_settings` key `saved_playback_session_v1`, offset eksplorasi di `exploration_slot_offset_<mode>`, penalti lunak `soft_track:<workKey>` & `soft_artist:<artistNorm>` di `taste_signals` half-life 14 hari). Rust `EnwaveStore` menyimpan `saved_playback_session_v1` di tabel `settings` dan penalti lunak di `taste_signals` (migrasi v3→v4 teruji pada SQLite sementara).
  - **A2 Pemulihan sesi**: `SavedPlaybackSession`, `SessionPersistenceCoordinator` (`PERIODIC_SAVE_INTERVAL_MS = 10_000L`, `COMPLETED_END_THRESHOLD_MS = 1_500L`, `prepareRestore`), `EnwaveDatabase.savePlaybackSession`/`loadPlaybackSession`, `PlaybackController.seedRestoredPausedState`; Rust `SavedPlaybackSession::prepare_restore_paused`, `EnwaveStore::save_playback_session`/`load_playback_session`, `SyncRoom::new_with_restored_session`, endpoint `GET`/`POST /api/session`; Desktop `SessionSaveThrottler`, `prepareRestoredDesktopSession`, `localStorage` key `enwave_saved_session_v1`.
  - **A3 Smart Shuffle & kontrak B3 Flow**: `ShuffleMode` (`OFF`/`STANDARD`/`SMART`), `QueueEngine.setShuffleMode`/`smartShuffleEntries`, Rust `ClientWsCommand::SetShuffleMode` + `smart_shuffle_entries`, Desktop `cycleShuffleMode`/`applyShuffleModeToUpcoming`/`smartShuffleEntries`. Kontrak opsional untuk B3: `AudioFeatureHint` (`tempoBpm`, `energy`, `source`, `algorithmVersion`) pada `TrackItem.audioFeatures` (Kotlin/Rust/TS); mode Flow sengaja belum diaktifkan di UI sampai B3 memiliki data terverifikasi.
  - **A4 Wave & Radio**: `PlaybackSessionKind` (`STANDARD`/`WAVE`/`TRACK_RADIO`/`ARTIST_RADIO`), `QueueEngine.startAlgorithmicSession` (`sessionAutoPlayOverride` tanpa mengubah `autoPlayEnabled` global, `candidatesExhausted`), `PlaybackController.startWave`/`startTrackRadio`/`startArtistRadio`, `HomeFeedBuilder.selectForgottenFavorites` (batas >= 30 hari, memisahkan favorit tanpa timestamp terverifikasi), Rust `GET /api/recommendations?session_kind=...&seed_artist=...` + fallback koleksi offline; Desktop `startAlgorithmicRadioSession`, `appendAlgorithmicRefillBatch`, `selectForgottenFavorites`.
  - **A5 Personalisasi & umpan balik**: `AdaptiveExplorationConfig` / konstanta paralel di `crates/enwave-core/src/recommendations.rs` (jendela sesi 5–10 lagu layak batas inaktivitas 30 menit, evaluasi tiap 10 lagu autoplay valid, pergeseran maksimal ±1 slot dalam batas mode Senada `0..2`/base `1`, Seimbang `1..3`/base `2`, Eksplorasi `2..5`/base `4`, sliding window lintas batch 2/artis dalam 10 & 1/karya dalam 20), `FeedbackKind` (`REPLACE_ROW`, `LESS_LIKE_THIS`, `LESS_ARTIST`, `BLOCK_WORK`), `EnwaveDatabase.recordSoftFeedback`, `EnwaveStore::record_soft_feedback`, endpoint `POST /api/signals/feedback`.
- **Fixture, perintah yang dijalankan dan hasil asli** —
  - Fixture bersama: `tests/fixtures/a2_regression_cases.json` dan `tests/fixtures/a5_personalization_cases.json`.
  - Hasil verifikasi bersama A6 (semua exit code `0`, dijalankan segar tanpa skip):
    - `git status --short` (exit 0), `git diff --stat` (exit 0), `git diff --check` (exit 0)
    - `npm run test:ui` → **11/11 pass** (0 fail, 0 skip; baseline 7)
    - `npm run build:ui` → `tsc --noEmit && vite build` lulus (exit 0)
    - `cargo test --locked --workspace` → **20/20 `enwave-core` + 7/7 `enwave-sync` = 27/27 pass**, 0 ignored, 0 warning (baseline 17 + 6)
    - `.\gradlew.bat :app:testDebugUnitTest :wear:testDebugUnitTest --rerun-tasks --console=plain` → **51/51 `:app` + 4/4 `:wear` = 55/55 pass**, 0 fail, 0 skip (baseline 31 + 4)
    - `.\gradlew.bat :app:lintDebug :wear:lintDebug --console=plain` → exit 0
    - `.\gradlew.bat :app:assembleDebug :wear:assembleDebug --console=plain` → exit 0
- **Dukungan audio yang dapat dibuktikan dan fallback** —
  - Android (`EnwavePlaybackService.kt`): Media3 ExoPlayer tunggal, hardware `Equalizer` (jumlah band native perangkat), `LoudnessEnhancer` target gain 350 mB saat normalisasi aktif, dan volume ramp fade-in satu sumber (`startOptionalCrossfadeInIfEnabled`). Belum ada dual-source overlap crossfade maupun ReplayGain/LUFS terukur.
  - Desktop (`apps/ui/src/audio/playerEngine.ts`): Web Audio API (`HTMLAudioElement` tunggal → 10x `BiquadFilterNode` peaking → `AnalyserNode` → `DynamicsCompressorNode` -18 dB saat normalisasi aktif → `GainNode` fade-in satu sumber); YouTube berjalan via iframe terpisah tanpa Web Audio EQ/fade.
  - Tempo & energi (`AudioFeatureHint`): kontrak data siap dan teruji serialisasinya, namun belum ada extractor BPM/energi lokal; seluruh pustaka saat ini tanpa data tempo/energi sehingga Flow tetap nonaktif sampai B3.
- **Kendala, tes fisik tertunda dan titik lanjut yang spesifik** —
  - Kendala toolchain Windows: jalankan `git` via `C:\Program Files\Git\cmd\git.exe`, `npm` via `cmd.exe /c`, `cargo` dengan env MSVC 14.44 + Windows SDK `10.0.26100.0`, dan Gradle dengan `JAVA_HOME` JDK 17 + `ANDROID_HOME`. Build wrapper Tauri belum dijalankan karena kode Tauri tidak diubah pada sesi 1.
  - Tes fisik/visual yang belum dijalankan (tidak memasang ke perangkat/browser live di sesi 1): (1) A1 verifikasi visual viewport desktop 1280×720 & Android 360dp, rasio kontras/fokus keyboard/TalkBack/target sentuh 48dp nyata; (2) A2 uji cold process-kill Android & reload desktop nyata untuk mengukur drift posisi audio nyata `<= 2 detik`.
  - **Titik lanjut sesi 2**: Mulai **B1 · Now Playing dan interaksi** (mode Classic/Lyrics/Focus, persistensi mode, transisi 120–220ms menghormati reduced-motion, gesture non-konflik Android + tombol alternatif), dilanjutkan berurutan ke **B2** (label fade jujur vs dual-source crossfade terukur, ReplayGain/loudness, EQ per output), **B3** (Flow dari metadata/analisis lokal + prefetch terkendali), **B4** (Recall lokal dari `listening_sessions`), **B5** (perpindahan perangkat & kontrol jam), dan **B6** (offline-first cache LRU, fallback sumber alternatif, ekspor/impor JSON transaksional, pemecahan `apps/ui/src/main.ts`).

### Laporan akhir sesi 2

#### 1. Ringkasan perubahan per ID (B1–B6) dan regresi A1–A5

- **B1 · Now Playing dan interaksi (`Sebagian`)** — Menambahkan mode tampilan `Classic`, `Lyrics`, dan `Focus` yang persisten tanpa mereset pemutaran, posisi, atau antrean di Android (`NowPlayingMode`, `NowPlayingLogic.kt`, `NowPlayingScreen.kt`, `EnwaveViewModel.kt`, `EnwaveDatabase.kt`) dan Desktop (`syncLogic.ts`, `main.ts`, `styles.css`). Menambahkan recovery manual scroll lirik (`Kembali ke baris aktif`), status lirik eksplisit (`Lirik tidak sinkron` / radio live / memuat / tidak tersedia), gesture swipe-to-queue berbatas tepi (edge guard) dengan Undo, transisi `120–220 ms` (`0 ms` saat `prefers-reduced-motion` / reduced-motion aktif), serta menghapus animasi dekoratif terus-menerus (`eqPulse` / `rememberInfiniteTransition`) sambil mempertahankan tema hitam monokrom (`#000000`, `#101010`, `#1A1A1A`, `#FAFAFA`, `#A1A1A1`, CTA putih berteks hitam).
- **B2 · Audio yang dapat dibuktikan (`Sebagian`)** — Mengimplementasikan crossfade dua sumber sejati (`0–12 dtk`, default `0 dtk` gapless) pada Android (dual ExoPlayer `secondaryCrossfadePlayer` dengan pembatalan aman saat seek/pause/skip/error/focus-loss/sleep-end/handoff) dan Desktop (dual-deck `HTMLAudioElement` Web Audio API dengan `GainNode` terpisah dan safety limiter), serta mesin inspeksi & pencampuran WAV di Rust (`audio_engine.rs`, `GET /api/audio/inspect`). Normalisasi memakai headroom ReplayGain/R128/pengukuran lokal dengan batas puncak `<= 0.98` dan fallback jujur `0.0 dB` saat tidak terukur (menggantikan boost buta `+350 mB`). Format stream/berkas dan output perangkat ditampilkan terpisah; preset EQ disimpan per kunci output (`loadEqSettingsForOutput`/`saveEqSettingsForOutput`, `AudioDeviceCallback` di Android).
- **B3 · Flow dan pemuatan awal (`Terverifikasi`)** — Menambahkan mode `ShuffleMode::Flow` berbasis tempo BPM dan energi terverifikasi dari tag metadata atau analisis lokal PCM16 WAV di luar thread UI (`analyze_local_audio_features`, `LocalAudioFeatureAnalyzer.kt`) dengan cache berversi berdasarkan `(file_key, file_signature, algorithm_version)` serta guard hemat baterai/perubahan file. Tidak pernah menebak BPM dari judul; otomatis fallback identik ke `Smart` dan menyembunyikan ketersediaan Flow saat data tidak mendukung. Memisahkan prefetch metadata dari prefetch audio terbatas (maks 1 lagu berikutnya, `PrefetchBudgetController`), dibatalkan saat antrean berubah/jaringan terbatas/hemat data, serta `0` prefetch autoplay saat auto-play nonaktif kecuali entri berikutnya dipilih pengguna.
- **B4 · EnWave Recall lokal (`Terverifikasi`)** — Mengimplementasikan mesin agregasi lokal (`recall.rs`, `RecallEngine.kt`, `recallLogic.ts`) dan tampilan monokrom (`RecallScreen.kt`, `recallView.ts`) untuk rentang 7 hari, 30 hari, dan bulan berjalan dari `listening_sessions` dengan zona waktu lokal, ambang pemutaran valid (`>= 20 dtk` aktif atau `>= 70%` untuk lagu `< 20 dtk`), dedup handoff `<= 3 dtk`, pemisahan interval lintas tengah malam/bulan, pengecualian genre `UNKNOWN`, dan tanpa pembagian nol saat bulan pembanding `0`. Menambahkan sakelar jeda pencatatan dan hapus data Recall berkonfirmasi tanpa menyentuh favorit, playlist, atau unduhan.
- **B5 · Perpindahan perangkat (`Sebagian`)** — Mempertahankan sinkronisasi LAN lokal dengan protokol dua fase `PrepareHandoff` → `CommitHandoff` / `AbortHandoff` (menyiapkan perangkat tujuan sebelum melepas perangkat asal dan memulihkan asal bila tujuan gagal), `session_id` + `state_seq` monoton untuk menolak pesan usang, serta sanitasi path lokal (`file://`, `content://`, path OS) agar tidak dikirim antarperangkat. Sinkronisasi membawa identitas rekaman, posisi, status jeda, urutan/ID entri manual, asal Wave/Radio, repeat, shuffle, dan mode rekomendasi. Pengontrol Wear OS (`WatchSyncRepository.kt`, `WearSyncBridge.kt`) menjaga pembaruan parsial, daftar kosong disengaja, offline/reconnect, dan deduplikasi perintah ganda (`cmdId`).
- **B6 · Ketahanan dan pemeliharaan (`Terverifikasi`)** — Menambahkan pencarian offline-first lintas unduhan, favorit, riwayat, playlist, dan katalog tercache; cache LRU sementara berbatas ukuran (`BoundedCacheManager.kt`, `BoundedLruCache`, `pruneCatalogCacheLru`) dengan tombol `Bersihkan Cache` yang tidak menyentuh unduhan eksplisit (`offline_tracks` / `Download/ENWave/`); fallback audio multi-sumber terbatas (`AudioFallbackPlanner.kt`, `playbackQueueController.ts`: maks 2 percobaan, cocok rekaman & versi, cegah loop, hormati blokir, jaga posisi, tawarkan coba lagi saat online); migrasi non-destruktif `playlist_items` (Android `DB_VERSION 4 → 5` & Rust upgrade otomatis) + indeks bukti `idx_listening_sessions_ended_at`, `idx_play_history_last_played`, `idx_playlist_items_pl_pos`, `idx_catalog_cache_updated_at`; ekspor/impor pustaka JSON berversi (`schemaVersion = 1`) yang membuang API key/token/URL bertanda tangan/path privat, memvalidasi sebelum menulis, menggabung secara idempoten dalam transaksi SQLite sambil mempertahankan duplikat playlist yang disengaja; serta memecah tanggung jawab `apps/ui/src/main.ts` ke `views/homeView.ts`, `views/recallView.ts`, `controllers/playbackQueueController.ts`, dan `utils/libraryBackup.ts` dengan tetap menjaga satu registrasi `bindGlobalEvents()`.
- **Regresi A1–A5**: Seluruh tes A1 (Home feed), A2 (pemulihan sesi & identitas metadata), A3 (Smart Shuffle), A4 (Wave & Radio), dan A5 (personalisasi & fixture bersama `tests/fixtures/a5_personalization_cases.json`) dijalankan ulang segar dan lulus 100% tanpa pengurangan tes.

#### 2. Bukti build dan tes per platform (semua segar, exit code `0`)

| Platform / Pemeriksaan | Perintah | Exit Code | Hasil Aktual (vs Acuan Awal) |
| --- | --- | --- | --- |
| Git kebersihan diff | `git diff --check` | `0` | 0 masalah whitespace/konflik; 37 berkas terlacak berubah + berkas baru (0 commit/push/install) |
| Desktop UI Unit Tests | `npm run test:ui` | `0` | **18/18 pass**, 0 fail, 0 skip (acuan awal: 7) |
| Desktop UI Build | `npm run build:ui` | `0` | `tsc --noEmit && vite build` sukses (552 ms) |
| Rust Core & Sync Tests | `cargo test --locked --workspace` | `0` | **27/27 `enwave-core` + 10/10 `enwave-sync` = 37/37 pass**, 0 fail, 0 ignored, 0 warning (acuan awal: 17 + 6) |
| Android & Wear Unit Tests | `.\gradlew.bat :app:testDebugUnitTest :wear:testDebugUnitTest --rerun-tasks --console=plain` | `0` | **67/67 `:app` + 5/5 `:wear` = 72/72 pass**, 0 fail, 0 skip, 0 warning Kotlin (acuan awal: 31 + 4) |
| Android & Wear Lint | `.\gradlew.bat :app:lintDebug :wear:lintDebug --console=plain` | `0` | Lulus penuh untuk `:app` dan `:wear` |
| Android & Wear Debug APK | `.\gradlew.bat :app:assembleDebug :wear:assembleDebug --console=plain` | `0` | APK debug `:app` dan `:wear` terbangun sukses |

- **Bukti pengukuran B2 (2 berkas WAV sintetis 48 kHz mono PCM16, 10 dtk 440 Hz + 10 dtk 880 Hz di host Windows — Rust, Node, dan JVM)**:
  - `crossfadeSec = 0`: `gap = 0 ms`, `overlap = 0 ms`, `fadeApplied = false`, total durasi `20.000 ms`, `1` transisi antrean.
  - `crossfadeSec = 3`: `gap = 0 ms`, `overlap = 3.000 ms` (440 Hz & 880 Hz terukur bersamaan via Goertzel DFT), puncak sinyal `<= 0.98`, total durasi `17.000 ms` (tanpa double-count waktu dengar), `1` transisi antrean.
- **Bukti indeks B6 (`EXPLAIN QUERY PLAN` pada SQLite sementara berisi 5.000 `listening_sessions` + 1.000 `play_history`)**:
  - Query rentang Recall menggunakan `idx_listening_sessions_ended_at` dan query riwayat menggunakan `idx_play_history_last_played`, dengan `0` baris riwayat terhapus secara diam-diam.

#### 3. Pemisahan status verifikasi

- **Sudah berjalan dan terverifikasi otomatis**:
  - Seluruh logika & kontrak A1–A5 dan B1–B6 di Rust (`enwave-core`, `enwave-sync`), Android (`:app`), Wear OS (`:wear`), dan Desktop UI (`apps/ui`), termasuk SQLite sementara, HTTP API (`/api/audio/inspect`, `/api/recall`, `/api/library/export`, `/api/library/import`), validasi skema JSON v1, rollback transaksi, pemulihan sesi terjeda, Flow/Smart Shuffle, Recall lokal, dan build debug Android/Wear/Vite.
- **Disimulasikan / diuji dengan fixture deterministik**:
  - Pencampuran WAV crossfade 0 dtk vs 3 dtk & analisis tempo/energi lokal pada berkas WAV sintetis (Rust, Node, JVM).
  - Protokol handoff dua fase (`PrepareHandoff` / `CommitHandoff` / `AbortHandoff`), penolakan `state_seq` lama, sanitasi path lokal, dan simulasi pembaruan parsial/offline/reconnect/dedup `cmdId` Wear OS.
  - Profiling indeks SQLite pada 5.000 sesi dengar + 1.000 riwayat sintetis serta simulasi kegagalan di tengah transaksi impor pustaka.
- **Belum diuji pada perangkat fisik / browser live (belum dipasang ke perangkat pribadi)**:
  1. **A1 & B1 visual/aksesibilitas**: Buka Android pada lebar 320/360/412 dp (font besar, judul panjang, TalkBack, reduced-motion OS) dan Desktop browser pada `1280×720` serta `1366×768`; pastikan tidak ada overflow/tumpang tindih, fokus keyboard jelas, tombol `Keluar Fokus` mudah dijangkau, dan swipe baris tidak bentrok dengan gestur back sistem.
  2. **A2 cold process-kill & reload nyata**: Putar lagu non-live hingga ~`01:20`, paksa tutup aplikasi Android / reload penuh Desktop; pastikan sesi kembali dalam keadaan terjeda dengan selisih posisi `<= 2 detik`, tidak memutar otomatis, dan antrean manual utuh.
  3. **B2 audio fisik & output nyata**: Uji dengar langsung perpindahan lagu `0 dtk` vs `3 dtk` pada speaker, headset kabel, dan Bluetooth; pastikan preset EQ berpindah otomatis sesuai output, jumlah band hardware EQ Android sesuai perangkat, dan tidak ada klik/clipping.
  4. **B5 perpindahan perangkat LAN & Xiaomi Watch 2 fisik**: Jalankan server sinkronisasi di Desktop, hubungkan Android di LAN yang sama dan Xiaomi Watch 2 via Bluetooth; uji handoff Desktop → Android → Desktop (saat bermain dan jeda), seek pada lagu sama, duplikat manual, pemutusan tujuan saat prepare, serta kontrol play/pause/next/prev/queue dari jam tangan; ukur selisih posisi aktual (sasaran awal `<= 2 detik` untuk sumber seekable).
  5. **Build wrapper Tauri desktop**: Kode khusus Tauri tidak diubah pada sesi 1–2 sehingga wrapper Tauri belum dibuild (hanya `tsc` + `vite build` dan workspace Rust `enwave-core`/`enwave-sync`).

#### 4. Fitur belum lengkap dan keterbatasan perangkat

- **YouTube iframe di Desktop**: Pemutaran YouTube berjalan melalui iframe terpisah sehingga EQ Web Audio, normalisasi, dan crossfade dual-deck hanya berlaku untuk sumber audio langsung (Audius, Archive FLAC, Radio, Offline).
- **Flow berbasis tempo/energi**: Analisis PCM hanya mencakup berkas audio lokal yang dapat diakses aplikasi (WAV PCM16 / tag FLAC/ID3); katalog streaming tanpa metadata tempo/energi terverifikasi tetap otomatis menggunakan Smart Shuffle dengan keterangan jujur.
- **Ukuran evaluasi lapangan (p50/p95)**: Metrik waktu ke audio pertama, skip manual `< 20 dtk`, dan persentase lagu otomatis `>= 70%` belum dilaporkan karena belum ada sesi dengar produksi/fisik yang diukur.

#### 5. Risiko migrasi dan prosedur pemulihan data

- **Risiko migrasi**:
  - **Android (`DB_VERSION 4 → 5`)**: `MIGRATION_4_TO_5_STATEMENTS` membangun ulang `playlist_items` di dalam satu transaksi (`CREATE TABLE playlist_items_v5` → `INSERT ... SELECT` → `DROP TABLE playlist_items` → `ALTER TABLE ... RENAME`) untuk menghapus constraint `UNIQUE(playlist_id, track_id)` dan menambahkan 4 indeks. Risiko rendah (bersifat atomik: bila gagal di tengah jalan, SQLite melakukan rollback penuh ke v4); tidak menyentuh tabel `favorites`, `offline_tracks`, `play_history`, `listening_sessions`, maupun `kv_settings`.
  - **Rust (`EnwaveStore::open`)**: Mendeteksi skema lama `playlist_items` (`PRIMARY KEY (playlist_id, track_id)`) lewat `sqlite_master` dan memigrasikannya secara atomik dalam transaksi `BEGIN IMMEDIATE ... COMMIT` ke `entry_id INTEGER PRIMARY KEY AUTOINCREMENT`.
- **Prosedur pemulihan data**:
  1. Sebelum upgrade atau eksperimen, ekspor pustaka melalui **Pengaturan → Ekspor JSON v1** (atau `GET /api/library/export`) dan simpan berkas `enwave-library-backup-v1.json`.
  2. Untuk cadangan penuh termasuk riwayat dan Recall, salin berkas SQLite (`enwave.db` beserta `-wal`/`-shm` di Desktop saat server berhenti; atau cadangan aplikasi Android) sebelum memodifikasi penyimpanan.
  3. Bila terjadi kerusakan atau pemasangan ulang, impor kembali melalui **Pengaturan → Impor JSON v1** (atau `POST /api/library/import`): validasi `schemaVersion = 1` dijalankan sebelum penulisan, penggabungan bersifat idempoten tanpa menggandakan favorit/playlist (duplikat playlist yang disengaja tetap utuh), dan seluruh penulisan dibungkus transaksi atomik yang otomatis dibatalkan bila terjadi kegagalan.
