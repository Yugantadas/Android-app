# Remote Brightness (Android)

Control the screen brightness of a mounted video-call Android phone from a second Android phone over the internet (Wi-Fi or mobile data), with zero server setup.

## Option 1: Build a Downloadable APK in the Cloud (No Android Studio Needed)

1. Unzip this archive.
2. Create a new (private or public) repository on GitHub.
3. Push the unzipped folder to GitHub:
   ```bash
   cd RemoteBrightness
   git init
   git add .
   git commit -m "Initial commit"
   git branch -M main
   git remote add origin https://github.com/<YOUR_USERNAME>/<YOUR_REPO>.git
   git push -u origin main
   ```
4. Open your repository on GitHub and click the **Actions** tab.
5. Click the **Build Android APK** run (~2 minutes), scroll to **Artifacts**, and download **RemoteBrightness-APK** (contains `app-debug.apk`).
6. Install `app-debug.apk` on both Android phones (enable "Install unknown apps" when prompted).

## Option 2: Build Locally in Android Studio

1. Unzip this archive.
2. Open the folder in **Android Studio** and wait for Gradle sync to finish.
3. Click **Build -> Build Bundle(s) / APK(s) -> Build APK(s)**.
4. Copy `app/build/outputs/apk/debug/app-debug.apk` to both phones and install.

## How to Use

1. **VC Phone (Mounted):**
   - Open **Remote Brightness** and tap **Copy** to share the generated secret pairing code to your second phone.
   - Tap **1. Grant Brightness Permission** and enable **Allow modify system settings**.
   - Tap **2. Start Listening**.
   - Recommended: Set **Settings -> Apps -> Remote Brightness -> Battery -> Unrestricted** so Android keeps the listener active during long calls.
2. **Second Phone (Remote):**
   - Open **Remote Brightness**, paste the exact same pairing code, and use the slider or preset buttons (`10%`, `35%`, `70%`, `100%`).
