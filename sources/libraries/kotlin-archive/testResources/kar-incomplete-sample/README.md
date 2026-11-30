# kar-incomplete-sample

`kar-incomplete-sample-1.0.kar.xz` and `kar-incomplete-sample-1.0.module` are the Kotlin Archive and the root module of
`org.jetbrains.amper.test:kar-incomplete-sample:1.0`, published on Windows by the Kotlin Gradle plugin 2.5.0-RC from
`sources/dependency-resolution/testData/kar/kar-incomplete-sample/gradle-project`
(Gradle 9.8.1) with `kotlin.allowIncompleteKotlinArchivePublication=true`.

The library has:
- the targets `jvm`, `js`, `linuxX64` and `iosArm64`,
- the cinterop `answer` for both native targets.

The cinterop of `iosArm64` can't be built on a non-Apple host, so the archive has no klibs of `iosArm64`,
while the root module still declares the `iosArm64` variants pointing to the archive.

Tests use these files as is and don't run Gradle. To regenerate them, run on a non-Apple host in
`sources/dependency-resolution/testData/kar/kar-incomplete-sample/gradle-project`:
```
gradle generateExpectedKarXzArchiveForKotlinToolchainTests
```

The task publishes the module and installs its files into both fixture places: the root module alone, its
`.pom`, `.module` and `.kar.xz`, into the fixture repository of the dependency-resolution tests
(`sources/dependency-resolution/testData/kar/repository`), and the `.kar.xz` and `.module` copies here,
always from the same run.
