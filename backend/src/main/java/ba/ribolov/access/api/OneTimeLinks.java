package ba.ribolov.access.api;

import java.util.UUID;

/**
 * Unguessable one-time links derived from a server key. A module stores only the digest of a
 * link, so a database copy alone cannot be used to open one.
 */
public interface OneTimeLinks {
    /** The purpose separates links of different features; a link made for one is useless for another. */
    String token(String purpose, UUID id);

    /** @throws IllegalArgumentException when the text does not have the form of a link token */
    String digest(String token);
}
