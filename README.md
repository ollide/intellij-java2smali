intellij-java2smali
===================

[![Build](https://github.com/ollide/intellij-java2smali/actions/workflows/build.yml/badge.svg?branch=develop)](https://github.com/ollide/intellij-java2smali/actions/workflows/build.yml)

See the smali code of your Java and Kotlin files next to the source, with an explanation for every instruction, register and type. For IntelliJ IDEA and Android Studio.

<img src="img/smali-viewer.png" alt="A Java file and its smali code side by side" width="800">

## Usage ##

1. Open a Java or Kotlin file and select 'View | Show Smali', or right-click the file in the editor or the project view. If the file has changed since the last build, the IDE compiles it first.
2. Move the caret: the matching code on the other side is highlighted.
3. Hover over an instruction, register or type to see what it does.
4. Ctrl/Cmd+click on classes, methods, fields, labels or Android resources to jump to them. The structure view gives an overview.
5. Click the API level in the banner (e.g. 'API 24') to see the code D8 creates for another minimum API level.
6. After changing the source, click 'Regenerate'.

The banner's '⋮' menu and the editor's context menu have more: compare with another API level, the history of what each change did, show the code in a tab, and save it, one `.smali` file per class.

## Installation ##

Install java2smali from the IDE's plugin settings or from [JetBrains Marketplace](https://plugins.jetbrains.com/plugin/7385-java2smali). The [releases](https://github.com/ollide/intellij-java2smali/releases) have it as a zip file.

### Build From Source

This plugin uses the [IntelliJ Platform Gradle Plugin](https://github.com/JetBrains/intellij-platform-gradle-plugin) and can easily be built from source. A JDK 21 (or newer) is required.

Clone the repository:

    git clone https://github.com/ollide/intellij-java2smali.git
    cd intellij-java2smali

Build the plugin with Gradle:

    ./gradlew buildPlugin

The plugin can be found in `build/distributions/java2smali-$VERSION.zip`.

To try it in a sandboxed IDE, run `./gradlew runIde`.

## Troubleshooting ##

To enable debug logging of the plugin, select `Help -> Diagnostic Tools -> Debug Log Settings…`
and add the following line:
```
#org.ollide.java2smali
```

## Privacy ##

The plugin works locally and collects no data, see the [privacy policy](PRIVACY.md).

## Third-Party Libraries &amp; Credits ##

- [D8](https://developer.android.com/tools/d8) from the Android build-tools is used to create a .dex version of the compiled Java (.class) file
- [baksmali](https://github.com/google/smali) –
  a great disassembler for Android's dex format is used to create the final smali code
- [intellij-emberjs](https://github.com/Turbo87/intellij-emberjs) –
  a nicely written plugin which uses the gradle-intellij-plugin with Kotlin
 