# OpenCode Mobile Pro

Aplikasi Android unofficial untuk mengendalikan OpenCode server dari HP, terinspirasi dari alur pairing app resmi OpenCode Mobile dan kelengkapan fitur client seperti OC Remote.

> Project komunitas / tidak berafiliasi dengan OpenCode, Anomaly Innovations, atau crim50n.

## Fitur utama

- Pairing ke OpenCode server:
  - Paste link/kode dari `opencode pair --remote`
  - Deep link `opencode://pair`
  - Manual: nama server, URL, username, dan password/token
  - Multi-server profile
- Chat dengan OpenCode server (V1 & V2):
  - Streaming SSE
  - Pilihan agent/model/provider
  - Steer/queue prompt saat agent sibuk
  - Permission approval dari UI dan notification
  - Fork, archive, compact, undo/revert, diff, export session
  - Sub-agent drawer
  - Voice dictation dan attach file
- Session & file management:
  - List/search session
  - File browser server + edit + conflict warning
  - Dashboard pemakaian token/biaya
- Dua terminal:
  - **Terminal VPS/Remote**: PTY server OpenCode via WebSocket
  - **Terminal Lokal**: shell lokal di dalam APK via JNI PTY (`openpty/fork/exec sh`) dengan fallback `ProcessBuilder`
  - Extra keys bar (ESC/TAB/CTRL/ALT, dll.) dan tema terminal

## Build APK via GitHub Actions (direkomendasikan)

Karena Android SDK/NDK resmi berbasis x86_64, build paling aman dilakukan di GitHub Actions atau Android Studio di PC/laptop — bukan di Termux ARM.

1. Buat repository GitHub baru (private boleh).
2. Push project ini:

```bash
cd /data/data/com.termux/files/home/oc-mobile
git remote add origin https://github.com/<username>/<repo>.git
git push -u origin main
```

3. Buka tab **Actions** → workflow **Build APK**.
4. Setelah selesai, download artifact `oc-mobile-debug-apk` → di dalamnya ada APK debug.
5. Install APK-nya di HP.

## Build lokal (opsional)

Butuh:
- JDK 17
- Android SDK Platform 35 + Build-Tools 35
- NDK 27
- CMake 3.22.1

```bash
chmod +x gradlew
./gradlew :app:assembleDebug
```

Hasil APK:
`app/build/outputs/apk/debug/app-debug.apk`

## Pairing ke server

Di komputer/VPS yang menjalankan project kamu:

```bash
opencode pair --remote
```

Atau untuk akses LAN:

```bash
opencode service set hostname 0.0.0.0
opencode pair
```

Lalu paste hasilnya ke aplikasi → **Setelan → Pairing** (atau scan QR bila scanner tersedia), atau isi manual URL + username + password/token server.

> Jangan expose OpenCode server tanpa auth ke internet publik. Gunakan password/token dan jaringan/VPN terpercaya.

## Structure

- `app/src/main/java/ai/opencode/mobilepro/data/` — model, Room cache, encrypted server store, REST/SSE/pairing client
- `app/src/main/java/ai/opencode/mobilepro/ui/` — Compose UI (Chat, Sessions, Files, Dashboard, Settings, Terminal tab)
- `app/src/main/java/ai/opencode/mobilepro/terminal/` — Local PTY, Remote PTY/WebSocket, terminal emulator rendering, extra keys
- `app/src/main/cpp/` — JNI bridge PTY (`pty_bridge.c`, CMake)

## Lisensi / atribusi

UI/ride dibuat terinspirasi dari pengalaman memakai OpenCode Mobile (Play Store) dan OC Remote. OC Remote berlisensi MIT — jika mengambil bagian kode dari sana, sertakan atribusi lisensi MIT dan jangan menggunakan nama/logo OC Remote untuk distribusi ini.
