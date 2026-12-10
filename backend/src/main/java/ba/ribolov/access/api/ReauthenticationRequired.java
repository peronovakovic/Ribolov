package ba.ribolov.access.api;

import org.springframework.security.access.AccessDeniedException;

/** Thrown when an operation needs a login made within the last few minutes. */
public class ReauthenticationRequired extends AccessDeniedException {
    public ReauthenticationRequired() { super("Za ovu radnju ponovo se prijavite."); }
}
