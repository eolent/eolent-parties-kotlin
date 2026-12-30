# eolent-parties-kotlin

The **Parties** add-on module of [Eolent](https://github.com/eolent/eolent) for Kotlin and Spring Boot, on PostgreSQL and MySQL: companies, people and who works where, the shared "who is the customer, the supplier or the contact" concept that other modules point at by id.

It is the Kotlin implementation of the specification in the hub (PRD `docs/prd/parties.md`, ERD `docs/erd/parties.md`, [ADR 0013](https://github.com/eolent/eolent/blob/main/docs/adr/0013-add-on-modules.md)), next to [eolent-parties-dotnet](https://github.com/eolent/eolent-parties-dotnet) and eolent-parties-react. It has the same manifest, operations and permissions as the .NET module and serves the same OpenAPI contract; `ContractTest` compares the manifest and the OpenAPI description with copies of the .NET files. The Czech messages are as partial as the .NET module's: a missing key falls back to English.

It builds on the released artifacts of [eolent-kotlin](https://github.com/eolent/eolent-kotlin) (Maven Central, group `com.eolentislabs.eolent`); the kernel is not here.

## Status

Alpha, in development. Nothing is released or published yet. The plan is eolent-kotlin's [`docs/plans/parties-kotlin.md`](https://github.com/eolent/eolent-kotlin/blob/main/docs/plans/parties-kotlin.md).

`eolent-parties-load` writes an old system's records into the module (hub `spec/load.md`): a load program imports `PartiesLoadConfiguration`; a web application never depends on it.

## Build

JDK 25 and Docker (the data tests start PostgreSQL and MySQL with Testcontainers).

```bash
./gradlew build                     # compile (warnings are errors), ktlint, detekt, tests on PostgreSQL 18
./gradlew test -Peolent.db=mysql:9.7
```

Licence: Apache-2.0.
