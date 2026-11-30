# Roadmap ideas after v0.7.0

A review of what Ingot could do next, held on 2026-11-30 against the Febasi product family:
Soma (agents with pinned context), Synapse (operational memory with explicit integrity),
Eved (developer operations hub), Vero (events in your own environment) and Identity
(sign-in for people and services). The common thread of the family is **integrity with
evidence, and data that stays in the customer's environment**. Ingot already is that thread
for dependencies; the ideas below extend it instead of turning Ingot into a build tool.

Positioning stays verbatim: **Git-native dependencies for the JVM. Drop-in for Gradle and
Maven.** The supply chain work below is the "why" behind it, and extends the brand line:
pinned by tag, sealed by hash, signed by the maintainer.

## Accepted, with milestones

| Idea | Problem it solves | Issue | Scope |
| :-- | :-- | :-- | :-- |
| `ingot why` and `why-not` | "Why 1.4.2, why not 2.0" is archaeology in Gradle and Maven | ING-48, v0.8.0 | |
| SBOM and license policy | Regulation and procurement ask for SBOMs; the lock already holds the data | ING-49, v0.8.0 | [ADR-0023](adr/0023-sbom-and-license-policy.md) |
| Signed tags and a trust policy | The lock proves content, not who published the tag | ING-50, v0.9.0 | [ADR-0022](adr/0022-signed-tags-and-trust-policy.md) |
| `ingot release` with verified semver | MVS assumes honest semver; JVM libraries break APIs in minors | ING-51, v0.9.0 | [ADR-0021](adr/0021-verified-semantic-versioning.md) |
| `ingot mcp` | Agents invent library APIs; Ingot has the exact source locally | ING-52, v1.1.0 | [ADR-0024](adr/0024-dependency-context-for-agents.md) |
| `ingot patch` | A dependency bug forces a fork and a release | ING-53, v1.1.0 | [ADR-0025](adr/0025-local-patches.md) |
| Organization index, in Eved | "Who uses money-java below 1.4.3" spans hundreds of repositories | ING-54, v1.2.0 | [ADR-0026](adr/0026-organization-dependency-index.md) |
| Verify published binaries | Nobody checks that a Central jar was built from its tag | ING-55, v1.2.0 | [ADR-0022](adr/0022-signed-tags-and-trust-policy.md) |

The order puts cheap, immediately useful work first (v0.8.0), then the differentiator that
no JVM tool offers together: signed provenance plus verified compatibility (v0.9.0).

## Considered, not scheduled

- **`ingot doctor`** for classpath hell: duplicate classes, split packages, JPMS conflicts,
  packages that need a newer JDK. Useful and cheap, but a diagnostic, not a differentiator.
- **Build metrics to the organization's own Vero**, strictly opt-in and only to an endpoint the
  organization runs. Never to Febasi: that would contradict
  [ADR-0015](adr/0015-freshness-without-phoning-home.md).
- **Short-lived git credentials for CI through Identity**, exchanging the CI provider's OIDC
  token for minutes-long credentials instead of personal access tokens. A real pain, but it
  depends on Identity's maturity and competes with GitHub Apps.

## Declined

- **A hosted Ingot registry.** It contradicts "git is the registry". The organization index
  is metadata in the organization's own storage, not a registry.
- **Plugins or hooks in standalone mode.** The path that made Maven and Gradle what they are;
  see the non-goals in [GOVERNANCE.md](../GOVERNANCE.md).
- **Telemetry to Febasi.** Trust is the product.
