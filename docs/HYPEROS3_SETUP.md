# Redmi Note 14 Pro+ 5G (HyperOS 3 / Android 16) Setup Guide

1. **Install APK**: Install the built APK (`app-debug.apk` or signed release APK) on your phone.
2. **Unlock Restricted Settings (Android 13–16 sideload fix)**:
   - Open **Settings → Apps → Manage apps → AegisDive → ⋮ (top right) → Allow restricted settings** and confirm PIN/biometrics.
3. **Enable Accessibility Service**:
   - Open **Settings → Additional settings → Accessibility → Downloaded apps → AegisDive Controls → Turn ON**.
4. **Display Over Other Apps & Background Pop-ups**:
   - Open **App info → Other permissions → Enable "Display pop-up windows while running in the background"** and **Display over other apps**.
5. **Prevent HyperOS 3 Background Killing**:
   - **Battery saver → No restrictions**.
   - **App permissions → Background autostart → ON** AND **Security app → Permissions → Background autostart → ON** (HyperOS treats these separately!).
   - Open **Recents**, long-press **AegisDive**, tap the **Lock** icon.
6. **Add Quick Settings Tile**:
   - Swipe down Control Center → **Edit** → add **AegisDive** tile for one-swipe ON/OFF.
7. **Configure API Key**:
   - Open **AegisDive → Shield tab (right icon) → BYO Gemini API Key**, paste your free Google AI Studio key, tap **Save**, and review the Free Tier Privacy Notice.
