# EnWave

[![CI](https://github.com/EdvanVPRoject/enwave/actions/workflows/ci.yml/badge.svg)](https://github.com/EdvanVPRoject/enwave/actions/workflows/ci.yml)
[![License](https://img.shields.io/badge/License-Apache_2.0-blue.svg)](./LICENSE)
![Rust](https://img.shields.io/badge/Rust-2021-orange.svg)
![TypeScript](https://img.shields.io/badge/TypeScript-Vite-3178C6.svg)
![Tauri](https://img.shields.io/badge/Desktop-Tauri_v2-24C8D8.svg)
![Android](https://img.shields.io/badge/Android-Jetpack_Compose-3DDC84.svg)
![Wear OS](https://img.shields.io/badge/Wear_OS-Compose-FFFFFF.svg)

**EnWave** is a cross-platform music player and local-network sync monorepo built with **Rust**, **TypeScript/Vite**, **Tauri v2**, native **Android (Kotlin + Jetpack Compose + Media3 ExoPlayer)**, and a **Wear OS** companion app for Bluetooth watch control.

---

## Features

- **Pure-Black Monochrome UI**: High-contrast `#000000` / `#101010` / `#FAFAFA` palette across Desktop, Android, and Wear OS with reduced-motion support and zero continuous decorative animations.
- **Cross-Platform Playback & Audio Engine**:
  - True dual-source crossfade (`0–12 s`, default `0 s` gapless) on Android (dual ExoPlayer) and Desktop (dual-deck Web Audio API), with safe cancellation on seek, pause, skip, error, audio focus loss, and handoff.
  - Headroom-safe loudness normalization using ReplayGain/R128 tags or local audio measurements (peak ceiling `<= 0.98`, honest `0.0 dB` fallback when unmeasured).
  - Separate display of source stream format vs. output device format, plus per-output EQ preset storage.
- **Now Playing Modes**: Persistent `Classic`, `Lyrics` (with synced LRC, manual-scroll recovery, and explicit unsynced/live states), and `Focus` modes without restarting playback or mutating the queue.
- **Smart & Flow Shuffle + Wave/Radio**:
  - `Smart` shuffle spreads artists while preserving manual queue pins and restoring collection order without resurrecting removed entries.
  - `Flow` shuffle orders tracks by verified tempo (BPM) and energy from embedded tags or off-UI local PCM WAV analysis (with honest fallback to `Smart` when unavailable).
  - `Wave`, Track Radio, and Artist Radio sessions with bounded, network-aware audio prefetching.
- **EnWave Recall (Local-Only Analytics)**: 7-day, 30-day, and current-month listening statistics computed locally from active listening intervals in the device time zone, with pause recording and confirmed clear controls that leave favorites, playlists, and downloads untouched.
- **Two-Phase LAN Sync & Wear OS Companion**:
  - Local HTTP + WebSocket sync server (`enwave-sync`) with QR pairing, prepare-before-release handoff (`PrepareHandoff` / `CommitHandoff` / `AbortHandoff`), monotonic `state_seq` stale-message rejection, and local file-path sanitization.
  - Wear OS companion app (`apps/enwave-android/wear`) synchronized over Bluetooth Wearable Data Layer with partial-update safety, reconnect handling, and command deduplication.
- **Resilience & Portable Backups**:
  - Offline-first local search, bounded temporary LRU cache (`Clear Cache` never deletes explicit offline downloads), and bounded multi-source audio fallback.
  - Versioned JSON library backup (`schemaVersion = 1`) for playlists (preserving intentional duplicate entries), favorites, and portable preferences — stripping API keys, tokens, signed URLs, and private local paths inside an idempotent SQLite transaction.

> **Platform Note**: On Desktop, YouTube playback uses an isolated iframe, so Web Audio EQ, normalization, and dual-deck crossfade apply only to direct audio sources (Audius, Archive FLAC, Radio, and Offline).

---

## Monorepo Structure

```text
enwave/
├── apps/
│   ├── ui/               # Vite + TypeScript frontend (views, controllers, Web Audio engine)
│   ├── enwave-app/       # Tauri v2 desktop wrapper
│   └── enwave-android/
│       ├── app/          # Native Android app (Kotlin, Jetpack Compose, Media3 ExoPlayer)
│       └── wear/         # Wear OS companion app (Bluetooth Data Layer sync)
├── crates/
│   ├── enwave-core/      # Core Rust library (audio, Recall, SQLite storage, search, recs)
│   └── enwave-sync/      # Axum HTTP & WebSocket LAN sync server
├── tests/fixtures/       # Shared cross-platform deterministic regression fixtures
├── docs/                 # Planning & continuation specs (PRD, PRD-LANJUTAN, prompts)
├── .github/workflows/    # GitHub Actions CI (UI, Rust, Android & Wear OS)
├── Cargo.toml            # Rust workspace configuration
├── package.json          # npm workspace & scripts
├── LICENSE               # Apache License 2.0
└── NOTICE                # Author attribution notice
```

---

## Getting Started

### Prerequisites

- **Node.js** 20+ and **npm**
- **Rust** toolchain (`cargo`, `rustc`) — on Linux install `libasound2-dev pkg-config`
- **Android Studio / JDK 17** (for building `apps/enwave-android` `:app` and `:wear`)

### Install Dependencies

```bash
npm install
```

### Development & Verification Commands

| Task | Command |
| :--- | :--- |
| Run Rust sync server | `npm run dev:server` |
| Run Web UI (port 5175) | `npm run dev:ui` |
| Run Desktop app (Tauri) | `npm run dev:desktop` |
| Build Web UI | `npm run build:ui` |
| Build Desktop app | `npm run build:desktop` |
| Run UI unit tests | `npm run test:ui` |
| Run Rust workspace tests | `cargo test --locked --workspace` |

### Native Android & Wear OS (`apps/enwave-android`)

```bash
cd apps/enwave-android
./gradlew :app:testDebugUnitTest :wear:testDebugUnitTest
./gradlew :app:lintDebug :wear:lintDebug
./gradlew :app:assembleDebug :wear:assembleDebug
```

For signed release builds (required so `:app` and `:wear` share the same certificate for Bluetooth Data Layer sync), set these environment variables without committing keystores or passwords:

- `ENWAVE_KEYSTORE_PATH`
- `ENWAVE_KEYSTORE_PASSWORD`
- `ENWAVE_KEY_ALIAS`
- `ENWAVE_KEY_PASSWORD`

---

## License & Attribution

Copyright 2026 **EdvanVPRoject**.

This project is licensed under the **Apache License, Version 2.0** — see the [LICENSE](./LICENSE) and [NOTICE](./NOTICE) files for details.

You are free to use, modify, and redistribute this project (including for commercial purposes), **provided that**:
1. You include a copy of the [LICENSE](./LICENSE) and [NOTICE](./NOTICE) files.
2. You retain clear attribution to the original author (**EdvanVPRoject**).
3. You clearly state any significant changes made to modified files.
