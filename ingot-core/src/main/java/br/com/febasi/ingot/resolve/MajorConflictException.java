package br.com.febasi.ingot.resolve;

import br.com.febasi.ingot.IngotException;

/**
 * Two majors of one package are required in the graph (ADR-0003). Editor tooling uses
 * {@link #path()} to point at the requirement instead of parsing the message.
 */
public final class MajorConflictException extends IngotException {
    private static final long serialVersionUID = 1L;

    private final String path;

    public MajorConflictException(String path, String message) {
        super(message);
        this.path = path;
    }

    /** The package path required at two majors. */
    public String path() {
        return path;
    }
}
