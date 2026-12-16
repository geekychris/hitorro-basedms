package com.hitorro.basedms.rendition;

/** Thrown by {@link RenditionService} (rendition management); the HTTP layer maps it to a status. */
public class NoSuchRenditionException extends RuntimeException {
    public NoSuchRenditionException() {
        super("no such rendition");
    }

    public NoSuchRenditionException(String message) {
        super(message);
    }
}
