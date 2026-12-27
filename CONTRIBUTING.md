# Building and contributing

Use JDK 21 and the included Gradle 9.2.1 wrapper. On macOS/Linux run `./gradlew clean build`. On Windows run `.\gradlew.bat clean build`. The first build needs internet access. The build downloads Litematica 0.20.9 and MaLiLib 0.22.8 from Modrinth and checks their SHA-256 digests. Both are compile-only dependencies. Run the normal JAR from `build/libs` in a separate Fabric instance with both mods installed.

To test local mod versions add `-PlitematicaJar=/path/to/litematica.jar -PmalilibJar=/path/to/malilib.jar`. Use trusted files. Overrides bypass the download checks. Offline builds also need a populated Gradle and Loom cache.

`./gradlew checkFrames` tests filename parsing and range validation with temporary files. This does not start Minecraft. For game tests follow [RELEASE.md](RELEASE.md).

Include Minecraft, Loader, Litematica, MaLiLib, Java and mod versions in bug reports. Provide minimal steps and redacted logs. Do not upload personal worlds or third-party assets. Contributions to the project are under LGPL-3.0-only.
