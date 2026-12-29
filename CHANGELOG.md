# Changelog

All notable changes to this repository. The format follows [Keep a Changelog](https://keepachangelog.com); versions follow [SemVer](https://semver.org).

## [Unreleased]

## 0.2.0-alpha.20

On the shared version line with eolent-kotlin, eolent-dotnet and eolent-react `0.2.0-alpha.20` (hub ADR 0024). Built on the released kernel `0.2.0-alpha.20`.

- Built and tested on the kernel `0.2.0-alpha.20`; the routes and the description of the module are unchanged. No change of its own since `0.2.0-alpha.19`: released with the kernel at its version (hub ADR 0024).
- The `HUB_REF` pins of the continuous integration checks moved to the hub commit the kernel `0.2.0-alpha.20` was released with.
- The comparison with the .NET module moves to the commit of eolent-parties-dotnet at its `0.2.0-alpha.20` release (`dotnet-ref.txt`); the OpenAPI description and the manifest of the .NET module are unchanged, except for the manifest's version.

**Upgrade from `0.2.0-alpha.19`:** a new installation adds `com.eolentislabs.eolent:eolent-parties:0.2.0-alpha.20`; it needs the `0.2.0-alpha.20` kernel. For a build of this repository, nothing changes but the version.

## 0.2.0-alpha.19

On the shared version line with eolent-kotlin, eolent-dotnet and eolent-react `0.2.0-alpha.19` (hub ADR 0024). Built on the released kernel `0.2.0-alpha.19`.

- Built and tested on the kernel `0.2.0-alpha.19`; the routes and the description of the module are unchanged. Released with every kernel release at the kernel's version (hub ADR 0024); no change of its own.
- The `HUB_REF` pins of the continuous integration checks moved to the current hub main.
- The comparison with the .NET module moves to the commit of eolent-parties-dotnet at its `0.2.0-alpha.19` release (`dotnet-ref.txt`); the OpenAPI description and the manifest of the .NET module are unchanged, except for the manifest's version.

**Upgrade:** a new installation adds `com.eolentislabs.eolent:eolent-parties:0.2.0-alpha.19`; it needs the `0.2.0-alpha.19` kernel. For a build of this repository, nothing changes but the version.

## 0.2.0-alpha.18

On the shared version line with eolent-kotlin, eolent-dotnet and eolent-react `0.2.0-alpha.18` (hub ADR 0024). Built on the released kernel `0.2.0-alpha.18`.

- Built and tested on the kernel `0.2.0-alpha.18`; the routes and the description of the module are unchanged.
- The module's messages in ten more languages: German, Spanish, French, Italian, Brazilian Portuguese, Polish, Dutch, Slovak, Japanese and Simplified Chinese (`i18n/*.json`), machine drafts that are unreviewed. The continuous integration check of the languages now expects all twelve.
- The continuous integration now checks this module's manifest against the API path registry of the hub, so a route, operation id, permission, event or error code that clashes with the kernel or another add-on fails the build.
- The comparison with the .NET module moves to the commit of eolent-parties-dotnet at its `0.2.0-alpha.18` release (`dotnet-ref.txt`); the OpenAPI description and the manifest of the .NET module are unchanged since the `0.2.0-alpha.15` release, except for the manifest's version.

**Upgrade:** a new installation adds `com.eolentislabs.eolent:eolent-parties:0.2.0-alpha.18`; it needs the `0.2.0-alpha.18` kernel. For a build of this repository, nothing changes but the version.

## 0.2.0-alpha.17

On the shared version line with eolent-kotlin, eolent-dotnet and eolent-react `0.2.0-alpha.17` (hub ADR 0024). Built on the released kernel `0.2.0-alpha.17`. `0.2.0-alpha.16` was never released for this module.

- Built and tested on the kernel `0.2.0-alpha.17`; no change to the module's code was needed for the move. The kernel's people lookup moved from `GET /api/v1/people` to `GET /api/v1/user-lookup` in that version, so it no longer clashes with the `/api/v1/people` route of this module, which is unchanged.
- The comparison with the .NET module stays at the commit in `dotnet-ref.txt` (the `0.2.0-alpha.15` release of eolent-parties-dotnet): the OpenAPI description and the manifest of the .NET module are unchanged since then, except for the manifest's version.

**Upgrade:** a new installation adds `com.eolentislabs.eolent:eolent-parties:0.2.0-alpha.17`; it needs the `0.2.0-alpha.17` kernel. For a build of this repository, nothing changes but the version.

## 0.2.0-alpha.15

On the shared version line with eolent-kotlin, eolent-dotnet and eolent-react `0.2.0-alpha.15` (hub ADR 0024). Built on the released kernel `0.2.0-alpha.15`.

- Built and tested on the kernel `0.2.0-alpha.15`; no change to the module's code was needed for the move.
- The comparison with the .NET module moves to the commit of eolent-parties-dotnet at its `0.2.0-alpha.15` release (`dotnet-ref.txt`); the OpenAPI description is unchanged, the manifest differs only in its version.

**Upgrade:** a new installation adds `com.eolentislabs.eolent:eolent-parties:0.2.0-alpha.15`; it needs the `0.2.0-alpha.15` kernel. For a build of this repository, nothing changes but the version.

## 0.2.0-alpha.14

On the shared version line with eolent-kotlin, eolent-dotnet and eolent-react `0.2.0-alpha.14` (hub ADR 0024). Built on the released kernel `0.2.0-alpha.14`.

- Built and tested on the kernel `0.2.0-alpha.14`; no change to the module's code was needed for the move.
- The comparison with the .NET module moves to the commit of eolent-parties-dotnet at its `0.2.0-alpha.14` release (`dotnet-ref.txt`); the OpenAPI description is unchanged, the manifest differs only in its version.

**Upgrade:** a new installation adds `com.eolentislabs.eolent:eolent-parties:0.2.0-alpha.14`; it needs the `0.2.0-alpha.14` kernel. For a build of this repository, nothing changes but the version.

## 0.2.0-alpha.13

On the shared version line with eolent-kotlin, eolent-dotnet and eolent-react `0.2.0-alpha.13` (hub ADR 0024). Built on the released kernel `0.2.0-alpha.13`. This is the first version of Parties for Kotlin on Maven Central (`0.2.0-alpha.9` was never published).

- Built and tested on the kernel `0.2.0-alpha.13`; no change to the module's code was needed for the move (Parties makes no outgoing calls, so the `OutgoingCallFailure` change of `0.2.0-alpha.12` does not touch it).
- The comparison with the .NET module moves to the commit of eolent-parties-dotnet at its `0.2.0-alpha.13` bump (`dotnet-ref.txt`); the manifest and the OpenAPI description are unchanged.

**Upgrade:** a new installation adds `com.eolentislabs.eolent:eolent-parties:0.2.0-alpha.13`; it needs the `0.2.0-alpha.13` kernel. For a build of this repository, nothing changes but the version.

## 0.2.0-alpha.9

The first release of Parties for Kotlin, on the shared version line with eolent-kotlin, eolent-dotnet and eolent-react `0.2.0-alpha.9` (hub ADR 0024). Built on the released kernel `0.2.0-alpha.9`.

- The Kotlin implementation of the Parties add-on module (plan: eolent-kotlin `docs/plans/parties-kotlin.md`).

**Upgrade:** there is no earlier release on Maven Central, so a new installation adds `com.eolentislabs.eolent:eolent-parties:0.2.0-alpha.9`. For a build of this repository:

- Change the version of `eolent-parties` to `0.2.0-alpha.9` (the one version for all of Eolent, hub ADR 0024); it needs the `0.2.0-alpha.9` kernel. The previous build was on the `0.2.0-alpha.6` kernel; nothing in the module changed for the move.
