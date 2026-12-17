# Compose Resources Code Generation

The logic is copied mostly "as is" from compose-multiplatform Gradle Plugin's resources handling code ([here][1]) 
and should be kept in sync until this library is published and shared.
The link points to the last revision of the plugin that this library was synchronized with.

This is a library that is _temporarily_ a part of the Amper project,
but itself is fully independent of it.

No dependencies on any amper modules should be here.

## Differences with the Gradle plugin

Besides the Gradle tasks being turned into plain functions, the logic differs on purpose in a few places.
Keep these in mind when synchronizing with the plugin:

* The `@ResourceContentHash` annotations are only generated on request (`generateResourceContentHashAnnotation`).
  The plugin generates them by default, but it only has to support the version of the resources library it is released
  with, and the annotation doesn't exist before Compose 1.10.0.
* The numeric regions of the usual region qualifiers are generated in full (`values-es-r419` gives
  `RegionQualifier("419")`). The plugin only keeps the last 2 characters, so they never match at runtime.

[1]: https://github.com/JetBrains/compose-multiplatform/tree/f8863e8b885bdba657382d653f5a868bf8b99113/gradle-plugins/compose/src/main/kotlin/org/jetbrains/compose/resources
