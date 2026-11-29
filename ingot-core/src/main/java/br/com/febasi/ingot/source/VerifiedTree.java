package br.com.febasi.ingot.source;

import br.com.febasi.ingot.manifest.Manifest;

/**
 * A source tree that an earlier {@link PackageSource#materialize} hashed and recorded, with
 * the package manifest read from it at that time (docs/lockfile.md, "Verify once").
 */
public record VerifiedTree(Materialized tree, Manifest manifest) {}
