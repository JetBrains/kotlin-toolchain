# kar-sample

The Gradle project in this directory publishes `org.jetbrains.amper.test:kar-sample:2.0` in the KAR
(Kotlin Archive) format with the Kotlin Gradle plugin 2.5.0-RC. The publication is the fixture of the tests
of the `kotlin-archive` library, generated into a local Maven repository before the tests run.

The library has:
- the targets `jvm`, `js`, `wasmJs`, `linuxX64`, `mingwX64` and `iosArm64`,
- the cinterop `answer` for `linuxX64` and `mingwX64`, used from their shared source set `desktopMain`,
- no cinterop for `iosArm64`, so its klib is cross-compiled on any host and the archive is complete,
- KMP resources in `commonMain`, `nativeMain` and `mingwX64Main`, published the way the
  Compose Multiplatform plugin publishes its resources,
- a source file specific to every non-JVM target (`linuxX64Main`, `mingwX64Main`, `iosArm64Main`, `jsMain`,
  `wasmJsMain`), so that the published sources jar holds the sources of all non-JVM platforms at once.

The tests don't run Gradle themselves: the generation runs only when the tracked inputs change, so a
warm test run doesn't run Gradle at all, and the publications are rebuilt only when this project changes.
The generated repository lives in `build/shared test caches/kotlin archive test fixtures` of the
checkout on a developer machine; delete that directory to force a regeneration.
