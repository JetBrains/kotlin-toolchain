# kar-sample

`kar-sample-2.0.kar.xz` is the Kotlin Archive of `org.jetbrains.amper.test:kar-sample:2.0`, published by
the Kotlin Gradle plugin 2.5.0-RC from
`sources/dependency-resolution/testData/kar/kar-sample/gradle-project` (Gradle 9.8.1).
The library has:
- the targets `jvm`, `js`, `wasmJs`, `linuxX64`, `mingwX64` and `iosArm64`,
- the cinterop `answer` for `linuxX64` and `mingwX64`, used from their shared source set `desktopMain`,
- no cinterop for `iosArm64`, so its klib is cross-compiled on any host and the archive is complete,
- KMP resources in `commonMain`, `nativeMain`, `mingwX64Main` and `jsMain`, published the way the
Compose Multiplatform plugin publishes its resources,
- a source file specific to every target (`linuxX64Main`, `mingwX64Main`, `iosArm64Main`, `jsMain`,
`wasmJsMain`, `jvmMain`), so that the published sources jar holds the sources of all platforms at once.

Tests use the archive as is and don't run Gradle. To regenerate it, run on any host in
`sources/dependency-resolution/testData/kar/kar-sample/gradle-project`:

```
gradle generateExpectedKarXzArchiveForKotlinToolchainTests
```

The task publishes the library and installs its files into both fixture places: the whole publication of
`kar-sample` and `kar-sample-jvm` into the fixture repository of the dependency-resolution tests
(`sources/dependency-resolution/testData/kar/repository`), and the `kar-sample-2.0.kar.xz` copy here, always
from the same run.
