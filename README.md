# Bypass Charging (Samsung Galaxy) — v2.1

A lightweight **Root & No-Root** utility for **Samsung Galaxy** devices that powers the phone directly from a connected wired charger while stopping battery charging—eliminating charging heat, reducing thermal throttling, and preserving long-term battery health.

> **Compatibility Verified:** Tested and confirmed working across **One UI 5.1 through One UI 9**, as well as multiple **AOSP / Custom ROMs** on Samsung hardware.

<p align="center">
  <table>
    <tr>
      <td align="center"><strong>Root Mode</strong></td>
      <td align="center"><strong>No-Root Mode</strong></td>
    </tr>
    <tr>
      <td align="center"><img src="assets/screenshot_root.jpg" alt="Bypass Charging v2.1 Root Mode" width="280" /></td>
      <td align="center"><img src="assets/screenshot_no_root.jpg" alt="Bypass Charging v2.1 No-Root Mode" width="280" /></td>
    </tr>
  </table>
</p>

---

## Key Features

### 1. Root & No-Root Architectures
- **No-Root Mode (Shizuku + Persistent Bridge Helper APK):**
  - Compatible with **non-rooted Samsung Galaxy** devices running One UI.
  - Uses **Shizuku** for a 1-tap setup (or a one-time ADB command) to install a lightweight **bridge Helper APK** (`com.tavataan.bypass.helper`) that acts as a secure bridge between Bypass Charging and Samsung's native `pass_through` system setting—no root required.
  - **Persistent without Shizuku:** Once the bridge Helper APK is installed and activated, it survives reboots and works completely standalone. You can stop or uninstall Shizuku afterwards and Native Bypass Charging continues working.
  - Also supports **Direct Shizuku Mode** (UID 2000) as an alternative executor.
  - Includes **Keep active against Game Booster**, using a `ContentObserver` to automatically reapply `pass_through` if Game Tools resets it when closing a game.

- **Root Mode — Native (USB-PD PPS):**
  - Uses One UI's native `pass_through` setting (managed by `sdhms`) for hardware-level bypass up to 25 W.
  - Automatically manages `Game Tools` (`com.samsung.android.game.gametools`) using zero-overhead in-memory `PackageManager` queries (Binder IPC, ~1 ms) and an ownership flag so bypass stays active outside games and `Game Tools` is always restored to its original state.
  - Real-time hardware status monitoring (`direct_charging_chg_status`: tracks USB-PD PPS voltage step-down until `BYPASS_MODE` is engaged).
  - External override conflict detection (identifies if another background app resets `pass_through` to `0`) with instant background `Game Tools` restoration.
  - Hot deactivation: normal charging resumes immediately without unplugging the USB cable.

- **Root Mode — Kernel (Sysfs):**
  - Writes directly to the `test_mode` (`CHARGING_OFF`) node of the `sec_battery` kernel driver (`/sys/class/power_supply/battery/test_mode`).
  - Works on **both One UI and AOSP / Custom ROMs**, and is compatible with **any wired charger** (with or without USB-PD PPS, up to 15 W on standard chargers).

### 2. Quick Access & Safety Guards
- **Quick Settings (QS) Tile** and **Home Screen Widget** (with dynamic system theme color support).
- **Preferred Shortcut Selector:** On Root devices supporting both methods, choose whether the QS Tile and Widget control **Native Mode** or **Kernel Mode**.
- **Built-in Safety & Auto-Reset:**
  - Requires a connected wired charger and a **20% minimum battery threshold** to activate.
  - **Automatic reset** when unplugging the USB cable or rebooting the device (`ACTION_POWER_DISCONNECTED` / `ACTION_BOOT_COMPLETED`).

### 3. Ergonomics & Performance
- **One UI 8 Design Language:** Adaptive Light/Dark theme, multi-DPI layout resilience, and halation-free AMOLED luminance hierarchy.
- **Adaptive Day/Night App Icon:** Automatically inverts icon colors based on the system Light/Dark theme.
- **Minimal Footprint:** Persistent Root Shell (`su -mm`) or standalone `targetSdk 22` bridge Helper APK with zero polling overhead.
- **Full Localization:** English (`en`), Spanish (`es`), and Portuguese (`pt`).

---

## Requirements

- **Samsung Galaxy** device running **Android 13 (API 33)** or newer (`arm64-v8a`), on **One UI (5.1 – 9)** or **AOSP** (Root required for AOSP/Kernel Mode).
- **Root Mode:** Root Access (KernelSU, Magisk, or APatch).
- **No-Root Mode:** **Shizuku** (only needed once for the 1-tap Helper APK installation, or a one-time ADB command).
- For **Native Mode (Root or No-Root):** A wired **USB-PD PPS** charger (25 W or higher recommended).
- For **Kernel Mode (Root):** Any wired USB charger (PPS not required).

---

## Building from Source

1. Clone the repository:
   ```bash
   git clone https://github.com/TAVATAAN/Bypass-Charging.git
   cd Bypass-Charging
   ```
2. Configure your Android SDK path and optional release signing credentials in `local.properties` (git-ignored) or environment variables:
   ```properties
   sdk.dir=/path/to/android-sdk
   SIGNING_STORE_FILE=mi_app.jks
   SIGNING_STORE_PASSWORD=your_password
   SIGNING_KEY_ALIAS=your_alias
   SIGNING_KEY_PASSWORD=your_password
   ```
3. Assemble the Release APK (builds `:passthrough-helper` and embeds it inside `:app`):
   ```bash
   ./gradlew :passthrough-helper:assembleRelease :app:assembleRelease
   ```
   The R8-optimized APK will be generated at `app/build/outputs/apk/release/BypassCharging_v2.1_release.apk`.
