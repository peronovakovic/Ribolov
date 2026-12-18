package ba.ribolov.access.api;

/** Authentication information only; it never grants organization or business permissions. */
public record SessionView(String subject, String displayName, String accountUrl) {
    /** {@code accountUrl} is the identity provider's page where the user changes their password; null when unknown. */
    public static SessionView of(String subject, String displayName, Object issuer) {
        String base = issuer == null ? "" : issuer.toString().replaceAll("/+$", "");
        return new SessionView(subject, displayName, base.startsWith("http") ? base + "/account" : null);
    }
}
