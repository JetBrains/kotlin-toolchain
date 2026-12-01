# kar-incomplete-sample

The Gradle project in this directory publishes `org.jetbrains.amper.test:kar-incomplete-sample:1.0`, the
incomplete KAR publication that is the fixture of the tests of the `kotlin-archive` library, with the Kotlin
Gradle plugin 2.5.0-RC and `kotlin.allowIncompleteKotlinArchivePublication=true`.

The library has:
- the targets `jvm`, `js`, `linuxX64` and `iosArm64`,
- the cinterop `answer` for both native targets.

The cinterop of `iosArm64` can't be built on a non-Apple host, so the archive published from such a host has
no klibs of `iosArm64`, while the root module still declares the `iosArm64` variants pointing to the archive.
The generation removes the `iosArm64` klibs from the archive on every host afterwards, so the incomplete
fixture is the same everywhere.

The tests don't run Gradle themselves: the generation runs only when the tracked inputs change, so a
warm test run doesn't run Gradle at all, and the publications are rebuilt only when this project changes.
The generated repository lives in `build/shared test caches/kotlin archive test fixtures` of the
checkout on a developer machine; delete that directory to force a regeneration.
