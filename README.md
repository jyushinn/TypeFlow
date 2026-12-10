# TypeFlow for Android — Automatic Chinese–English Text Spacing

TypeFlow is an Android typography library that adds visual spacing between Chinese characters and Latin letters or digits in `TextView` and `EditText`. It preserves the original text for editing and copying and uses Android's native line breaking and hyphenation.

[Download sample APK](https://github.com/jyushinn/TypeFlow/releases/download/v0.1.0/TypeFlow-0.1.0.apk) · [Download AAR](https://github.com/jyushinn/TypeFlow/releases/download/v0.1.0/typeflow-view-release.aar) · [Release notes](https://github.com/jyushinn/TypeFlow/releases) · [简体中文](README.zh-CN.md)

## What TypeFlow does

- Adds visual spacing at eligible boundaries. This preview focuses on Chinese text mixed with Latin letters and digits, such as `连接Wi-Fi后重试` and `剩余128GB`. Reading or copying the text preserves the original characters.
- Checks spacing against the line breaks Android actually chooses. Narrow layouts and some styles or transformations can cause TypeFlow to omit a gap and retain native spacing.
- Supports both display and editing views. The editor updates spacing around native IME input and leaves composing text and its immediate boundaries to Android.

TypeFlow sets fallback values for Android's line-breaking and hyphenation settings. Configure `android:breakStrategy` and `android:hyphenationFrequency` in XML, or use the corresponding Android setters. Switching off automatic spacing keeps those settings in place.

## Run the sample

To see automatic spacing, install the sample APK on Android 13 (API 33) or later and toggle spacing on `连接Wi-Fi后重试`. Resize the window to compare narrow layouts, or edit and copy the text to check that the original characters stay intact.

To build from source, open the project in Android Studio with Android SDK Platform 37 and JDK 17 or newer and run `sample`.

```sh
./gradlew :sample:assembleDebug :typeflow-view:assembleRelease
```

## Add TypeFlow to an app

TypeFlow requires `compileSdk` 37 or later and supports apps with `minSdk` 26 or later. The compile requirement does not require changing your app's `targetSdk`.

### Use a local AAR

Copy `typeflow-view-release.aar` into your app module's `libs/` directory and add it as a file dependency.

```kotlin
dependencies {
    implementation(files("libs/typeflow-view-release.aar"))
}
```

A local AAR does not carry Gradle dependency metadata. If your app does not already include the Kotlin standard library, add `implementation("org.jetbrains.kotlin:kotlin-stdlib:2.3.20")` in the same block. This also applies to Java-only apps without a Kotlin runtime on their release classpath.

### Use a source checkout

Place the complete TypeFlow checkout in a `typeflow/` directory beside your app's `settings.gradle.kts`. Include it as a separate Gradle build so it can use its own plugin settings.

```kotlin
// settings.gradle.kts
includeBuild("typeflow") {
    dependencySubstitution {
        substitute(module("dev.typeflow.android:typeflow-view"))
            .using(project(":typeflow-view"))
    }
}
```

```kotlin
// app/build.gradle.kts
dependencies {
    implementation("dev.typeflow.android:typeflow-view")
}
```

### Use the controls

```kotlin
import dev.typeflow.android.TypeFlowTextView

val label = TypeFlowTextView(context).apply {
    text = "连接Wi-Fi后重试"
    autoSpace = true
}
```

In XML, declare `xmlns:app="http://schemas.android.com/apk/res-auto"` on the root layout and use:

```xml
<dev.typeflow.android.TypeFlowEditText
    android:layout_width="match_parent"
    android:layout_height="wrap_content"
    app:typeFlowAutoSpace="true" />
```

Automatic spacing defaults to on. It takes effect on API 33 and later for supported text. API 26 through 32 use native spacing. Password fields and custom transformations can bypass automatic spacing.

When you pass styled text from a TypeFlow display into a TypeFlow editor, the editor preserves app styles and applies its own automatic spacing setting.

See [LICENSE](LICENSE) and [THIRD-PARTY-NOTICES.md](THIRD-PARTY-NOTICES.md).
