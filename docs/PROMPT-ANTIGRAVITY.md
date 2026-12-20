# Dua prompt untuk Antigravity

Buka folder `E:\Antigravity\projek\apps\enwave`. Tempel blok pertama. Setelah A6 terisi, buka percakapan baru di folder yang sama dan tempel blok kedua. Jika satu sesi terputus, kirim ulang prompt sesi tersebut. Tabel kemajuan menjadi titik lanjut.

## Prompt 1 — Beranda, pemulihan dan rekomendasi

```text
Kerjakan proyek EnWave di E:\Antigravity\projek\apps\enwave. Baca PRD-LANJUTAN.md bagian kontrak, acuan, Sesi 1, verifikasi dan catatan kemajuan. PRD.md lama hanya riwayat. Pertahankan tema hitam monokrom dan semua perubahan lokal termasuk file untracked.

Eksekusi A1–A6 saja. Mulai dengan git status --short, git diff --stat dan pemeriksaan kode aktual. Petakan tiap ID ke fungsi, pemanggil dan tes nyata. Jika sudah ada, verifikasi lalu lengkapi selisihnya. Jika pekerjaan pernah dimulai, lanjutkan dari catatan yang belum selesai. Jangan berhenti pada rencana.

Kerjakan berurutan dalam perubahan kecil. Untuk setiap ID, implementasikan, uji, perbaiki regresi dan perbarui barisnya di PRD-LANJUTAN.md dengan file, perintah, hasil aktual dan sisa pekerjaan. Jangan mengarang API, data, hasil tes atau kemampuan perangkat. Gunakan fixture deterministik dan database sementara. Bila terhambat, catat bukti dan lanjutkan bagian independen.

Pada A6 jalankan verifikasi bersama dan isi Handoff sesi 1 → 2 dengan kontrak aktual, migrasi, fixture, dukungan audio, kendala dan titik lanjut. Laporkan hasil per ID. Berhenti setelah A6. Jangan mengerjakan B1–B6, melakukan commit, push, instalasi perangkat atau publikasi.
```

## Prompt 2 — Pemutar, audio, Recall dan integrasi

```text
Kerjakan proyek EnWave di E:\Antigravity\projek\apps\enwave. Baca PRD-LANJUTAN.md bagian kontrak, acuan, Handoff sesi 1 → 2, tabel kemajuan, Sesi 2 dan verifikasi. Pertahankan tema hitam monokrom dan perubahan lokal termasuk file untracked. PRD.md lama hanya riwayat.

Periksa git status --short, git diff --stat dan cocokkan catatan A6 dengan kode serta tes aktual. Jangan anggap sesi 1 selesai hanya karena checklist. Jika ada dependensi yang kurang, kerjakan perbaikan minimum yang dibutuhkan, catat selisihnya dan lanjutkan pekerjaan independen. Hindari mengulang sesi 1.

Eksekusi B1–B6 berurutan. Implementasikan, uji dan perbarui tabel setelah tiap ID. Gunakan jalur pemutar aktif dan sumber data sebenarnya. Bedakan fade satu sumber dari crossfade dua sumber. Jangan mengarang bitrate, BPM, genre, statistik historis, hasil uji dengar atau pengukuran perangkat. Jika dukungan terbatas, jalankan fallback sesuai PRD dan nyatakan keterbatasannya.

Jalankan verifikasi bersama, tes regresi A1–A5 dan skenario B1–B6 pada platform yang tersedia. Isi Laporan akhir sesi 2 di PRD-LANJUTAN.md dengan bukti, masalah tersisa dan uji fisik yang masih diperlukan. Jangan berhenti pada rencana. Jangan melakukan commit, push, instalasi perangkat atau publikasi.
```
