# PRD EnWave — Pencarian, rekomendasi dan pengalaman mendengarkan

| Atribut | Nilai |
| --- | --- |
| Status | Siap diimplementasikan secara bertahap |
| Acuan audit | Android v4.4.0, Git `d2c9df2`, 19 Desember 2026 |
| Platform | Android Kotlin/Compose/Media3, desktop Tauri/TypeScript/Rust, pendamping Wear OS |
| Prioritas | Android dan desktop untuk pemilihan lagu. Wear OS untuk kesinambungan antrean dan pustaka. |
| Hasil utama | Pengguna menemukan rekaman yang tepat, mengendalikan lagu berikutnya, dan dapat mendengarkan lama tanpa pengulangan yang tidak diinginkan. |

## 1. Instruksi eksekusi untuk Antigravity

Jalankan dari root repositori yang berisi dokumen ini, `Cargo.toml` dan `package.json`. Dokumen ini mandiri. Riwayat percakapan Codex tidak diperlukan.

1. Baca status Git dan implementasi aktual. Pertahankan perubahan pengguna. Jika revisi sudah berbeda, cocokkan perilaku dengan kriteria di bawah dan kerjakan selisihnya.
2. Mulai dari tahap A. Untuk setiap masalah, buat uji yang mereproduksi masalah, terapkan perubahan terkecil yang menyelesaikannya, lalu jalankan kembali uji terkait. Lanjutkan ke tahap berikutnya setelah dependensinya terpenuhi. Kerjakan bagian independen bila ada pengujian perangkat yang belum tersedia.
3. Gunakan layanan dan struktur proyek yang sudah ada. Pertahankan kompatibilitas database, antrean, ID favorit, unduhan, offset lirik, playlist, pengaturan dan pesan sinkronisasi lama. Jangan menghapus data pengguna untuk menyelesaikan migrasi.
4. Setelah setiap tahap, perbarui daftar kemajuan di akhir dokumen dengan bukti tes, file yang berubah, pekerjaan tersisa dan titik lanjut. Jika konteks habis, lanjutkan dari kotak pertama yang belum selesai.
5. Nomor versi di sini merupakan usulan urutan rilis. Implementasi tidak mencakup publikasi, penandatanganan, push Git, pengubahan nomor versi otomatis atau pengiriman riwayat pengguna ke layanan baru.

## 2. Dasar keputusan

**Skenario utama.** Pendengar mencari “Hindia Evaluasi”, mengetuk lagu yang benar, menyisipkan “Mangu” untuk diputar berikutnya, lalu membiarkan EnWave memilih lagu lain. Saat mode rekomendasi diubah, “Mangu” tetap di posisi berikutnya. Jika putar otomatis dimatikan, pemutaran berakhir setelah pilihan terakhir pengguna.

| Bukti dari audit | Konsekuensi produk |
| --- | --- |
| Di Android, ketukan pada hasil teratas meneruskan seluruh daftar hasil ke pemutar. Rekomendasi baru disiapkan saat tersisa maksimal dua lagu. | Lagu kedua dapat berupa unggahan ulang dari pencarian. Perbaiki sumber antrean lebih dulu. |
| Pada satu uji desktop, judul dan artis “Evaluasi” terbalik. Empat dari enam hasil merupakan cuplikan. Dalam pengujian rekomendasi terpisah dengan metadata benar, tiga dari enam hasil mengacu pada “To The Bone”. | Validasi identitas rekaman sebelum personalisasi dan kelompokkan versi lagu. |
| Fungsi Kotlin mengklasifikasikan “Photograph” sebagai hip-hop dan “Remix / DJ” sebagai mix panjang. | Pisahkan genre, wilayah, jenis rekaman dan durasi. |
| Waktu sejak aktivasi lagu mencakup jeda. Kegagalan stream masuk tabel selera. | Profil dapat belajar dari waktu yang tidak didengar dan gangguan teknis. |
| Slider volume keluar 27 piksel pada dua lebar desktop. Lint Android mencatat satu error. | Perbaiki masalah yang terlihat pengguna dan kompatibilitas sebelum perombakan visual. |

Hasil daring di atas berasal dari satu sesi dengan database sementara. Gunakan data uji tetap untuk regresi. Belum ada pengukuran tingkat skip pengguna nyata, konsumsi baterai atau kualitas suara di perangkat fisik.

## 3. Tahap A · v4.4.1 · Keandalan dasar

### A1. Kendali antrean

| Tindakan | Perilaku yang diwajibkan |
| --- | --- |
| Ketuk satu hasil pencarian | Putar hanya lagu terpilih. Pertahankan pilihan manual yang menunggu. Buang konteks koleksi lama dan rekomendasi lama. |
| Ketuk “Putar semua hasil” | Putar daftar lengkap sesuai filter dan urutan yang terlihat. Pisahkan cuplikan dari antrean lagu penuh. |
| Ketuk lagu di playlist, album, atau katalog | Mulai dari indeks terpilih dan lanjutkan koleksi sesuai urutan atau shuffle pilihan pengguna. |
| Pilih “Putar berikutnya” | Tempatkan tepat setelah lagu aktif. Lagu sisipan tidak boleh tergeser oleh hasil rekomendasi. |
| Tambah ke antrean | Letakkan setelah pilihan manual yang sudah ada dan sebelum rekomendasi otomatis. Pertahankan urutan relatif entri lain. |
| Matikan putar otomatis | Lagu aktif terus berjalan. Batalkan permintaan aktif dan hapus hanya rekomendasi otomatis yang belum diputar. |
| Ubah mode rekomendasi | Hitung ulang bagian otomatis saja. Jangan mulai ulang lagu, mengubah posisi atau menghilangkan pilihan manual. |

Berikan setiap entri identitas antrean tersendiri dan asal `manual`, `collection` atau `autoplay`. ID lagu tetap mengacu pada rekaman. Dua pilihan manual yang sengaja sama harus bisa dihapus satu per satu. Gunakan nomor generasi antrean atau mekanisme setara untuk menolak respons lama, termasuk saat pemutar sudah pindah lagu atau perangkat. Jangan menambahkan lagu otomatis di depan pilihan pengguna, pada siaran langsung, saat ulang satu lagu, atau ketika timer akhir lagu menghentikan pemutaran.

**Lulus jika** hasil pertama dari 20 hasil pencarian tidak otomatis memasukkan 19 sisanya. Uji juga pergantian lagu cepat A → B, respons A datang terakhir, putar otomatis dimatikan saat memuat, dua entri manual dengan ID lagu sama, shuffle, repeat dan timer. Urutan UI, ExoPlayer dan kontrol notifikasi harus konsisten.

### A2. Identitas, klasifikasi dan versi lagu

- Pertahankan judul mentah, pengunggah dan ID sumber. Untuk teks bertanda pisah, evaluasi kedua urutan judul dan artis memakai metadata tepercaya, kecocokan katalog dan durasi. Jika bukti lemah, pertahankan teks asli. Hindari penukaran kedua kali di frontend.
- Pisahkan jenis rekaman dari genre dan wilayah. Gunakan nilai kategori eksplisit serta token utuh. Durasi panjang atau satu kata umum tidak cukup untuk menyimpulkan kompilasi. Gunakan status tidak diketahui bila bukti terbatas.
- Saring kandidat tidak layak sebelum menggabungkan duplikat. Utamakan ID rekaman bila tersedia. Jika tidak, gunakan judul bersih, artis utama, versi dan kemiripan durasi. Kelompokkan sumber alternatif rekaman yang sama. Simpan relasi karya terpisah untuk membatasi cover dan remix dalam autoplay.
- Pencarian spesifik seperti “cover”, “live” atau “remix” tetap dapat menemukan versi yang diminta. Pisahkan cuplikan dengan label “Cuplikan 30 dtk”. Jangan masukkan cuplikan ke autoplay.
- Pakai contoh regresi JSON yang sama untuk Kotlin dan Rust. Pastikan filter TypeScript membedakan remix dari mix panjang.

| Masukan uji | Hasil yang diharapkan |
| --- | --- |
| “Evaluasi - Hindia” dan “Hindia - Evaluasi”, artis referensi Hindia | Judul Evaluasi dan artis Hindia pada kedua urutan |
| “Photograph” oleh Ed Sheeran | Tidak masuk hip-hop karena potongan kata “rap” |
| “Stick Season” oleh Noah Kahan | Tidak masuk pop Indonesia karena kata Noah |
| “Set Fire to the Rain” oleh Adele, 210 detik | Tidak menjadi kompilasi karena kata “set” |
| “DJ Hujan Remix”, kategori “Remix / DJ”, 210 detik | Remix, bukan mix panjang |
| Dua lagu sintetis berjudul “Pulang” oleh artis berbeda, ID pertama dikecualikan | Kandidat kedua tetap tersedia terlepas dari urutan input |
| Tiga unggahan satu karya dengan variasi tanda baca dan tag bitrate | Maksimal satu versi dalam antrean otomatis awal |

### A3. Masalah tampilan dan kompatibilitas

- Tampilkan satu kolom pencarian desktop. Jika ruang tengah sempit, letakkan kartu teratas di atas daftar. Pindahkan aksi sekunder ke menu agar judul terbaca.
- Perbaiki lebar minimum slider dalam `.volume-wrap`. Uji 1280×720, 1366×768 dan 1920×1080. Ujung slider harus terlihat, dapat mencapai 100% dan tidak menimpa tombol lain.
- Tampilkan bitrate atau codec jika ada data teknis yang dapat dipercaya. Jika belum diketahui, tampilkan “Streaming”, nama sumber atau “Tersimpan”. Pisahkan skor kredibilitas unggahan dari mutu audio.
- Pindahkan atribut `windowLayoutInDisplayCutoutMode` ke resource versi yang sesuai sambil mempertahankan pewarisan tema dasar dan minimum SDK 26. Jangan menyembunyikan error lint.

**Lulus jika** lint aplikasi menghasilkan nol error, tidak ada klaim 320 kbps berdasarkan sumber saja, dan pencarian tetap bisa digunakan lewat keyboard maupun layar sempit.

## 4. Tahap B · v4.5 · Rekomendasi personal

### B1. Sinyal perilaku

Hitung waktu dengan jam monoton hanya selama audio benar-benar diputar. Jeda, buffering dan perpindahan posisi tidak menambah durasi dengar. Catat satu hasil akhir per sesi dengan alasan selesai, dilewati, diganti, gagal atau dihentikan. Bedakan sumber pilihan manual dan otomatis.

- Lewati cepat sesekali memberi sinyal negatif ringan. “Jangan putar lagi” merupakan pengecualian eksplisit yang dapat dibatalkan. Menghapus satu entri antrean hanya memengaruhi sesi itu.
- Gangguan jaringan dan sumber rusak memakai masa tunggu serta percobaan ulang terbatas per sumber. Jangan menurunkan skor artis karena kegagalan teknis.
- Suka dan batal suka bersifat konsisten. Menekan suka berulang tidak boleh menggandakan bonus. Pisahkan konteks 3–5 lagu terakhir dari selera jangka panjang. Kurangi pengaruh sinyal lama secara bertahap.
- Database Android saat audit menggunakan versi 3. Bila struktur berubah, sediakan migrasi inkremental dan uji dengan data versi 3. Jangan menganggap semua penalti historis sebagai pilihan blokir eksplisit.

**Lulus jika** 5 detik putar + 60 detik jeda + lewati menghasilkan satu sesi dengan 5 detik dengar tanpa bonus. Uji juga buffering, seek ke 90%, next setelah 70%, kegagalan stream, pergantian antrean, akhir lagu terakhir dan perpindahan perangkat.

### B2. Pemilihan dan pengurutan

1. Gabungkan artis terkait, pustaka lokal yang cocok, konteks sesi dan kandidat eksplorasi. Batasi tiap sumber agar satu sumber tidak menghabiskan seluruh kuota.
2. Saring kandidat yang tidak dapat diputar, duplikat, pengecualian eksplisit dan riwayat terbaru. Terapkan pemeriksaan yang sama pada jalur cadangan.
3. Urutkan kandidat dengan sinyal yang dinormalisasi. Sebagai eksperimen awal, gunakan kemiripan musik 30%, selera 25%, konteks sesi 20%, kedekatan artis 10%, penemuan 10% dan waktu 5%. Normalisasi ulang bobot bila sinyal tidak tersedia. Jangan mengarang BPM, energi atau karakter audio dari nama pengunggah.
4. Usahakan maksimal dua lagu per artis dalam 10 rekomendasi dan satu karya per 20 rekomendasi lintas kelompok. Saat kandidat minim, perluas ke genre berdekatan lalu longgarkan batas artis lebih dulu. Jangan mengabaikan blokir eksplisit. Jika habis, akhiri secara wajar.
5. Simpan alasan pemilihan yang dapat dijelaskan kepada pendengar. Contohnya “Artis yang sering kamu putar” hanya jika riwayat mendukung.

| Mode | Target awal bila tersedia 10 kandidat yang sesuai |
| --- | --- |
| Senada | Pertahankan karakter sesi dengan paling banyak satu artis yang belum pernah didengar |
| Seimbang | Mode awal. Sisipkan sekitar dua artis baru tanpa mengganggu suasana |
| Eksplorasi | Coba sekitar empat artis baru dengan setidaknya satu karakter musik yang sesuai |

Untuk pengguna baru, tawarkan pilihan artis atau genre yang bisa dilewati. Gunakan lagu aktif dan katalog sebagai dasar sampai riwayat cukup. Kuota eksplorasi berlaku setelah tersedia riwayat. Simpan mode pilihan pengguna secara lokal.

**Lulus jika** pada data uji yang cukup kaya, urutan memenuhi batas pengulangan, eksplorasi meningkat sesuai mode dan pilihan manual tetap utuh. Mesin Kotlin dan Rust harus memenuhi kontrak perilaku yang sama meski daftar kandidat daring berbeda.

## 5. Tahap C · v4.6 · Beranda dan antarmuka

- **Beranda pengguna lama** — Lanjutkan Mendengar, Dibuat untuk Kamu, Karena Kamu Mendengarkan [artis], Temukan Artis Baru, Trending Indonesia dan Global, lalu Radio. Sembunyikan bagian tanpa isi. Tampilkan satu aksi utama yang langsung memutar musik.
- **Beranda pengguna baru** — Tampilkan koleksi siap putar dan pilihan personalisasi opsional. Hindari panel kosong berulang. Muat cache terlebih dahulu dan perbarui setiap bagian secara terpisah.
- **Pemutar** — Pertahankan lirik karaoke dan pengaturan offset. Perbesar artwork dan hierarki judul. Sediakan akses mudah ke Lirik, Berikutnya serta EQ dan Audio. Gunakan logo gelombang EnWave yang ada pada kedua platform, latar gelap, aksen biru–ungu dan warna sampul secukupnya. Pastikan kontras tetap terbaca.
- **Antrean** — Pisahkan pilihan manual dari rekomendasi. Setiap rekomendasi menampilkan alasan dan tombol “Ganti lagu”. Penggantian hanya menyentuh satu baris. Sediakan tombol urungkan untuk tindakan yang bisa membuang pilihan.

Contoh susunan panel Berikutnya dengan data ilustratif

```text
ENWave    Antrean
Sedang diputar       Evaluasi · Hindia
Pilihanmu            Mangu · Fourtwnty

Putar otomatis                       Aktif
  Senada       [Seimbang]       Eksplorasi

Satu Bulan · Bernadya                Ganti
Pop melankolis
Rehat · Kunto Aji                    Ganti
Nuansa reflektif
Sementara · Float                    Ganti
Artis baru untukmu
```

**Lulus jika** mematikan otomatis pada contoh menyisakan Mangu dan menjelaskan kapan pemutaran berhenti. Periksa ponsel lebar 320, 360 dan 412 dp, pembesaran font, tombol dengan sasaran sentuh 48 dp, judul panjang, kondisi offline, status memuat, kosong dan gagal. Di desktop, panel kanan dapat dilipat dan navigasi keyboard tetap berfungsi.

## 6. Tahap D · v4.7 · Performa, audio dan sinkronisasi

- **Pencarian progresif** — Tampilkan hasil lokal segera, tambahkan hasil jaringan saat siap. Batalkan kueri usang dan jangan geser baris yang sedang disentuh. Bedakan koneksi gagal, hasil nihil dan filter terlalu ketat.
- **Audio** — Evaluasi implementasi fade desktop yang sudah ada. Uji normalisasi volume opsional dan crossfade yang dapat dimatikan. Saat nonaktif, pertahankan perilaku gapless. Hindari pemutaran ganda, perubahan volume sistem dan regresi timer, radio, EQ atau audio focus.
- **Pindah perangkat** — Pertahankan ID rekaman, posisi, status jeda dan antrean manual. Uji perpindahan saat lagu yang sama sudah terbuka, seek jarak jauh dan koneksi ulang. Hanya satu perangkat mengeluarkan audio.
- **Wear OS** — Bedakan pembaruan parsial yang tidak membawa pustaka dari daftar kosong yang disengaja. Uji menghapus favorit terakhir, sinkronisasi parsial, pesan terlambat dan koneksi ulang. Tambahkan tes unit untuk penggabungan status jam.

**Tahap E · v5.0 · Eksperimen lanjutan.** Setelah tersedia pembanding kualitas dari tahap B, evaluasi fitur audio seperti tempo dan energi dari sumber yang tersedia secara sah. Bandingkan dengan aturan sederhana untuk kualitas rekomendasi, latensi dan konsumsi daya. Pertimbangkan sinkronisasi preferensi lintas perangkat dengan persetujuan pengguna. Tahap ini merupakan riset lanjutan di luar implementasi A–D.

## 7. Peta kode

Path Android di bawah relatif terhadap `apps/enwave-android/app/src/main/java/com/enwave/music/`.

| Bagian | Titik masuk |
| --- | --- |
| Antrean Android | `ui/screens/SearchScreen.kt`, `ui/EnwaveApp.kt`, `player/PlaybackRepository.kt`, `player/EnwavePlaybackService.kt` |
| Rekomendasi Android | `data/MetadataSanitizer.kt`, `data/MusicApiRepository.kt`, `data/RecommendationEngine.kt`, `data/EnwaveDatabase.kt`, `model/Models.kt` |
| UI Android | `ui/EnwaveViewModel.kt`, `ui/screens/HomeScreen.kt`, `ui/screens/NowPlayingScreen.kt`, `ui/components/CommonComponents.kt`, `ui/theme/Theme.kt` |
| Sinkronisasi ponsel | `data/DesktopSyncClient.kt`, `data/WearSyncBridge.kt` |

Path lain relatif terhadap root repositori.

| Bagian | Titik masuk |
| --- | --- |
| Desktop | `apps/ui/src/main.ts`, `apps/ui/src/styles.css`, `apps/ui/src/audio/playerEngine.ts`, `apps/ui/src/services/syncClient.ts` |
| Rust | `crates/enwave-core/src/{recommendations,online_search,storage}.rs`, `crates/enwave-sync/src/{server,ws_sync}.rs` |
| Jam | `apps/enwave-android/wear/src/main/java/com/enwave/music/wear/WatchSyncRepository.kt` |
| Tema Android | `apps/enwave-android/app/src/main/res/values/themes.xml` |
| Tes | `apps/enwave-android/app/src/test/java/com/enwave/music/EnwaveCoreTests.kt`, `apps/ui/tests/`, modul tes Rust |

## 8. Verifikasi dan ukuran keberhasilan

Dari root proyek, gunakan PowerShell. Gunakan Node yang mendukung pengujian TypeScript proyek, Rust, JDK 17 dan Android SDK sesuai konfigurasi Gradle. Jalankan setiap perintah secara terpisah agar kegagalan tidak tertutup hasil perintah berikutnya.

```powershell
git status --short --branch
if (-not (Test-Path .\node_modules)) { npm ci }
npm run test:ui
npm run build:ui
cargo test --locked --workspace
Push-Location .\apps\enwave-android
try {
    .\gradlew.bat :app:testDebugUnitTest :wear:testDebugUnitTest
    .\gradlew.bat :app:lintDebug :wear:lintDebug
    .\gradlew.bat :app:assembleDebug :wear:assembleDebug
} finally {
    Pop-Location
}
git diff --check
git status --short
```

**Acuan sebelum perubahan.** 9 tes Android, 13 Rust Core, 4 Rust Sync dan 5 utilitas UI lulus. Build UI berhasil. Android lint mencatat 1 error dan 53 peringatan. Wear OS lint mencatat 1 peringatan dan belum memiliki tes unit. Tambahkan tes regresi di atas jumlah awal. Jangan menyatakan tes perangkat lulus tanpa bukti.

| Ukuran | Evaluasi |
| --- | --- |
| Ketepatan pencarian | Bandingkan proporsi judul, artis dan versi yang tepat di posisi pertama pada kumpulan kueri tetap sebelum dan sesudah perubahan. Semua contoh wajib di A2 harus lulus. |
| Skip cepat | Bandingkan proporsi lagu otomatis yang sengaja dilewati sebelum 20 detik dengar. Keluarkan kegagalan teknis dari perhitungan. |
| Pengulangan dan penemuan | Hitung karya berulang dan artis unik dalam jendela 20 lagu otomatis per mode. Pisahkan repeat manual. |
| Kepuasan | Bandingkan proporsi lagu otomatis yang didengar sampai 70%, disukai dan disimpan sebagai tiga ukuran terpisah. |
| Performa | Catat median dan persentil ke-95 dari pencarian ke hasil pertama serta ketukan ke audio mulai. Gunakan perangkat, jaringan, cache dan kueri sebanding. |

Gunakan data sintetis atau data lokal yang diizinkan. Jangan mengirim telemetri pribadi. Bila pembanding belum tersedia, tandai belum diukur. Laporkan hasil tes, tangkapan layar perubahan UI, kegagalan dan risiko yang masih perlu diuji.

## 9. Catatan kemajuan untuk sesi berikutnya

- [x] A1 — Antrean dan pembatalan autoplay
- [x] A2 — Metadata, klasifikasi, duplikat dan cuplikan
- [x] A3 — Desktop, label audio dan lint
- [x] B1 — Pencatatan sesi dengar dan profil selera
- [x] B2 — Pengurutan, variasi dan mode rekomendasi
- [x] C — Beranda, pemutar dan antrean personal
- [x] D — Pencarian progresif, audio, perpindahan perangkat dan Wear OS
- [x] Verifikasi akhir — Tes otomatis, build debug, pemeriksaan visual dan daftar uji fisik

**Titik mulai** Selesai A1–D + Verifikasi akhir & instalasi langsung di HP Android (`10DFBF09M1000E6`, Vivo I2407) dan Xiaomi Watch 2 (`192.168.1.14:5555`). Siap review pengguna sebelum commit/publikasi (tidak ada `git commit`/`git push` otomatis).

| Tahap | File dan perubahan | Tes serta hasil | Kendala dan langkah berikutnya |
| --- | --- | --- | --- |
| Persiapan | PRD berdasarkan audit d2c9df2 | Acuan tercatat di bagian 8 | Mulai A1 |
| A1 | `QueueEngine.kt`, `QueueEngineTests.kt`, `Models.kt`, `EnwaveDatabase.kt`, `PlaybackRepository.kt`, `EnwavePlaybackService.kt`, `SearchScreen.kt`, `EnwaveApp.kt`, `crates/enwave-core/src/models.rs`, `crates/enwave-sync/src/ws_sync.rs`, `apps/ui/src/{types,main,utils/syncLogic}.ts`, `apps/ui/tests/syncLogic.test.js` | UI 6/6 lulus, UI build lulus, Rust Core 13/13 & Sync 5/5 lulus, Android `:app:testDebugUnitTest` 15/15 lulus | Lanjut Tahap A2 |
| A2 | `tests/fixtures/a2_regression_cases.json`, `Models.kt`, `MetadataSanitizer.kt`, `RecommendationEngine.kt`, `MusicApiRepository.kt`, `A2IdentityRegressionTests.kt`, `crates/enwave-core/src/{models,online_search,recommendations}.rs`, `apps/ui/src/{types,main,utils/syncLogic}.ts`, `apps/ui/tests/syncLogic.test.js` | UI 7/7 lulus, UI build lulus, Rust Core 14/14 & Sync 5/5 lulus, Android `:app:testDebugUnitTest` 20/20 lulus; semua 7 kasus wajib A2 dari fixture JSON bersama lulus di Kotlin, Rust, dan TS | Lanjut Tahap A3 |
| A3 | `res/values/themes.xml`, `res/values-v27/themes.xml`, `Models.kt`, `EnwavePlaybackService.kt`, `A2IdentityRegressionTests.kt`, `apps/ui/src/{styles.css,main.ts,audio/playerEngine.ts}` | UI 7/7 & build lulus, `:app:testDebugUnitTest` 21/21 lulus, `:app:lintDebug` 0 error, `:wear:lintDebug` lulus; tidak ada klaim 320 kbps berbasis sumber; pencarian 1 kolom & slider `.volume-wrap` diperbaiki | Lanjut Tahap B1 |
| B1 | `ListeningSessionTracker.kt`, `ListeningSessionTrackerTests.kt`, `Models.kt`, `EnwaveDatabase.kt` (DB v3→v4 inkremental), `EnwavePlaybackService.kt`, `EnwaveViewModel.kt`, `WearSyncBridge.kt`, `crates/enwave-core/src/{models,storage}.rs`, `crates/enwave-sync/src/server.rs` | Android `:app:testDebugUnitTest` 27/27 lulus (8 skenario jam monoton, pause/buffering/seek/handoff/fail, decay); Rust Core 16/16 & Sync 5/5 lulus (suka idempoten, cooldown teknis terpisah, blokir dapat dibatalkan, uji migrasi SQLite v3→v4 aktual) | Lanjut Tahap B2 |
| B2 | `RecommendationEngine.kt`, `MusicApiRepository.kt`, `EnwavePlaybackService.kt`, `B2RecommendationTests.kt`, `crates/enwave-core/src/recommendations.rs`, `crates/enwave-sync/src/server.rs` | Rust Core 17/17 & Sync 5/5 lulus (0 warning), Android `:app:testDebugUnitTest` 30/30 lulus (penggabungan multi-sumber, skor ternormalisasi seragam per permintaan, batas 2/artis dalam 10 & 1/karya dalam 20, target Senada/Seimbang/Eksplorasi, alasan jujur & blokir tetap ketat saat kandidat minim) | Lanjut Tahap C |
| C | `Theme.kt`, `HomeScreen.kt`, `NowPlayingScreen.kt`, `EnwaveViewModel.kt`, `EnwaveApp.kt`, `CommonComponents.kt`, `LibraryAndDetailScreens.kt`, `SearchScreen.kt`, `RecommendationEngine.kt`, `EnwavePlaybackService.kt`, `wear/.../MainActivity.kt`, `apps/ui/src/{styles.css,main.ts,ui/icons.ts,services/syncClient.ts}` | UI 7/7 & `build:ui` lulus; Android `:app:testDebugUnitTest` 30/30 lulus; `:app:lintDebug` & `:wear:lintDebug` 0 error; tema biru–ungu gelap EnWave aktif lintas platform, Beranda personal + onboarding opsional, panel antrean terpisah + alasan + Ganti per baris + urungkan, panel kanan desktop dapat dilipat | Lanjut Tahap D |
| D | `EnwaveViewModel.kt`, `SearchScreen.kt`, `EnwaveApp.kt`, `NowPlayingScreen.kt`, `Models.kt`, `EnwaveDatabase.kt`, `DesktopSyncClient.kt`, `QueueEngine.kt`, `QueueEngineTests.kt`, `EnwavePlaybackService.kt`, `PlaybackRepository.kt`, `WearSyncBridge.kt`, `wear/build.gradle.kts`, `WatchSyncRepository.kt`, `WatchSyncRepositoryTests.kt`, `crates/enwave-sync/src/ws_sync.rs`, `apps/ui/src/{audio/playerEngine.ts,services/syncClient.ts,main.ts}` | UI 7/7 & `build:ui` lulus; Rust Core 17/17 & Sync 6/6 lulus; Android `:app:testDebugUnitTest` 31/31 lulus; Wear OS `:wear:testDebugUnitTest` 4/4 lulus (hapus favorit terakhir, sinkronisasi parsial, pesan terlambat, reconnect) | Lanjut Verifikasi Akhir & Uji Perangkat |
| Verifikasi akhir | Semua perintah Bagian 8 PRD + polish bezel bulat `wear/.../MainActivity.kt` & fallback Play idle `WearSyncBridge.kt` + revisi tema hitam murni monokrom (`#000000`, tanpa ungu) di Android, Wear OS, dan Desktop; arsip APK di `E:\Antigravity\apps-builds\mobile-apk\ENWave\` | `npm run test:ui` 7/7, `npm run build:ui` lulus, `cargo test --locked --workspace` 17 Core + 6 Sync (0 warning), `:app:testDebugUnitTest` 31/31, `:wear:testDebugUnitTest` 4/4, `:app:lintDebug` & `:wear:lintDebug` 0 error, `:app:assembleDebug` & `:wear:assembleDebug` lulus, `:app:assembleRelease` & `:wear:assembleRelease` lulus, `git diff --check` bersih | APK rilis terbaru (tema hitam monokrom) siap dipasang ulang begitu HP dan Xiaomi Watch 2 dihubungkan kembali ke ADB (saat ini keduanya terputus/offline). Tidak dilakukan commit/push. |
