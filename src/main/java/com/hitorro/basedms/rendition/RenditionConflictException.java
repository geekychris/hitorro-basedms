package com.hitorro.basedms.rendition;

/** Thrown by {@link RenditionService} (rendition management); the HTTP layer maps it to a status. */
public class RenditionConflictException extends RuntimeException {
    public RenditionConflictException() {
        super("a rendition of that format and modifier exists already (delete it first)");
    }

    public RenditionConflictException(String message) {
        super(message);
    }
}
