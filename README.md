intellij-java2smali
===================

[![Build](https://github.com/ollide/intellij-java2smali/actions/workflows/build.yml/badge.svg?branch=develop)](https://github.com/ollide/intellij-java2smali/actions/workflows/build.yml)

Simple plugin for IntelliJ IDEA &amp; Android Studio to easily compile Java & Kotlin files to smali.

Have you ever compiled and packaged a dummy Android application just to grab some Java sources in smali? Stop that! Transforming Java to smali just got easier.

## Usage ##

1. create or open a Java or Kotlin source file with your desired functionality
2. click 'View' and 'Show Smali', or right-click the file in the editor or the project view
3. if the file has changed since the last build, wait while the IDE compiles it
4. the smali code of all classes in the file is opened in a read-only editor next to the source, moving the caret highlights the matching code on the other side
5. hover over instructions, registers or types to see what they mean
6. Ctrl/Cmd+click on classes, methods, fields or labels to jump to them, open the structure view for an overview
7. click the API level in the banner (e.g. 'API 24') to see the code D8 creates for another minimum API level, or 'Compare…' to see the differences side by side
8. after changing the source, click 'Show changes' to see what the change did to the smali code
9. click 'History' to step through what each change did, since the IDE started
10. optional: click 'Save to directory…' to save it, one `.smali` file per class

<img src="img/plugin_usage2.gif" alt="java2smali usage gif" width="555">

## Installation ##

java2smali is available at [JetBrains Plugin Repository](https://plugins.jetbrains.com/plugin/7385) and can therefore be found in your IDE's plugin manager! Alternatively, you can download the plugin from the release section.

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

## Third-Party Libraries &amp; Credits ##

- [D8](https://developer.android.com/tools/d8) from the Android build-tools is used to create a .dex version of the compiled Java (.class) file
- [baksmali](https://github.com/google/smali) –
  a great disassembler for Android's dex format is used to create the final smali code
- [intellij-emberjs](https://github.com/Turbo87/intellij-emberjs) –
  a nicely written plugin which uses the gradle-intellij-plugin with Kotlin
 