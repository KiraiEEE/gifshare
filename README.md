<div align="center">

<img src="assets/icon.svg" width="120" alt="Gifshare icon">

# Gifshare

Android app that downloads Twitter/X gifs

<a href="https://github.com/KiraiEEE/gifshare/releases/latest/download/gifshare.apk">
  <img src="https://img.shields.io/badge/Download-APK-000000?style=for-the-badge&logo=android&logoColor=white" alt="Download APK">
</a>

</div>

## Build

Needs the Android SDK (platform 34, build-tools 34.0.0) and a JDK. On Windows:

```
.\build.ps1
```

The APK lands in `dist\gifshare.apk`. It's plain Java, no Gradle.

## Edit

- `src/` is all the code. `GifService` does the work, `LinkResolver` finds the media, `GifConvert` decodes, `GifEncoder` writes the GIF.
- `AdvancedActivity` is the options sheet. `Options` holds the settings.
- `AndroidManifest.xml` and `res/` are the manifest and icons.
