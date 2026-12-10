# TypeFlow · Android 中英文混排自动间距

TypeFlow 是一个 Android 排版库，为 `TextView` 和 `EditText` 中相邻的汉字与拉丁字母或数字自动添加视觉间距。编辑和复制时保留原文，折行和连字符由 Android 原生排版处理。

[下载示例 APK](https://github.com/jyushinn/TypeFlow/releases/download/v0.1.0/TypeFlow-0.1.0.apk) · [下载 AAR](https://github.com/jyushinn/TypeFlow/releases/download/v0.1.0/typeflow-view-release.aar) · [发布记录](https://github.com/jyushinn/TypeFlow/releases) · [English](README.md)

## TypeFlow 提供什么

- **自动留白**。预览版主要覆盖中文与拉丁字母、数字混排，例如 `连接Wi-Fi后重试` 和 `剩余128GB`。读取及复制时保留原文。
- **随折行校验**。TypeFlow 检查 Android 实际断行后的位置。当留白落到行首或行尾，或遇到部分样式和文本转换时，会视情况回退到原生间距。
- **支持展示和编辑**。`TypeFlowTextView` 用于文字展示，`TypeFlowEditText` 用于输入。输入法正在组字的文本及其紧邻边界保留原生间距。

控件提供 Android 断行策略和连字符策略的默认值。应用可以通过 `android:breakStrategy`、`android:hyphenationFrequency` 或对应的 Android setter 调整。关闭自动间距后，这两项设置继续生效。

## 运行示例

在 Android 13（API 33）或更高版本安装示例 APK，切换自动间距，观察 `连接Wi-Fi后重试` 的变化。缩窄窗口可以对比折行效果，编辑并复制文本可以检查原文是否保持不变。

从源码构建时，用 Android Studio 打开工程，配置 Android SDK Platform 37 和 JDK 17 或更高版本，再运行 `sample`。

```sh
./gradlew :sample:assembleDebug :typeflow-view:assembleRelease
```

## 接入工程

应用的 `compileSdk` 需要为 37 或更高，`minSdk` 可以从 26 起。提高 `compileSdk` 时，应用可以保留现有的 `targetSdk`。

### 接入本地 AAR

将 `typeflow-view-release.aar` 放入应用模块的 `libs/` 目录，并添加文件依赖。

```kotlin
dependencies {
    implementation(files("libs/typeflow-view-release.aar"))
}
```

本地 AAR 不带 Gradle 依赖元数据。如果应用的运行时依赖中缺少 Kotlin 标准库，在同一个 `dependencies` 块里添加 `implementation("org.jetbrains.kotlin:kotlin-stdlib:2.3.20")`。未引入 Kotlin 运行库的纯 Java 应用也需要这项依赖。

### 接入源码工程

将完整的 TypeFlow 源码放进应用工程的 `typeflow/` 目录，让它与应用的 `settings.gradle.kts` 同级。用 Gradle 复合构建接入，TypeFlow 会使用自己的插件配置。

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

### 使用控件

```kotlin
import dev.typeflow.android.TypeFlowEditText

val editor = TypeFlowEditText(context).apply {
    setText("连接Wi-Fi后重试")
    autoSpace = true
}
```

在 XML 根节点声明 `xmlns:app="http://schemas.android.com/apk/res-auto"`。使用 `dev.typeflow.android.TypeFlowTextView` 或 `dev.typeflow.android.TypeFlowEditText`，并用 `app:typeFlowAutoSpace` 控制自动间距。

自动间距默认开启，在 API 33 及以上对符合条件的文本生效。API 26 至 32 使用原生间距。密码字段和自定义文本转换可能跳过自动间距。

把 TypeFlow 展示控件的富文本传给 TypeFlow 输入框时，输入框会保留应用设置的样式，并按自己的自动间距开关排版。

许可及上游声明见 [LICENSE](LICENSE) 和 [THIRD-PARTY-NOTICES.md](THIRD-PARTY-NOTICES.md)。
