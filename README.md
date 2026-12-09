# OmniBackup

Self-hosted, zero-compression automatic photo & video backup from Android to your own VPS or home NAS.

## Features

- **Automatic New Media Detection**: Uses Android WorkManager `MediaStore` content URI triggers + periodic sync to detect and back up new photos and videos automatically as they appear.
- **Zero Re-Uploads (SHA-256 Deduplication)**: Fingerprints media locally (cached in Room DB) and batch-verifies against the server before uploading. Never re-uploads files that are already backed up.
- **Resumable Chunked Uploads**: Uploads files in configurable chunks (default 1 MB) with `Upload-Offset` tracking and automatic offset conflict recovery. If WiFi drops, the app closes, or the phone reboots halfway through a 4K video, it resumes from the exact byte offset on disk.
- **WhatsApp Media & App Folders**: Discovers Camera, Pictures, Movies, Screenshots, Telegram, and WhatsApp Media (`Android/media/com.whatsapp/WhatsApp/Media` & `WhatsApp/Media`). Optionally grant *All Files Access* in Settings to also include hidden/Sent `.nomedia` WhatsApp folders.
- **Smart Default Constraints + Manual Override**: Defaults to **WiFi only + while charging**, with a one-tap **Upload Now** button that overrides constraints immediately.
- **Browseable Gallery**: Visual thumbnail grid (photos + video previews) with status badges (`Backed Up`, `Pending`, `Uploading`, `Failed`), folder filters, resume progress bars, and single-file inspection/retry.
- **Persistent Activity Log**: Chronological log of scans, deduplicated skips, resumed transfers, completed uploads, and errors.
- **Tiny Zero-Dependency Server**: Single-binary Go HTTP server that preserves original folder structure, original filenames, full original quality, and file modification timestamps (`mtime`).

---

## 1. Running the Server (VPS or Home NAS)

### Option A: Docker Compose (Recommended)
```bash
cd server
# Edit OMNIBACKUP_API_KEY and volume mount in docker-compose.yml
docker compose up -d
```

### Option B: Single Static Binary
Download `omnibackup-server-linux-amd64` (or `arm64`/`armv7`) from GitHub Actions artifacts, then run:
```bash
export OMNIBACKUP_API_KEY="your-long-random-secret"
export OMNIBACKUP_DATA_DIR="/srv/omnibackup"
./omnibackup-server-linux-amd64 -addr :8090
```
A `systemd` unit file is also provided at `server/omnibackup.service`.

> **Tip**: Put the server behind Caddy/Nginx with HTTPS on a VPS, or access it privately over Tailscale / WireGuard / LAN.

### Server Storage Layout
```text
<OMNIBACKUP_DATA_DIR>/
├── media/
│   ├── DCIM/Camera/IMG_20261209_120000.jpg
│   └── Android/media/com.whatsapp/WhatsApp/Media/WhatsApp Images/IMG-20261209-WA0001.jpg
└── .omnibackup/
    ├── index.json        # SHA-256 deduplication index
    └── uploads/          # Active resumable .part files & session metadata
```

---

## 2. Building & Installing the Android App (GitHub Actions)

All APKs (Debug and Release) are built automatically in **GitHub Actions** via `.github/workflows/android-build.yml`:

1. Open the **Actions** tab in this repository and select **Android APK Build**.
2. Download `OmniBackup-debug-apk` (for testing) or `OmniBackup-release-apk` (for production) from the workflow run artifacts.
3. To sign production Release APKs with your own keystore, add these repository secrets in GitHub Settings → Secrets and variables → Actions:
   - `ANDROID_KEYSTORE_BASE64`
   - `ANDROID_KEYSTORE_PASSWORD`
   - `ANDROID_KEY_ALIAS`
   - `ANDROID_KEY_PASSWORD`
4. Push a git tag like `v1.0.0` to automatically create a GitHub Release with the APKs attached.
