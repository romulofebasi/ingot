# Security policy

Ingot decides which code ends up in your build, so its integrity guarantees are security
guarantees. We treat reports about them as the highest priority.

## Supported versions

Ingot is pre-1.0. Security fixes land on the latest minor release only.

| Version | Supported |
| :-- | :-- |
| Latest `0.x` minor | Yes |
| Older | No, upgrade to the latest release |

## Reporting a vulnerability

Do not open a public issue, pull request or discussion.

1. Preferred: [report it privately on GitHub](https://github.com/romulofebasi/ingot/security/advisories/new).
2. Or email **seguranca@febasi.com.br** with the subject `ingot security`.

Include the affected version, the component (CLI, Gradle plugin, Maven extension, language
server), the impact, and a minimal reproduction. Do not send real credentials.

## What counts

- A build that accepts package content that does not match the commit or SHA-256 content
  hash in `ingot.lock`.
- A moved or deleted tag being accepted silently.
- Credentials exposed in process arguments, logs, `ingot.lock`, `ingot.model/1` or error
  messages.
- Command or option injection into git through a manifest, a package URL, a tag or a path.
- Path traversal or writes outside the project and `$INGOT_HOME` from a crafted package.
- Code from a dependency running during resolution.

Bugs in a package you depend on are that package's concern; report them to its maintainers.

## What to expect

- Acknowledgement within 3 business days.
- An assessment and a planned fix date within 10 business days.
- Coordinated disclosure: a GitHub security advisory and a patch release, with credit to
  you unless you prefer otherwise. Please give us 90 days before going public.
