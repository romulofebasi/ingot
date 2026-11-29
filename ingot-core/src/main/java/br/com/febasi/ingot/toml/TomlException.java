package br.com.febasi.ingot.toml;

import br.com.febasi.ingot.IngotException;

/** A syntax or shape error at a known position. The message starts with the position. */
public final class TomlException extends IngotException {
    private static final long serialVersionUID = 1L;

    private final transient Position position;

    public TomlException(Position position, String message) {
        super(position + ": " + message);
        this.position = position;
    }

    public Position position() {
        return position;
    }
}
