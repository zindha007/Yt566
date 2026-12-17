# SpendZwise — Auto-Build Android APK via GitHub Actions (v1.7.2)

- **Echo Music Liquid Glass UI** (`v1.7.2`, `versionCode 10`) with 5 themes, 5 accents, and **Glass Performance** auto-tuning.
- **Universal smoothness, battery, heat, RAM & crash protection**: adaptive refresh rate (60 Hz cap when warm, on Battery Saver, or in Lite), Android thermal throttling, WebView background pause/resume, `waivedWhenNotVisible` renderer priority, `onRenderProcessGone` auto-recovery, downsampled `RGB_565` background image decoding, RAM cache trimming, idle timer stop, and history pagination.
- **Quick Settings Toggle Tile Popups**: tap **Add Expense** or **Add Income** in the Android Quick Settings panel to open an instant, translucent, zero-WebView popup sheet over any app (no persistent floating orb or overlay permission required).
- **215 global countries / 155 currencies** + live **Currency Converter** page + UPI Share / receipt import + biometric/PIN lock + JSON/CSV backup.

## Build Steps on Android Phone
1. Upload these files (including `.github/workflows/build-apk.yml`) to your GitHub repository.
2. Open the **Actions** tab → **Build SpendWise APK** → wait ~2 minutes.
3. Download **SpendZwise-APK** from **Artifacts**, unzip, and install `app-debug.apk`.
