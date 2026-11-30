# Governance

Ingot is a [Febasi Labs](https://febasi.com.br/products/ingot) project, licensed under
Apache 2.0 and copyrighted by Febasi. This page says who decides what, and how to take part.

## Roles

| Role | Who | Can |
| :-- | :-- | :-- |
| Contributor | Anyone who opens an issue, a discussion or a pull request | Propose anything; review anything |
| Maintainer | Listed below | Triage, review and approve pull requests in their areas, cut releases |
| Lead maintainer | Rômulo Febasi | Final say when consensus fails; maintainers list; this document |

### Maintainers

| Name | GitHub | Areas |
| :-- | :-- | :-- |
| Rômulo Febasi (lead) | `romulofebasi` | Everything |

Review assignments follow [`.github/CODEOWNERS`](.github/CODEOWNERS).

## How decisions are made

- **Day to day: lazy consensus.** A pull request that passes the required checks and has a
  maintainer's approval is merged. Anyone may object in review; an objection with a reason
  is resolved before merging.
- **Architecture and contracts: an ADR.** Changes to `ingot.toml`, `ingot.lock`,
  `ingot.model/1`, the security model or a performance budget start with an
  [architecture decision record](docs/adr/index.md), discussed in its pull request.
- **When consensus fails, the lead maintainer decides** and records the reason in the
  issue or ADR. While the project has one maintainer this is the normal path; it moves to a
  vote among maintainers once there are three or more.
- **Popularity is a signal, not a vote.** Reactions on issues and upvotes in Discussions
  help order the roadmap; they do not decide it. Scope, security and the
  [non-goals](docs/architecture.md) do.

## What Ingot will not do

Some requests are declined by design, whatever their support: executable manifests or
build scripts in packages ([ADR-0014](docs/adr/0014-toml-manifests.md)), a hosted
registry as a requirement, and anything that weakens the lock's guarantee that the code
you build is the code that was pinned. Saying no early keeps the project small and
trustworthy.

## Becoming a maintainer

Sustained, high-quality contributions (code, reviews, triage or docs) over a few months,
in good standing with the [code of conduct](CODE_OF_CONDUCT.md). Maintainers propose a new
maintainer in a pull request to this file; the lead maintainer approves. Inactive
maintainers move to an emeritus list after a year, with thanks.

## Releases and security

Releases follow [RELEASING.md](RELEASING.md) and are cut by maintainers. Vulnerabilities
are handled privately as described in [SECURITY.md](SECURITY.md).

## Changing this document

By pull request, approved by the lead maintainer.
