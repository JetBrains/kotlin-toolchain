# KAR fixture repository

`repository` holds the publication of `org.jetbrains.amper.test:kar-sample:2.0`, a library published in the
KAR (Kotlin Archive) format by the Kotlin Gradle plugin 2.5.0-RC (Gradle 9.8.1) from
`sources/libraries/kotlin-archive/testResources/kar-sample/gradle-project`.

The library has the targets `jvm`, `js`, `wasmJs`, `linuxX64`, `mingwX64` and `iosArm64`, the cinterop `answer`
for `linuxX64` and `mingwX64`, and KMP resources in `commonMain`, `nativeMain`, `mingwX64Main` and `jsMain`.
The root module packs the native, JS and Wasm variants into `kar-sample-2.0.kar.xz`, the JVM target is published
as the separate module `kar-sample-jvm`.

Checksum files and `maven-metadata.xml` are left out: resolution from mavenLocal ignores checksums, and the version
is fixed. Tests copy `repository` into a fresh mavenLocal directory and resolve from there, they don't run Gradle.

To regenerate the publication, run in the Gradle project above:

```
gradle publishAllPublicationsToFixtureRepository
```

and copy the `.pom`, `.module`, `.jar`, `.kar.xz` and `-sources.jar` files of `kar-sample` and `kar-sample-jvm`
from `build/repo/org/jetbrains/amper/test`, keeping the directory layout. The `kar-sample-2.0.kar.xz` here and
the copy in `sources/libraries/kotlin-archive/testResources/kar-sample` come from different runs and are not
byte-identical: each one matches the module metadata published next to it.
