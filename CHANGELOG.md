# Changelog

All notable changes to this repository. The format follows [Keep a Changelog](https://keepachangelog.com); versions follow [SemVer](https://semver.org).

## [Unreleased]

## 0.2.0-alpha.9

The first release of Parties for Kotlin, on the shared version line with eolent-kotlin, eolent-dotnet and eolent-react `0.2.0-alpha.9` (hub ADR 0024). Built on the released kernel `0.2.0-alpha.9`.

- The Kotlin implementation of the Parties add-on module (plan: eolent-kotlin `docs/plans/parties-kotlin.md`).

**Upgrade:** there is no earlier release on Maven Central, so a new installation adds `com.eolentislabs.eolent:eolent-parties:0.2.0-alpha.9`. For a build of this repository:

- Change the version of `eolent-parties` to `0.2.0-alpha.9` (the one version for all of Eolent, hub ADR 0024); it needs the `0.2.0-alpha.9` kernel. The previous build was on the `0.2.0-alpha.6` kernel; nothing in the module changed for the move.
