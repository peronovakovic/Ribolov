package ba.ribolov.access.api;

import org.springframework.security.access.AccessDeniedException;

/** Thrown when an operation needs a session authenticated with the second factor, or a fresh one. */
public class ReauthenticationRequired extends AccessDeniedException {
    public ReauthenticationRequired() { super("Za ovu radnju obnovite prijavu uz drugi faktor."); }
}
