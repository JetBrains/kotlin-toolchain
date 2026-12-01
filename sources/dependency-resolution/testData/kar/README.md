# KAR fixture repository

The publications of the KAR tests contains binaries (kar.xz) and are not stored in the checkout, they are generated into a local Maven
repository before the tests run, so every test resolves against a single repository. A test that modifies
the fixture works on its own copy of it. The publications are produced by the Gradle projects in
this directory:

- `kar-sample-2.0/gradle-project` publishes `org.jetbrains.amper.test:kar-sample:2.0` with the Kotlin Gradle
  plugin 2.5.0-RC: 
    - the archive with the klibs of `js`, `wasmJs`, `linuxX64`, `mingwX64` and `iosArm64`,
    - the cinterop `answer` for `linuxX64` and `mingwX64`, 
    - the KMP resources in `embed/kar-sample`, 
    - the single sources jar of every source set,
    - and the separate JVM module `kar-sample-jvm:2.0` reached through `available-at`,
- `kar-incomplete-sample/gradle-project` publishes `org.jetbrains.amper.test:kar-incomplete-sample:1.0` with
  `kotlin.allowIncompleteKotlinArchivePublication=true`: 
    - the archive is stripped of the `iosArm64` klibs
      after publishing, so the incomplete fixture is the same on every publishing host, while the root module
      keeps declaring the `iosArm64` variants pointing to the archive,
- `kar-sample-1.0/gradle-project` and `kar-sample-3.0/gradle-project` publish the same library at an old
  version in the format of the time before the Kotlin Archive: 
    - without the `kotlin.publicationFormat` property the plugin publishes every platform as its own module, so next to the root `kar-sample` each
      project publishes the JS module `kar-sample-js`. The versions below and above the archive cover how it
      meets the modules it replaces: the older one is substituted by the archive, the newer one keeps its own
      files. There is no `kar-sample-js:2.0`: the name was never published at the version of the archive, and a
      test relies on its absence.

The generation runs only when the tracked inputs change, the four projects and the Gradle version, so a
warm test run doesn't run Gradle at all. The publications stay in the state produced by Gradle.
The generated repository lives in `build/shared test caches/kotlin archive test fixtures` of the checkout on
a developer machine, and in the weekly directory of the agent's persistent cache on TeamCity; delete that
directory to force a regeneration.
