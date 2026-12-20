# Sitara REA Engine Pack

Downloadable full-engine pack for Sitara's REA (Reverse Engineer Anything):
jadx decompiler + apktool resource decode (decode-only) + baksmali smali view,
running on-device (ART, API 26+), loaded by the app via DexClassLoader.
Not bundled in the APK — installed on demand from GitHub Releases
(default manifest: `releases/latest/download/rea-pack-manifest.json`).

This is the public `musedecide-sketch/sitara-rea-pack` repo, which hosts
the pack releases the Sitara app downloads.

## Build

```bash
./gradlew :engine:assembleRelease
python3 scripts/make-pack.py \
  --apk engine/build/outputs/apk/release/engine-release-unsigned.apk \
  --version 1.0.0 --tag rea-v1.0.0 --out dist
# dist/rea-engine-pack.zip + dist/rea-pack-manifest.json (+ engine.jar)
```

Release: push tag `rea-v<version>` — `.github/workflows/build-rea-pack.yml`
builds the pack and uploads `rea-engine-pack.zip` + `rea-pack-manifest.json`
as release assets. The manifest's zip URL is pinned to that tag; the app
fetches the manifest itself via `latest`.

## Layout

- `engine/` — Android app module (never installed; only dex + java resources
  are repackaged). `com.sitara.rea.EngineImpl` implements the host interface.
- `host-api/` — copy of the host app's `ReaEngine` Java interface.
  `compileOnly`: must NOT be in the pack dex (host class identity).
  Keep byte-identical with the app copy.
- `scripts/make-pack.py` — repackaging + smoke asserts (dex/services/framework
  present, EngineImpl defined, host interface absent, no aapt2).

## Dependency notes

jadx-core + jadx-dex-input 1.5.6, apktool-lib 3.0.3 (JitPack smali/antlr/junit
excluded, desktop aapt2 stripped, android-framework.jar kept),
Google smali/baksmali/dexlib2 3.0.9, guava forced 33.6.0-android.
Shrink on, obfuscate off. Estimated pack size 8–13 MB.
