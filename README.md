# BYD Maps Patches

Google Maps-only Morphe patch bundle for **Android Auto** that displays your BYD's live state of charge and estimated arrival battery (`86% → 11%`) from [byd-open-remote](https://github.com/kennyric/byd-open-remote), while keeping Google Maps' **Material You** design.

Forked from [nl-morphe-patches](https://gitlab.com/johninnld/nl-morphe-patches) and narrowed down to **Google Maps only** (GPL-3.0).

---

## Quick Start: Add Repo to Morphe

### Option 1 — Morphe Manager (on Android)
1. Install **[Morphe Manager](https://morphe.software/)**.
2. Add this repository as a patch source (either method):
   - **One-tap**: Open `https://morphe.software/add-source?github=kennyric/byd-maps-patches` on your phone.
   - **Manual**: Switch to the **Sources** tab, tap **`+`**, and paste:
     ```
     https://github.com/kennyric/byd-maps-patches
     ```
3. Select **Google Maps** in Morphe Manager and follow its prompt to fetch the matching original app.
   Morphe knows this bundle is pinned to **Google Maps `26.44.06.1006895251`** (versionCode `1068856906`, `minSdk 29`) and guides you to that exact build, so you do not need to hunt for it on APKMirror yourself.
4. Tap **Patch** and keep the defaults — the BYD battery and Android Auto patches are already selected.
5. Before installing, open Morphe Manager **Settings → Installation** and set it to **Install as Play Store**, then tap **Install** directly in Morphe Manager — see [Android Auto setup](#android-auto--byd-open-remote-setup). A normal install works on the phone, but Android Auto only lists navigation apps installed as if from Google Play.

### Option 2 — Morphe Desktop CLI (on PC)
Download the latest `patches-*.mpp` from [Releases](https://github.com/kennyric/byd-maps-patches/releases/latest) and run:
```bash
java -jar morphe-desktop-2.2.0-all.jar patch \
  -p patches-1.93.0.mpp \
  -o maps-byd.apk \
  GoogleMaps_26.44.06.apk
```

---

## Android Auto & BYD Open Remote Setup

1. **Install [BYD Open Remote](https://github.com/kennyric/byd-open-remote/releases/latest) (`≥ 1.1.0`)** on your phone and sign in with your BYD account.
   - If you patched with `Add microG-RE support`, set BYD Open Remote's target package to `org.ungoogled.android.apps.maps.microg`. Otherwise leave the default `org.ungoogled.android.apps.maps`.
2. **Set Morphe Manager to install as Play Store:** open Morphe Manager **Settings → Installation**, enable **Install as Play Store**, and install the patched Maps APK directly from Morphe Manager (no KingInstaller or external installer needed).
   - **Why this matters:** Android Auto only lists navigation apps installed as if from Google Play. Setting **Install as Play Store** records `com.android.vending` as the installer; a normal install records a regular package installer, so Maps stays hidden in Android Auto.
   - ADB alternative (CLI builds): `adb install -i com.android.vending -r maps-byd.apk`
3. On the phone, open **Settings → Android Auto → Customize launcher** and enable **Ungoogled Maps**. If it is still missing, force-stop `com.google.android.projection.gearhead` or reconnect the phone.
4. With **Install as Play Store** enabled in Morphe Manager, future patched updates installed through Morphe Manager automatically keep the Play Store installer record.

### Already patched and installed?

If the patched app already runs on the phone but never appears in Android Auto, reinstall it with Morphe Manager's **Install as Play Store** setting enabled. You do not need to unpatch or start over:

1. Open Morphe Manager **Settings → Installation** and set it to **Install as Play Store**.
2. Reinstall/update using your patched APK (if you no longer have it, patch the same original Google Maps version again in Morphe — with the same Morphe signing key, it installs over the existing app as an update).
3. If Android reports a signature conflict, the installed copy was signed with a different key. Uninstall that copy first (this deletes its app data), then install the patched APK again from Morphe Manager.

---

## How the BYD Battery Pill Works

- **Dynamic Day/Night pill**: During active navigation on Android Auto, a rounded Material pill sits above the bottom-left ETA card (`current% → arrival%`), automatically adapting to Day (frosted white) and Night (dark slate) with green (`≥ 30%`), amber (`15–29%`), and red (`< 15%`) SoC text.
- **Freshness**: Data older than 15 minutes is hidden automatically so stale readings are never shown.
- **Diagnostics**:
  ```bash
  adb logcat -s BydTelemetry BydVehicle
  ```

---

## Support

**BYD Maps Patches** is free and open-source. If this patch bundle makes your drive easier, you can support ongoing development:

[![Sponsor on Ko-fi](https://img.shields.io/badge/Ko--fi-Support_Project-00658E?style=for-the-badge&logo=kofi&logoColor=white)](https://ko-fi.com/kenny40049)

### QRIS

<img src="docs/qris_support.jpg" alt="QRIS" width="240"/>

---

## License

GPL-3.0 — see [LICENSE](LICENSE). Upstream Android Auto navigation adapter and base Maps patches by [johninnl / nl-morphe-patches](https://gitlab.com/johninnld/nl-morphe-patches).
