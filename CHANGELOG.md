# Changelog

All notable changes to this repository. The format follows [Keep a Changelog](https://keepachangelog.com); versions follow [SemVer](https://semver.org).

## [Unreleased]

### Added

- **Loading an old system** (hub `spec/load.md`): the new artifact `eolent-parties-load` has the writers of companies, further addresses, people, relationship names and memberships; a load program imports `PartiesLoadConfiguration`. What the database cannot hold is refused; a rule it does not enforce is marked and the row is loaded as it is; an erased legacy id is never loaded again, and erasing a loaded record tells the load (`ErasureService` takes a `LoadErasure`). No route, no event and no migration of this module. It needs a kernel with `eolent-kernel-load`. A plan of a load names the old rows that would be refused for a registration or tax number, a person's e-mail address or a relationship code that another has, compared as the values are stored. A loaded company takes its trade name, tax regime and state registration.
- **Import of companies and people** (PRD IM1; hub `spec/import.md`): `POST /api/v1/companies/actions/import` (`Parties.Companies.Import`) and `POST /api/v1/people/actions/import` (`Parties.People.Import`), each with the permission of the create. A row is the body of a create and is made by the same rules, also between two rows of one request; `dryRun` checks and writes nothing. A company that exists with the same registration number in its country, and a person with the same e-mail address, is skipped. A company names its person as `person`, the e-mail address. Further addresses, further numbers and memberships cannot be imported. No migration.
- **One address on a create of a company** (PRD C2): `POST /api/v1/companies`, and so a row of the import, takes `addressLine1`, `addressLine2`, `addressCity`, `addressPostalCode`, `addressRegion` and `addressCountry`. When any is filled the company gets that address as its primary registered office, in the same transaction; a refusal names the field (`/addressCountry`). No migration.
- **A refusal that names a record says which**: the `detail` of a duplicate registration, tax or further number, a company already linked to a person, a duplicate e-mail or name, an overlapping membership, a relationship name code and a legacy identifier gives the id of the record, and the refusal to end a membership with subordinates their ids, as in the .NET module.
- **A company has a trade name, a tax regime and a state registration** (PRD C1): optional free text on create, change, the answers and `PartyWriter`; cleared by erasure; their values are not written to the audit log. They are not searched, not part of the lookup and not copied into documents. **Upgrade:** the migration `V4__trade_fields.sql` adds three nullable columns.
- **A tax number is taken once per tenant, with or without the country prefix** (PRD C6). Companies that shared one before stay; `filter[duplicateTaxNumber]=true` on the list of companies shows them. A search finds a tax number with and without its prefix.
- **A company can be created linked to a person** (`personId`, PRD C7); the response of a company carries `personId`, and a change takes it too. Linking needs `Parties.People.Read`.
- **Further registration numbers of a company** (PRD C8): VAT registrations abroad, a domestic tax number, EORI, LEI, GLN, a data box and others, with operations to add, change and remove them. The lookup carries them.
- **`PartyWriter`**: what another module creates people, companies and memberships with, idempotent by the id it chooses (PRD K5 to K7).

### Changed

- **A search of companies and people says when it is cut.** `q` on `GET /api/v1/companies` and `/people` is now a condition of the list: it pages with `cursor` and `nextCursor`, counts with `includeTotal`, and its matches are ordered as the list is, newest first (before: by name, one page, `nextCursor` always `null`). `list` and `count` of the stores and services take the search text, so an implementation of `CompanyStore` or `PersonStore` follows. The search of the module's Contracts is as before.
- **Nobody is put or kept under a membership that ends before theirs** (PRD M6): creating a membership under an ended manager, moving one there, extending it past the manager's end or reopening it is refused with `Parties.Membership.ManagerEnded`, also when the manager is ended at the same moment. Memberships already in this state stay. **Calls that were accepted before are refused**, so an integration that writes memberships handles the new code.
- **Erasing a person clears the position of their memberships** (PRD D6), and a position is not written for an erased person afterwards.
- Linking a company to a person now needs `Parties.People.Read`, on a change too.
- For code that implements the stores itself: `PersonStore` has `findByEmails`; `ErasureStore.removePairsOf` returns the number of rows it removed.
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
