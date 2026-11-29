## Change

Describe the problem, resulting behavior, and task id. Link the issue and scoping
ADR where applicable.

## Documentation

Does this change require new documentation or an update to existing documentation? List what was updated
(README, ADRs, runbooks, CLAUDE.md or AGENTS.md, roadmap, docs site, user-facing copy), or state
why nothing needed to change. Required: an empty answer blocks review.

## Verification

For a behavior change, include:

- Requirement/scenario and test identities.
- RED assertion, exact command, and incorrect baseline or production diff.
- Complete relevant suite and required quality commands, scope, and results.
- Executed independent mutation: production diff, unchanged test hashes,
  killed/survived/invalid result, stated in this pull request (captures stay
  local and are never committed, ADR-0003).
- Remaining limits, unavailable checks, and surviving mutants.

For editorial or mechanical changes without observable behavior, state the
applicable review or syntax checks. Do not manufacture RED. Keep sensitive logs
out of public attachments.
