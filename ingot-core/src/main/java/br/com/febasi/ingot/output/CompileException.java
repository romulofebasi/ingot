package br.com.febasi.ingot.output;

import br.com.febasi.ingot.IngotException;

/** A package that does not compile in binary mode, with javac's errors in the message. */
public final class CompileException extends IngotException {
    private static final long serialVersionUID = 1L;

    private final String path;

    CompileException(String path, String message) {
        super(message);
        this.path = path;
    }

    /** The package that does not compile. */
    public String path() {
        return path;
    }
}
