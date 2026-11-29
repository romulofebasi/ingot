package br.com.febasi.ingot.source;

import br.com.febasi.ingot.version.Version;

/** A version tag and the commit it points at (annotated tags are peeled). */
public record TaggedVersion(Version version, String tag, String commit) {}
