# KAR fixture repository

`repository` holds the publication of `org.jetbrains.amper.test:kar-sample:2.0`, a library published in the
KAR (Kotlin Archive) format by the Kotlin Gradle plugin 2.5.0-RC (Gradle 9.8.1) from
`kar-sample/gradle-project` in this directory.

The library has the targets `jvm`, `js`, `wasmJs`, `linuxX64`, `mingwX64` and `iosArm64`, the cinterop `answer`
for `linuxX64` and `mingwX64`, and KMP resources in `commonMain`, `nativeMain`, `mingwX64Main` and `jsMain`.
The root module packs the native, JS and Wasm variants into `kar-sample-2.0.kar.xz`, the JVM target is published
as the separate module `kar-sample-jvm`. The single sources jar of the root module holds the sources of every
source set of the library, including the target-specific ones (`linuxX64Main`, `mingwX64Main`, `iosArm64Main`,
`jsMain`, `wasmJsMain`); the sources of `jvmMain` are in the sources jar of `kar-sample-jvm`.

Checksum files and `maven-metadata.xml` are left out: resolution from mavenLocal ignores checksums, and the version
is fixed. Tests copy `repository` into a fresh mavenLocal directory and resolve from there, they don't run Gradle.

To regenerate the publication, run in the Gradle project above:

```
gradle generateExpectedKarXzArchiveForKotlinToolchainTests
```

The task publishes `kar-sample` and `kar-sample-jvm` and installs their `.pom`, `.module`, `.jar`, `.kar.xz`
and `-sources.jar` files into this repository in place (the checksum files and `maven-metadata.xml` of the
publication are left out), and refreshes the `kar-sample-2.0.kar.xz` copy in
`sources/libraries/kotlin-archive/testResources/kar-sample` read by the tests of the `kotlin-archive`
library. The archive here and that copy always come from the same run, so the archive always matches the
`.module` published next to it.

`repository` also holds `kar-incomplete-sample:1.0`, an incomplete KAR publication (its `iosArm64` target can't be
built on a Windows host, so the archive has no klibs of the platform, while the root module still declares the
`iosArm64` variants pointing to the archive). It is regenerated the same way, with `gradle generateExpectedKarXzArchiveForKotlinToolchainTests` in
`kar-incomplete-sample/gradle-project` in this directory, on a non-Apple host:
the task installs the root module alone, its `.pom`, `.module` and `.kar.xz`, here and as the copies read by
the tests of the `kotlin-archive` library.

The legacy publications of the same library are handcrafted: the JS modules `kar-sample-js:1.0` and
`kar-sample-js:3.0`, and the roots `kar-sample:1.0` and `kar-sample:3.0` they belong to. Each JS module has
one klib and no capabilities, its root reaches it through `available-at`, and it points back at the root in
the `component` section. There is no `kar-sample-js:2.0`: the name was never published at the version of the
archive, and a test relies on its absence. The versions below and above the archive cover how it meets the
modules it replaces, the older one substituted by the archive, the newer one keeping its own files. The klibs
are dummy files, only their presence among the resolved files is asserted.


