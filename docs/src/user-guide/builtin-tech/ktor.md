---
description: |
  Ktor is a Kotlin framework for building asynchronous server-side and client-side applications.
  The Kotlin Toolchain provides support for it out of the box.
---
# :jetbrains-ktor: Ktor

[Ktor](https://ktor.io/) is a Kotlin framework for building asynchronous server-side and client-side applications.

To enable Ktor support, add the following to the `module.yaml` file:
```yaml
settings:
  ktor: enabled
```

Setting `ktor: enabled` performs the following actions:

* Applies Ktor BOM
* Contributes Ktor-related entries to a built-in library catalog
* Adds the `io.ktor.development=true` system property when running the app with `kotlin run`

Examples of Ktor projects:

* [ktor-simplest-sample]({{ examples_base_url }}/ktor-simplest-sample)

You can also customize the version of the Ktor libraries using the full form of the configuration:
```yaml
settings:
  ktor:
    enabled: true
    version: 3.3.2
```

If you don't want the Ktor BOM to be applied, you can disable it explicitly:
```yaml
settings:
  ktor:
    enabled: true
    applyBom: false
```

## OpenAPI specification generation

Ktor provides a [compiler plugin](https://ktor.io/docs/openapi-spec-generation.html) that generates OpenAPI metadata
from your routing code and its KDoc comments. To enable it, use the `openApi` setting:

```yaml
settings:
  ktor:
    enabled: true
    openApi: enabled
```

This applies the Ktor compiler plugin and adds the `io.ktor:ktor-server-routing-openapi` runtime dependency,
both using the Ktor version from `settings.ktor.version`.

!!! note "Version requirements"

    This feature requires Kotlin 2.4.0 or higher, and Ktor 3.4.0 or higher.

You can further configure the plugin using the full form:

```yaml
settings:
  ktor:
    enabled: true
    openApi:
      enabled: true
      codeInference: true # infer OpenAPI metadata from the routing code (default: true)
      onlyCommented: false # only process routing calls that have a preceding comment (default: false)
```

See the [reference](../../reference/module.md#settingsktoropenapi) for more details about the available options.
