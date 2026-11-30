# ADR 0019: Apache 2.0, owned by Febasi, with DCO contributions and a trademark policy

## Status

Accepted

## Date

2026-11-30

## Context

Ingot is about to become public (ING-18). Package names, the Gradle plugin id and the Maven
groupId already use `br.com.febasi.ingot` (ADR-0007), so the namespace stays. What was open:
the license, who owns the copyright, how outside contributions are accepted, how the name is
protected, how decisions are made, and where the repository lives.

The audience is companies building on the JVM. Their legal review approves Apache 2.0 by
default: Gradle, Maven, Maven Resolver, Spring, Kotlin and JUnit use it. Copyleft licenses
(GPL, AGPL) and source-available licenses (BSL) slow or block that adoption. MIT is simple but
grants no patent license.

## Decision

1. **License: Apache License 2.0** for all code and documentation in the repository
   (`LICENSE`, unmodified text from apache.org), with a `NOTICE` file.
2. **Copyright holder: Febasi.** Files carry no per-file headers; `NOTICE` and `LICENSE` cover
   the repository.
3. **Contributions under the Developer Certificate of Origin**, not a CLA. Every commit of a pull
   request carries `Signed-off-by` for its author, checked by the `DCO` workflow. Contributions
   are licensed inbound as outbound (Apache 2.0, section 5). A CLA would allow relicensing, which
   Febasi does not plan; it would also deter contributors.
4. **Trademarks: [TRADEMARKS.md](../../TRADEMARKS.md).** The license grants no trademark rights
   (section 6). The name, marks and positioning identify the official project; forks are welcome
   under another name; badges and nominative uses are free.
5. **Governance: [GOVERNANCE.md](../../GOVERNANCE.md).** Lazy consensus with maintainer approval,
   ADRs for contracts, the lead maintainer decides when consensus fails, popularity is a signal and
   not a vote.
6. **Repository: the `febasi-labs` GitHub organization**, transferred when the repository is made
   public, following [docs/maintainers/going-public.md](../maintainers/going-public.md). The
   repository settings (rulesets, required checks and reviews, security features) are code:
   `scripts/repo-settings.sh`.

## Consequences

### Positive

- No license obstacle to adoption by companies; an explicit patent grant protects users and Febasi.
- The DCO keeps contributing as easy as `git commit -s`.
- The trademark policy prevents a modified "Ingot" from borrowing the trust the lockfile builds.
- Settings as a script make the public repository reproducible and reviewable.

### Negative

- Without a CLA, relicensing later needs every contributor's consent.
- Apache 2.0 allows proprietary forks; only the name is protected.

### Risks

- The name "Ingot" may conflict with an existing registration. Mitigation: a trademark search in
  classes 9 and 42 (INPI, and USPTO or EUIPO if relevant) before the public launch, listed in the
  going-public checklist.

## Alternatives Considered

- MIT: no patent grant.
- MPL 2.0 or EPL 2.0: file-level copyleft adds review friction for little benefit to a tool.
- GPL or AGPL: blocks the corporate adoption Ingot targets.
- BSL or another source-available license: not open source; at odds with a dependency manager
  meant to be a shared foundation.
- A CLA: allows relicensing, deters contributors; not needed for the plan.

## References

- Tracking: [ING-18](https://github.com/romulofebasi/ingot/issues/18)
- [ADR-0007](0007-own-build-toolchain-and-namespace.md)
