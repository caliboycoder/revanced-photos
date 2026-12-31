package dev.revancedphotos.pixeltools;

import java.io.IOException;

/**
 * A shared album or one of its photos cannot be read, for a reason the person can understand. The message is
 * written for the screen. No Android classes.
 */
final class AlbumException extends IOException {
    enum Reason {
        /** Deleted, expired, or sharing was turned off. */
        NOT_FOUND("The album was not found. It may have been deleted, or sharing may have been turned off."),
        /** Shared with particular people, or behind a sign-in. */
        AUTH("This album is not open to everyone with the link. It may be shared with particular people only."),
        /** Not a link this app can read. */
        UNSUPPORTED("This is not a shared album link that can be read here."),
        /** The service answered with something unexpected. */
        SERVER("The service answered in a way this app does not understand. It may have changed."),
        /** A reference to a photo that is not one this app made. */
        INVALID("The reference to this photo is not valid.");

        final String message;

        Reason(String message) {
            this.message = message;
        }
    }

    final Reason reason;

    AlbumException(Reason reason) {
        super(reason.message);
        this.reason = reason;
    }

    AlbumException(Reason reason, String message) {
        super(message);
        this.reason = reason;
    }

    /** What an HTTP status other than the expected one means for the album. */
    static AlbumException forStatus(int status) {
        if (status == 401 || status == 403) return new AlbumException(Reason.AUTH);
        if (status == 404 || status == 410) return new AlbumException(Reason.NOT_FOUND);
        return new AlbumException(Reason.SERVER, "The service answered with HTTP " + status + ".");
    }
}
