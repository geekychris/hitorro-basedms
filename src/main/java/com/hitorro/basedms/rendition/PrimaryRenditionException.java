package com.hitorro.basedms.rendition;

/** Thrown by {@link RenditionService} (rendition management); the HTTP layer maps it to a status. */
public class PrimaryRenditionException extends RuntimeException {
    public PrimaryRenditionException() {
        super("the primary rendition (the uploaded file) cannot be deleted");
    }

    public PrimaryRenditionException(String message) {
        super(message);
    }
}
