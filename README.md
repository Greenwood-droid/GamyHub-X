# GamyHub X

Application Android de **keymapping ultra-légère** (Kotlin + C++ NDK `uinput`) optimisée pour **Bliss OS 15.9.2**, **Android-x86**, **Waydroid** et les appareils tactiles standards (**Android 11 / API 30 à Android 17+**).

## Architecture multi-backend
1. **Mode Hybride / Auto-détection** (défaut) : Root → Shizuku → Accessibilité.
2. **Mode Root (`su` / `/dev/uinput` via C++ NDK)** : Multi-touch matériel Linux Protocol B (10 slots simultanés, latence quasi nulle).
3. **Mode Shizuku / ADB sans fil** : Injection `MotionEvent` multi-touch via `InputManager.injectInputEvent`.
4. **Mode Service d'Accessibilité** : Fallback universel via `dispatchGesture`.

## Points clés Touchpad & Clavier Laptop
- **Capture exclusive du pointeur** (`PointerCapture` / `OnCapturedPointerListener`).
- **Sélecteur Mode Relatif vs Direct / Absolu** dans les propriétés du widget `AIM_PAD` (le mode **Relatif** réinitialise le doigt virtuel avant les bords pour un mouvement infini).
- **Alternatives tir secondaire / zoom** pour touchpad : **Double-Tap**, **Clic maintenu**, ou **touche clavier**.
- **Réglages avancés** (masqués par défaut) : Sensibilité X/Y indépendantes, Zone morte (Deadzone), Lissage (Smoothing).

## Compilation automatique via GitHub Actions (Recommandé)
1. Créez un dépôt GitHub et envoyez-y le contenu de ce dossier (`main` ou `master`).
2. Ouvrez l'onglet **Actions** de votre dépôt : le workflow `Build GamyHub X APK` se lance automatiquement (Debug & Release, 4 ABIs : `x86_64`, `x86`, `arm64-v8a`, `armeabi-v7a`).
3. Téléchargez **GamyHub-X-Debug-APK** ou **GamyHub-X-Release-APK** dans la section **Artifacts**.

## Compilation locale
- Ouvrez ce dossier dans **Android Studio** (JDK 17, SDK 35, NDK 27.2.12479018, CMake 3.22.1).
- Lancez `gradle assembleDebug` ou **Build > Build Bundle(s) / APK(s) > Build APK(s)**.
