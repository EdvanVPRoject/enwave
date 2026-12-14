# EnWave

[![License](https://img.shields.io/badge/License-Apache_2.0-blue.svg)](./LICENSE)
![Rust](https://img.shields.io/badge/Rust-2021-orange.svg)
![TypeScript](https://img.shields.io/badge/TypeScript-Vite-3178C6.svg)
![Tauri](https://img.shields.io/badge/Desktop-Tauri_v2-24C8D8.svg)
![Android](https://img.shields.io/badge/Android-Jetpack_Compose-3DDC84.svg)

**EnWave** is a cross-platform music player and local-network sync monorepo built with **Rust**, **TypeScript/Vite**, **Tauri v2**, and native **Android (Kotlin + Jetpack Compose + Media3 ExoPlayer)**.

---

## Features

- **Cross-Platform Playback**: Desktop app (Tauri v2 + Vite UI) and native Android app (Jetpack Compose + Media3 ExoPlayer).
- **Rust Audio & Sync Core**:
  - `enwave-core`: Audio engine (`symphonia`, `rodio`), SQLite storage (`rusqlite`), offline downloader, online search, and recommendation engine.
  - `enwave-sync`: Axum HTTP + WebSocket sync server with LAN discovery & QR pairing.
- **Native Android Experience**:
  - Gapless background playback via Media3 ExoPlayer.
  - Lyrics parser, offline downloads, metadata sanitization, recommendations, and desktop sync client.

---

## Monorepo Structure

```text
enwave/
├── apps/
│   ├── ui/               # Vite + TypeScript web frontend
│   ├── enwave-app/       # Tauri v2 desktop wrapper
│   └── enwave-android/   # Native Android app (Kotlin, Jetpack Compose, Media3)
├── crates/
│   ├── enwave-core/      # Core Rust library (audio, storage, search, downloader)
│   └── enwave-sync/      # Axum HTTP & WebSocket sync server
├── Cargo.toml            # Rust workspace configuration
├── package.json          # npm workspace & scripts
├── LICENSE               # Apache License 2.0
└── NOTICE                # Author attribution notice
```

---

## Getting Started

### Prerequisites

- **Node.js** 18+ and **npm**
- **Rust** toolchain (`cargo`, `rustc`)
- **Android Studio / JDK 17** (for building `apps/enwave-android`)

### Install Dependencies

```bash
npm install
```

### Development Commands

| Task | Command |
| :--- | :--- |
| Run Rust sync server | `npm run dev:server` |
| Run Web UI (port 5175) | `npm run dev:ui` |
| Run Desktop app (Tauri) | `npm run dev:desktop` |
| Build Web UI | `npm run build:ui` |
| Build Desktop app | `npm run build:desktop` |
| Run UI tests | `npm run test:ui` |
| Run Rust workspace tests | `npm run test:rust` |

### Building Native Android (`apps/enwave-android`)

```bash
cd apps/enwave-android
./gradlew assembleDebug
```

For signed release builds, set the following environment variables (do not commit keystores or passwords):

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
