# Privacy Policy — TVBrowser (`com.samchiennet`)

Last updated: 2026-11-29

## Overview
TVBrowser is a lightweight Android TV web and video browser. Your privacy is important to us: **TVBrowser does not collect, transmit, sell, or share any personal data with the developer or third-party analytics/advertising servers.**

## Data Stored Locally on Your Device
All user data created while using TVBrowser stays strictly on your Android TV device:

1. **Bookmarks**
   - Saved site titles and URLs are stored locally in Android `SharedPreferences` on your device and are never uploaded externally.
2. **Saved Login Credentials (Optional)**
   - Only when you explicitly choose **"記住" (Remember)** in the save-password prompt, your username and password for that host are encrypted locally using **AndroidKeyStore AES-256-GCM** and stored in local `SharedPreferences`.
   - Passwords are never logged, never transmitted to any developer server, and are only auto-filled locally into the matching website host when you visit it.
3. **Web Browsing & Video Playback**
   - Web pages, cookies, and video streams you visit are fetched directly between your device and the websites you choose to open.
   - TVBrowser includes a built-in ad/tracker host filter to block known intrusive ad/P2P domains locally on-device.
4. **Local QR URL Input Server**
   - When you open the QR code URL input dialog, TVBrowser starts a temporary HTTP server on your **local Wi-Fi/LAN only** so your phone can send a URL directly to your TV. No external relay server is used.

## Permissions Used
- `INTERNET` / `ACCESS_NETWORK_STATE` / `ACCESS_WIFI_STATE`: Required to load web pages, stream video, and display your local LAN IP for the QR URL input feature.
- `WAKE_LOCK`: Used during fullscreen video playback to prevent network/playback interruption.

## Data Deletion
You can clear all locally stored bookmarks, saved passwords, cookies, and browsing cache at any time via **Android TV Settings → Apps → TVBrowser → Clear Data**, or by uninstalling the app.

## Contact
If you have any questions about this Privacy Policy, please contact the developer via the Google Play Store listing support contact.
