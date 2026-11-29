package br.com.febasi.ingot;

/**
 * A failure the user can act on: a malformed manifest, an unresolvable graph, a lock that
 * does not match, a git error. The message is written for people and is printed as is by
 * the CLI, so it names the file, package or command involved.
 */
public class IngotException extends RuntimeException {
    private static final long serialVersionUID = 1L;

    public IngotException(String message) {
        super(message);
    }

    public IngotException(String message, Throwable cause) {
        super(message, cause);
    }
}
