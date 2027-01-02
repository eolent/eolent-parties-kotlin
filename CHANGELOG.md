# Changelog

All notable changes to this repository. The format follows [Keep a Changelog](https://keepachangelog.com); versions follow [SemVer](https://semver.org).

## [Unreleased]

### Added

- **A namesake is a warning that a person may confirm** (hub `spec/warnings.md`, PRD P3). The refusal `Parties.Person.NameExists` carries a `confirm` key for who holds `Parties.People.ConfirmDistinct`; the same request with `Eolent-Confirm: <key>` saves the person, records the confirmed pair and lists the warning in the audit entry. `confirmDistinct` works as before. The message no longer names `confirmDistinct`.
- **A tax number is taken once per tenant, with or without the country prefix** (PRD C6). Companies that shared one before stay; `filter[duplicateTaxNumber]=true` on the list of companies shows them. A search finds a tax number with and without its prefix.
- **A company can be created linked to a person** (`personId`, PRD C7); the response of a company carries `personId`, and a change takes it too. Linking needs `Parties.People.Read`.
- **Further registration numbers of a company** (PRD C8): VAT registrations abroad, a domestic tax number, EORI, LEI, GLN, a data box and others, with operations to add, change and remove them. The lookup carries them.
- **`PartyWriter`**: what another module creates people, companies and memberships with, idempotent by the id it chooses (PRD K5 to K7).

### Changed

- **A search of companies and people says when it is cut.** `q` on `GET /api/v1/companies` and `/people` is now a condition of the list: it pages with `cursor` and `nextCursor`, counts with `includeTotal`, and its matches are ordered as the list is, newest first (before: by name, one page, `nextCursor` always `null`). `list` and `count` of the stores and services take the search text, so an implementation of `CompanyStore` or `PersonStore` follows. The search of the module's Contracts is as before.
- **Nobody is put or kept under a membership that ends before theirs** (PRD M6): creating a membership under an ended manager, moving one there, extending it past the manager's end or reopening it is refused with `Parties.Membership.ManagerEnded`, also when the manager is ended at the same moment. Memberships already in this state stay. **Calls that were accepted before are refused**, so an integration that writes memberships handles the new code.
- **Erasing a person clears the position of their memberships** (PRD D6), and a position is not written for an erased person afterwards.
- Linking a company to a person now needs `Parties.People.Read`, on a change too.
- For code that implements the stores itself: `ErasureStore.removePairsOf` returns the number of rows it removed.
- For code that builds the services itself: `CompanyService` takes a `PersonLinkGuard`, `ErasureService` takes the `MembershipStore`, and an implementation of `CompanyStore` has new members.
- Deactivating an erased company succeeds and changes nothing, and the audit log records the removal of each address of an erased company (PRD D3), as the .NET module does.

### Fixed

- **The confirmation that two people with the same name are different humans is written to the audit log** (PRD P3): one entry of `Parties.PersonDistinctPair` for each of the two rows of the pair, with the two ids, who confirmed it and when, as the .NET module writes it. It was stored but not logged. Pairs confirmed before are not added to the log. An erasure that removes rows of a pair writes a delete entry for each.
- **New entries of the audit log no longer hold the personal facts of a party** (PRD D3). An entry now says that a company's name, registration number or tax number, a line, city, postal code or region of an address, or the position of a membership was set or changed (`redacted`), and not its value. It holds for every kind of company. The facts of a person were already kept out.
- The comparison with the .NET module moves to the commit of eolent-parties-dotnet with the same fix (`dotnet-ref.txt`); the OpenAPI description is unchanged, the manifest adds the sensitive properties.

**Upgrade:** the migration `V3__tax_keys_and_numbers.sql` adds the comparison form of the tax numbers, fills it for the companies that are there in batches of 1,000, adds the table of further numbers and clears the positions of the memberships of people erased before (they get a new version; no event is published). Duplicate tax numbers do not stop it: the oldest company holds each. On MySQL the account that migrates needs `CREATE ROUTINE`, because the migration runs as a procedure. MySQL keeps what a failed migration had done: remove the failed row of version 3 from `eolent_parties_schema_history` (`flyway repair`) and start the application again. The other routes are unchanged. Audit entries written by earlier versions are not changed: the log is append-only, so they keep the values they recorded, also those of records that are erased.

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
