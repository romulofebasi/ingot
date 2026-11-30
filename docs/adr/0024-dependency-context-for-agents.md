# ADR 0024: Dependency context for agents through MCP

## Status

Proposed

## Date

2026-11-30

## Context

Coding agents invent library APIs because they do not see the exact version a project uses. Ingot already holds the hash-verified source of every locked dependency on disk. Soma runs agents with pinned context; Synapse keeps governed operational memory. Both speak the Model Context Protocol.

## Decision

1. `ingot mcp` serves MCP over stdio with read-only tools: graph, why (ING-48), outdated, API diff (ADR-0021) and source lookup at the locked commit, plus resources for the manifest and the lock.
2. Every answer states the commit and content hash it was read from.
3. Changes (update, patch) are returned as proposals that a person applies; the server never writes to the project.
4. Decisions such as a pin or a fork through `provides` can be recorded in Synapse as governed records.

## Consequences

### Positive

- Agents read real dependency code instead of guessing.
- A concrete integration point between Ingot, Soma and Synapse.

### Negative

- A new protocol surface to maintain.

### Risks

- Prompt injection through dependency source read by an agent. Mitigation: read-only tools, provenance on every answer, and no write tools.

## Alternatives Considered

- An Ingot-specific agent: duplicates Soma.

## References

- Tracking: [ING-52](https://github.com/romulofebasi/ingot/issues/97)
- [Brainstorm of 2026-11-30](../roadmap-ideas.md)
