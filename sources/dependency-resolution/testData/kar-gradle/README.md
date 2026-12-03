# KAR test projects

The Gradle projects in this directory are published to a remote package repository. The
`dependency-resolution` module and the `kotlin-archive` library consume the published libraries.
No test runs Gradle: publishing is a manual step, described below.

## The projects

- `kar-sample-x.x` projects are three versions of the same library, all published under the same Maven coordinates `org.jetbrains.amper.test:kar-sample`:
    - `kar-sample-2.0/kar-sample` publishes `kar-sample:1.2.0` in the Kotlin Archive format:
        - the archive with the klibs of `js`, `wasmJs`, `linuxX64`, `mingwX64` and `iosArm64`,
        - the `answer` cinterop for `linuxX64` and `mingwX64`,
        - the KMP resources in `embed/kar-sample`,
        - the JVM module `kar-sample-jvm:1.2.0` reached through `available-at`.
    - `kar-sample-1.0/kar-sample` publishes an older version of the library in a pre-KAR format.
    - `kar-sample-3.0/kar-sample` publishes a newer version of the library in a pre-KAR format.
    - Both (`1.0` and `3.0`) publish the JS module `kar-sample-js` next to the root module. The JS
      module doesn't exist for version `2.0`.
- `kar-incomplete-sample` publishes `kar-incomplete-sample:1.1.0` with
  `kotlin.allowIncompleteKotlinArchivePublication=true`: the archive has no `iosArm64` klibs,
  while the root module still declares the `iosArm64` variants.

The published version is the `majorVersion` property of the root `gradle.properties`, followed by
the version in the directory name. `kar-sample-2.0` publishes `1.2.0` today and `2.2.0` after the
next publishing (after the major version changes). The directories never change.

## Publishing

Publish into the Amper Maven repository:

    ./gradlew publish

`publish` needs the access token in the `password` field of the `space` repository in the root
`build.gradle.kts`.

Publish `kar-incomplete-sample` from a **non-Apple** host. The cinterop of its `iosArm64` target
doesn't build there, so the archive has no `iosArm64` klibs. The missing klibs are the purpose
of this publication.

## Publishing again

When the sources of a project change, publish them under a new version:

1. Increment the `majorVersion` property in the root `gradle.properties`.
2. Publish again.
3. Change the versions in the publications of `KarPublications`, and in the tests that resolve
   them: `KarTest` and `files.KotlinArchiveExtractionTest` in the `dependency-resolution` module,
   and `KotlinArchiveTest` in the `kotlin-archive` library.

The previous versions remain in the repository, so older checkouts can resolve them.
