# Vendored SBOM schemas (test only)

`SbomCommandTest` validates the documents of `ingot sbom` against these official schemas,
offline. They are copied unchanged; update them only together with the format version Ingot
writes (docs/sbom.md).

| File | Source | License |
| :-- | :-- | :-- |
| `cyclonedx/bom-1.6.schema.json` | <https://raw.githubusercontent.com/CycloneDX/specification/1.6.2/schema/bom-1.6.schema.json> | Apache-2.0 (CycloneDX specification) |
| `cyclonedx/spdx.schema.json` | <https://raw.githubusercontent.com/CycloneDX/specification/1.6.2/schema/spdx.schema.json> | Apache-2.0 (CycloneDX specification) |
| `cyclonedx/jsf-0.82.schema.json` | <https://raw.githubusercontent.com/CycloneDX/specification/1.6.2/schema/jsf-0.82.schema.json> | Apache-2.0 (CycloneDX specification) |
| `spdx/spdx-2.3.schema.json` | <https://raw.githubusercontent.com/spdx/spdx-spec/v2.3/schemas/spdx-schema.json> | CC-BY-3.0 (SPDX specification) |

All are JSON Schema draft-07, which json-schema-validator 1.5.x supports. The CycloneDX schema
refers to the other two by relative `$ref`; the test maps `http://cyclonedx.org/schema/` to this
directory, so nothing is downloaded.
