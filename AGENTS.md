# AGENTS.md

Guidance for AI coding agents (and humans) working in this repository.

## What this repository is

The Kotlin and Spring implementation of the **Parties** add-on module of Eolent (hub [ADR 0013](https://github.com/eolent/eolent/blob/main/docs/adr/0013-add-on-modules.md)), on PostgreSQL and MySQL. The specification lives in the hub, [eolent/eolent](https://github.com/eolent/eolent): the PRD `docs/prd/parties.md`, the ERD `docs/erd/parties.md`, the API conventions and the ADRs. When this code and the specification disagree, the specification wins, and the fix is a pull request in one of the two repositories, not a silent difference. The .NET implementation, [eolent-parties-dotnet](https://github.com/eolent/eolent-parties-dotnet), has the same manifest, operations, permissions and OpenAPI contract; the test that compares them comes with the API (plan item 4), and `dotnet-ref.txt` names the .NET commit it compares with.

The kernel is **not** here: this repository uses the released `com.eolentislabs.eolent` artifacts from Maven Central (from [eolent-kotlin](https://github.com/eolent/eolent-kotlin)). Something the module needs from the kernel is a change in eolent-kotlin first, released, then taken here by raising `eolent-kernel` in `gradle/libs.versions.toml`.

## Layout

```
settings.gradle.kts, build.gradle.kts, gradle.properties   the version of every artifact is gradle.properties' version
gradle/libs.versions.toml     every dependency version, only here (eolent-kernel: the kernel release this builds on)
build-logic/                  the shared Gradle plugins (explicit API, warnings as errors, ktlint, detekt, publication)
parties/eolent-parties-domain, -contracts, -application, -infrastructure, -api, eolent-parties   the module's layers and its artifact
parties/eolent-parties-load   the writers for a load program (hub spec/load.md); never a dependency of a web application
```

Layer rules (checked by `ArchitectureTest`): the domain and the contracts import no framework; the application layer imports no Spring, JPA, JDBC or web type (Jackson trees are allowed there on purpose: the kernel's audit change sets are computed from them); the infrastructure layer does not use the api layer; projects depend only inwards.

## Versions

- One version for every artifact (`version` in `gradle.properties`), and the `version` of the module manifest equals it (`checkManifestVersions`).
- While the major version is `0`, a version of Parties supports one kernel minor: `0.2.x` needs a `0.2` kernel.
- **Releases are the maintainers' decision.** Do not create tags, run the release workflow or publish anything.

## Rules

1. Warnings are errors. Do not suppress an analyzer to make the build pass; fix the code.
2. A new dependency must be permissive (hub ADR 0005); add its version to `gradle/libs.versions.toml` only; `./gradlew checkLicense` checks it.
3. Sign off every commit (`git commit -s`); the DCO check rejects unsigned commits.
4. Never commit secrets, credentials, tokens or personal data. Sample data uses invented names and the domains `example.com`, `*.example` and `*.test`.
5. Keep pull requests small and tied to one plan item.
6. This repository is public. A file, test or commit message names no customer, employer, internal project or private repository, and holds no path of a machine.
7. Before you build a new feature, check the hub's [list of planned commercial add-ons](https://github.com/eolent/eolent/blob/main/docs/free-and-commercial.md#planned-commercial-add-ons). A feature on it is not added to the open-source repositories; tell the person you work for instead (hub [ADR 0028](https://github.com/eolent/eolent/blob/main/docs/adr/0028-commercial-features-and-contributions.md)).

## Import

`PartiesImports` (the api module) says what a row of an imported company or person is (hub `spec/import.md`); the kernel does the rest. A row is the body of the create request and goes through the create use case, so a new rule of a create holds for imports without a change there. A new property of a create request is added to the properties and the reader of its row. The key that skips an existing record is the registration number with its country, and the e-mail address of a person. A create that gets an effect outside the unit of work (a message, a file, a call) may not stay importable.

## Checks before proposing a change

```bash
./gradlew build                          # tests run on PostgreSQL 18 (Docker)
./gradlew test -Peolent.db=mysql:9.7     # the same tests on MySQL
./gradlew checkLicense
```
