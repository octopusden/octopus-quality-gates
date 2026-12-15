# octopus-quality-gates

Quality gates for Octopus components: the Gradle convention plugin
`org.octopusden.octopus-quality`, published to Maven Central as
`org.octopusden.octopus:octopus-quality-plugin`.

The plugin wires linters, coverage and publication checks into JVM builds
(Java, Kotlin, Groovy). Checkstyle, PMD, SpotBugs and ErrorProne (default engine
version) are pinned per plugin release; detekt, ktlint, Kover and the Kotlin Gradle
plugin come from the consumer build, at the versions it declares.

The plugin is published to Maven Central only, so add it to the plugin repositories:

```kotlin
// settings.gradle.kts
pluginManagement {
    repositories {
        gradlePluginPortal()
        mavenCentral()
    }
}
```

```kotlin
plugins {
    id("org.octopusden.octopus-quality") version "<version>"
}
```

## Library family versions

For modules released together, **alignment** (on by default) prevents mixed versions.
The plugin registers a cacheable [component metadata rule](https://docs.gradle.org/current/userguide/component_metadata_rules.html)
in each included project. The rule calls `belongsTo` to put each family on a
[virtual platform](https://docs.gradle.org/current/userguide/how_to_align_dependency_versions.html)
named `aligned-platform:<family>:<version>`. Gradle then selects one version of the
family in every dependency graph it resolves, transitive dependencies included. A
module that does not exist at that version keeps its own. BOMs (modules named
`*-bom`) that match a family pattern stay off the platform.

Configure the root build script as follows. `enabled`, `align` and
`failOnViolation` default to `true`; `includeTests` defaults to `false` (see
[Turning it off](#turning-it-off)).

```kotlin
octopusQuality {
    familyVersions {
        includeTests.set(true)     // Also verify testRuntimeClasspath separately
        excludeProjects(":legacy") // Neither aligned nor verified (by project path)
    }
}
```

**Check for pins when adopting the plugin or upgrading from 3.4.** A `resolutionStrategy.force`, a
`strictly` version (`!!` in a version catalog) or an `enforcedPlatform` on one module
pulls the whole family to that version, so an old pin can silently undo a newer
version declared elsewhere. Review the resolved versions afterwards.
A regular [BOM import with platform](https://docs.gradle.org/current/userguide/platforms.html),
such as `implementation(platform("io.netty:netty-bom:4.1.118.Final"))`, only sets a
version floor: a higher request for one module can still leave the family split.

### Upgrading from 3.4

3.5 turns `align` and `failOnViolation` on by default. On upgrade:

- Resolved versions can change: alignment applies to every configuration of an
  included project, not only the `runtimeClasspath` the gate checks. Compare
  `./gradlew :<project>:dependencies` for each project before and after, or at
  least its `compileClasspath` and `runtimeClasspath`.
- A split alignment cannot fix, or a classpath that does not resolve, now fails
  `check`. Use `-PoctopusQuality.familyVersions.enabled=false` for one run, or the
  settings in [Turning it off](#turning-it-off).
- Settings `rulesMode` (see the limits below): `FAIL_ON_PROJECT_RULES` fails
  configuration; `PREFER_SETTINGS` ignores the rule, so every split now fails
  `check`; the default `PREFER_PROJECT` stops applying component rules declared
  in settings. Such builds can set `align.set(false)`, or move their settings
  rules into the projects.
- A lockfile that records a split no longer resolves under alignment; rewrite
  it with `--write-locks`.
- A publication with `versionMapping { allVariants { fromResolutionResult() } }`
  publishes the resolved, so aligned, versions.

Projects that set `align` or `failOnViolation` to `true` can drop those lines.

### Verification

`./gradlew verifyFamilyVersions` is the safety net and works with alignment on or
off. Each project's `check` runs its own gate. The root gate also runs all subproject
gates. It compares the selected versions of external modules within each resolvable
`runtimeClasspath`; different projects and configurations can use different versions.
Other configurations, such as Android or Kotlin Multiplatform variants, are not
checked. A module's own patch release counts as the release it patches: `jackson-core`
2.18.4.1 next to `jackson-databind` 2.18.4, or `bcprov` 1.85.2 next to `bcpkix` 1.85,
is not a split. The same tolerance hides a patch the whole family ships: `bcprov`
1.78.1 next to `bcpkix` 1.78 is not reported, although `bcpkix` 1.78.1 exists.
Alignment selects 1.78.1 for both.

By default a split fails the task and `check`; with `failOnViolation.set(false)` it only
logs a warning. The report lists each version with its modules and a `dependencyInsight`
command for one module per version. The gate skips platforms (BOMs).
A classpath with a dependency that does not resolve (a missing module, a version
conflict under `failOnVersionConflict()`) is reported as not checked, with the
cause; that fails too, or warns with `failOnViolation` off. A project with no Kotlin,
Java or Groovy sources (as the language detector finds them: `.kt` under `src/*/kotlin`,
`.java` or `.kt` under `src/*/java`, `.groovy` or `.java` under `src/*/groovy`)
and no repositories declared in the project, such as a root that applies `java`
only to share conventions, is exempt: its unresolved classpath is logged at info
level and not reported. A sourceless project that declares a repository (a
packaging module, or one with only Scala or generated sources) is reported as any
other. Repositories declared only in settings (`dependencyResolutionManagement`)
leave the project's own list empty, so a sourceless project there is exempt too.

### Turning it off

| Scope | Setting |
| --- | --- |
| Whole build, in the build script | `enabled.set(false)` |
| Whole build, for one run (no commit) | `-PoctopusQuality.familyVersions.enabled=false` |
| One project | `excludeProjects(":path")` |
| One family | remove it from `families` |
| Report without failing | `failOnViolation.set(false)` |
| Check without changing versions | `align.set(false)` |

The Gradle property (from `-P`, `gradle.properties` or `ORG_GRADLE_PROJECT_`) sets the
default of `enabled` for the whole build; there is no per-project property. A value
set in the build script wins over it. A property value other than `true` or `false`
fails the build, unless the build script sets `enabled`. While the gate is off, by either route, the first
`verifyFamilyVersions` task skipped in a build logs one warning, also on a
configuration cache hit. With the property at `false` it reads `... disabled in the
build script (familyVersions.enabled) or by Gradle property
octopusQuality.familyVersions.enabled=false (-P, gradle.properties or
ORG_GRADLE_PROJECT_)`; otherwise `... disabled in the build script
(familyVersions.enabled)`. A build that runs no gate logs no warning: `-x verifyFamilyVersions`,
`--dry-run`, or another `onlyIf` that skips the gate first also skips the warning.

Each line below is one row of the table; use the ones you need. Kotlin DSL:

```kotlin
octopusQuality {
    familyVersions {
        enabled.set(false)
        excludeProjects(":legacy")
        families.set(families.get() - "spring")
        failOnViolation.set(false)
        align.set(false)
    }
}
```

Groovy DSL:

```groovy
octopusQuality {
    familyVersions {
        enabled.set(false)
        excludeProjects(':legacy')
        families.set(families.get().findAll { it.key != 'spring' })
        failOnViolation.set(false)
        align.set(false)
    }
}
```

### Shared family rules

Alignment and verification use the same families:

| Family key | Default members |
| --- | --- |
| `logback` | `ch.qos.logback:logback-access`, `-classic`, `-core` |
| `spring` | Only the `org.springframework:spring-` modules with suffixes `aop`, `aspects`, `beans`, `context`, `context-support`, `core`, `expression`, `instrument`, `jcl`, `jdbc`, `jms`, `messaging`, `orm`, `oxm`, `r2dbc`, `test`, `tx`, `web`, `webflux`, `webmvc`, `websocket` |
| `netty` | `io.netty:netty-` `all`, `buffer`, `codec*`, `common`, `handler*`, `resolver*`, `transport*`. Separately versioned modules (`netty-tcnative*`, `netty-jni-util`) and the legacy `io.netty:netty` are outside it. |
| `coroutines` | `org.jetbrains.kotlinx:kotlinx-coroutines-*` |
| `bouncycastle` | `org.bouncycastle:*-jdk18on` |
| `jackson` | Jackson 2 under `com.fasterxml.jackson` and its subgroups, excluding `jackson-annotations` because its version can differ |
| `jackson3` | Jackson 3 under `tools.jackson` and its subgroups |
| `micrometer` | `io.micrometer:micrometer-*` except `micrometer-tracing*`. This also leaves out `context-propagation`. |

Each regex matches the full `group:module`; a family key may use letters, digits,
`.`, `_` and `-`. Use `put` to add or override a rule, or `set` to replace the table.
For example, inside `familyVersions`:

```kotlin
families.put("example", """example\.lib:client-.*""")
families.put("logback", """ch\.qos\.logback:logback-(core|classic)""")
families.set(families.get() - "spring")
```

Limits:

- The rule applies only inside builds that apply this plugin with alignment on.
  It does not change published POMs or Gradle Module Metadata (unless
  `versionMapping` publishes resolved versions), and the gate checks
  local resolution only: consumers need their own alignment policy.
- The rule is registered after the root build script is evaluated. A project that
  resolves dependencies before then (for example during configuration, under
  `evaluationDependsOnChildren()`) is resolved without it; the gate still reports
  the split.
- The rule is a project-level component rule. With
  `dependencyResolutionManagement { rulesMode = RulesMode.PREFER_SETTINGS }` Gradle
  ignores it, and the gate fails on the splits it would have prevented (or warns
  with `failOnViolation` off). With the
  default `PREFER_PROJECT`, alignment makes Gradle ignore the component rules
  declared in settings. `FAIL_ON_PROJECT_RULES` fails the build.
- Only BOMs named `*-bom` stay off the virtual platform. A BOM with another name
  that matches a custom family pattern (`spring-boot-dependencies`,
  `software.amazon.awssdk:bom`) is put on it, and its own version can pull some
  members up. Leave such a module out of the pattern.
- Apply the plugin in the root project. Applied again in a subproject, it leaves the
  family settings to the root.

## REST API lint

`rest-api-lint/` is a [Spectral](https://github.com/stoplightio/spectral) ruleset that
checks a service's OpenAPI document against the
[Octopus REST API Guidelines](https://github.com/octopusden/octopus-base/blob/main/docs/Octopus%20REST%20API%20Guidelines.md).
It reads the document, not the code, so it applies to any language that can emit one.
It is a prototype and is not part of the plugin:

```bash
npx --yes --ignore-scripts @stoplight/spectral-cli@6.17.1 lint --ruleset rest-api-lint/octopus-rest.spectral.yaml openapi.json
```

Spectral exits non-zero only on `error` findings by default, and most rules are `warn`. To fail a
build on guideline violations, add `--fail-severity=warn`; `info` findings are suggestions.
Spectral 6.17.1 needs Node 22 or later.

`rest-api-lint/test/test.sh` checks the ruleset against its fixtures.

Lint the document as the service itself serves it, or a copy committed to its repository. Fetched
through a gateway, a service with `server.forward-headers-strategy: framework` puts the gateway's
route prefix into `servers[].url`, and every path fails the base-path rule.

### Using it in a service

A service extends the ruleset from a raw URL pinned to a commit, which loads `functions/` next to
it. Existing violations are switched off one by one with `overrides`, so the gate is `warn` from
day one and only new violations fail it. Track the overridden items as debt and delete each
override when its item is fixed.

```yaml
# .spectral.yaml
extends:
  - https://raw.githubusercontent.com/octopusden/octopus-quality-gates/<commit>/rest-api-lint/octopus-rest.spectral.yaml
overrides:
  - files:
      - "docs/openapi.json#/components/schemas/LegacyError/properties"
    rules:
      octopus-error-body: "off"
```

In the fragment, write `/` inside a key as `~1` and `{`, `}` as `%7B`, `%7D`
(`#/paths/~1rest~1api~11~1users~1%7Bid%7D`). A fragment that matches nothing is ignored silently.

```bash
npx --yes --ignore-scripts @stoplight/spectral-cli@6.17.1 lint --ruleset .spectral.yaml --fail-severity=warn docs/openapi.json
```

Every run fetches the ruleset from raw.githubusercontent.com, so the lint fails when that host
does not answer.

Known limits:

- The ruleset checks OpenAPI 3 only. On a Swagger 2.0 document Spectral reports
  `unrecognized-format`; pass `--ignore-unknown-format` to skip such a document instead.
- The QUERY rules need an OpenAPI 3.2 document; a 3.0 or 3.1 one cannot declare QUERY, so
  only the POST-search rules apply to it.
- The search detector goes by path name and the plural check by the last letter before
  `{param}`; both are heuristics and report at `info`.
- The error-body rule accepts Problem Details or `{errorCode, errorMessage}` without checking
  which one a given API version must use. Composed bodies (`oneOf`/`anyOf`/`allOf`) are skipped.
- Not checked: that QUERY and POST share their schemas, the values of `Accept-Query` and
  `Allow`, server variable values other than the default, and OAS 3.2 `additionalOperations`.
- Rules skip `x-` keys where a path or a response is expected, but the camelCase check still
  looks at JSON schemas nested inside `x-` members.
- The lint reads the documented responses, not the real ones. springdoc copies
  `@RestControllerAdvice` statuses onto every operation and leaves out statuses a handler returns
  through `ResponseEntity`; a wrong runtime status needs a MockMvc test.
- The error-body rule checks which properties are declared, not that they are `required`.
- A resource addressed by a query parameter (`?sshUrl=`) is not checked against 1.4.
- Under `paths` the camelCase check reads only media types whose name contains `json`, so an
  inline schema under `*/*` is not checked; a `$ref`'d one is, through `components.schemas`.
- A finding on a `$ref`'d schema is reported once, at the schema, without the responses using it.

## History

Until 3.2.0 the plugin lived in [octopus-base](https://github.com/octopusden/octopus-base)
under `gradle-quality-plugin/` and was released together with it. Its history was
carried over here; `octopusden/octopus-base#NNN` in commit messages refers to pull
requests in that repository.

Consumer wiring, tool versions and report paths are still documented in octopus-base:

- [Octopus JVM Style Guidelines](https://github.com/octopusden/octopus-base/blob/main/docs/Octopus%20JVM%20Style%20Guidelines.md)
- [Octopus Quality Plugin CI Reference](https://github.com/octopusden/octopus-base/blob/main/docs/Octopus%20Quality%20Plugin%20CI%20Reference.md)

## Build

```shell
./gradlew build                                              # compile + tests
./gradlew detekt ktlintCheck koverXmlReport koverVerify      # the plugin's own quality gates
```

JDK 17 to run Gradle; the plugin targets Java 11 bytecode.

## Release

Run the **Gradle Release** workflow (Actions → Gradle Release → Run workflow) on `main`. It runs the
quality gates (detekt, ktlint, Kover) first and releases only if they pass. Inputs:

- `increment-version-level` — `patch` / `minor` / `major`, bumped from the latest `vX.Y.Z` tag;
- `dry-run` — rehearse without publishing, tagging or registering;
- `resume-deployment-id` — only to recover a run that failed after the upload, with the id the
  failed run printed as `RELEASE_PUBLISH_RESUME_DEPLOYMENT_ID`. Do not plainly re-run such a run:
  it would upload the same version twice.

Recovering a run that failed after the upload:

- If another release run is waiting in the `release` queue, cancel it first. It starts as soon as
  the failed run ends, computes the same version (no tag was created) and uploads it again.
- Dispatch the resume with the same `increment-version-level`: the version is recomputed from the
  latest tag, and the Portal refuses a deployment whose version does not match.
- Resume before anything else is merged into `main`. The resume run tags the commit it checks out,
  so a newer `main` would get a tag on a commit that was never built. If `main` has moved, dispatch
  from a branch created at the failed run's "Built commit".

The release publishes to Maven Central through the Central Portal, tags the commit, creates the
GitHub release and registers the version in octopus-release-log, which triggers TeamCity
`[p] octopus-quality-gates` → Release Post Processing.
