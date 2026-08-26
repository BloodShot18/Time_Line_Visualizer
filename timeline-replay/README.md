# 🗺️ Timeline Replay

**Turn your Google Timeline export into a cinematic travel movie — right on your phone.**

Timeline Replay is a tiny, privacy-first Android app. You feed it the `.json` file that Google saves of
where you have been (from Google Takeout or the newer on-device Timeline export). The app parses it,
renders an aesthetic animated map of your journeys — glowing route, comet head, date ticker, stats —
and encodes everything into a real **MP4 video** you can save to your gallery and share anywhere.

No account, no server, no tracking: **everything happens on your device.**

---

## ✨ Features

- 📂 Parses every known Google Timeline JSON flavour:
  `Records.json`, `Locations.json`, `Timeline.json` (semantic segments), legacy `Location History.json`,
  and generic lat/lng dumps.
- 🎥 Renders a real `.mp4` (720×1280, H.264 via `MediaCodec`) with animated route drawing,
  distance counter, date chips, title & outro cards.
- 💾 One tap to save the movie to `Movies/Timeline Replay` in your gallery.
- 🧪 Built-in **demo journey** so you can see the result before exporting anything.
- 🔒 100% offline parsing + rendering. Nothing leaves the phone.

---

## 📲 Download & install

1. Go to this repo's **[Releases](../../releases)** page.
2. Download the newest `Timeline-Replay.apk`.
3. Open it on any **Android 8.0+** phone. If prompted, allow *install from unknown sources*.
4. Done — no permissions beyond storage are requested, and only when you press *Save* on older devices.

> Don't want to wait? Pushing any commit to `main` makes GitHub Actions build a fresh APK automatically
> (see `.github/workflows/build-apk.yml`). The artifact appears under the run, and a public Release is
> created with the APK attached.

---

## 🧭 How to get your Google Timeline .json

### Option A — Quick export from Google Maps (newest method)

1. Open the **Google Maps** app on iPhone or Android.
2. Tap your **profile picture** → **Your Timeline**.
3. Open the menu (**⋮**) and choose **Export your timeline** / **Download**.
4. Save the exported `.json` file where you can find it (e.g. Downloads).
5. If it arrives as a `.zip`, unzip it first.

### Option B — Classic route: Google Takeout

1. Visit **[takeout.google.com](https://takeout.google.com)** and sign in with your Google account.
2. Click **Deselect all**, then tick only **Location History (Maps)**.
3. Click **Next step** → **Create export** and wait for the email (usually minutes to a few hours).
4. Download the `.zip` and unzip it.
5. Look inside the **Location History (Maps)** folder for:
   - `Records.json` or `Locations.json` (new exports), or
   - `Location History.json` (older multi-year exports).

> ⚠️ Very old exports can be multiple gigabytes. Timeline Replay reads up to ~96 MB of them
> (that's usually years of data) and tells you when trimming happened.

---

## ▶️ Using the app

1. **Choose my Timeline .json** → pick the file from step above.
2. Wait ~20–60 s while scenes are composed and frames are encoded (progress shown live).
3. Watch the preview, then hit **💾 Save to gallery**.
4. Your clip lands in **Gallery → Movies → Timeline Replay** (`Movies/Timeline Replay/`),
   ready for WhatsApp, Instagram, Reels, Shorts…

Tap **✨ Try the demo journey** any time to render a sample round-the-world trip.

---

## 🔐 Privacy

- The selected file is read via the system file picker; the app never requests broad storage access.
- Parsing, rendering and encoding all happen locally with `MediaCodec`.
- No internet permission exists at all in the manifest. Nothing can leave your device.

---

## 🛠️ Building from source

Requirements: **JDK 17** and **Gradle 8.7+** (no Android SDK needed locally if you let CI build).

```bash
git clone <your-fork-url>
cd timeline-replay
gradle assembleDebug     # debug APK: app/build/outputs/apk/debug/
```

Or simply push to GitHub — the included workflow installs the SDK, Gradle 8.7 and JDK 17,
builds a signed release APK, uploads it as an artifact and attaches it to an auto-created Release.

### Advanced: bring your own keystore

Each CI build signs with a freshly generated throwaway key (zero-setup, but updating an installed
build requires uninstall first). For stable signatures, create your own keystore and set repository
secrets `RELEASE_STORE_FILE_B64` (base64 of the `.keystore`), plus `RELEASE_STORE_PASSWORD`,
`RELEASE_KEY_ALIAS`, `RELEASE_KEY_PASSWORD`; then decode it in the workflow before the build step and
export the same environment variables used there.

---

## 🧱 Tech notes

| Piece         | Choice                                                        |
|---------------|---------------------------------------------------------------|
| Language/UI   | Kotlin, single Activity, hand-styled views                    |
| Projection    | Web-Mercator fit-to-frame with adaptive graticule             |
| Rendering     | `Canvas` scene renderer (glow route, markers, HUD, cards)     |
| Video encode  | `MediaCodec` H.264 + `MediaMuxer`, ARGB→YUV420 image input    |
| Min SDK       | 26 (Android 8.0) · Target SDK 34                              |
| Dependencies  | `androidx.appcompat`, `androidx.core` — nothing else heavy    |

*Not affiliated with Google. Timeline data belongs to you; this tool just helps you look at it.* 🌍

Licensed under the [MIT License](LICENSE).
