package br.com.febasi.ingot.intellij;

/** A command that could not run or did not succeed, with a message for the user. */
public final class IngotException extends Exception {
    private static final long serialVersionUID = 1L;

    public IngotException(String message) {
        super(message);
    }

    public IngotException(String message, Throwable cause) {
        super(message, cause);
    }
}
