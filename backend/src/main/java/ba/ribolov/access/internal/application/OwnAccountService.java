package ba.ribolov.access.internal.application;

import ba.ribolov.access.api.OwnAccounts;
import ba.ribolov.access.api.PortalAccounts;
import ba.ribolov.access.model.ApplicationUser;
import jakarta.persistence.EntityManager;
import java.time.Instant;
import java.util.Optional;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Component
@Transactional(propagation = Propagation.MANDATORY)
class OwnAccountService implements OwnAccounts {
    private final EntityManager em;
    private final boolean databaseContext;
    OwnAccountService(EntityManager em, @Value("${ribolov.database.identity-context:true}") boolean databaseContext) {
        this.em = em; this.databaseContext = databaseContext;
    }

    public Optional<ApplicationUser> account(PortalAccounts.Caller caller) {
        bind(caller);
        return em.createQuery("select u from ApplicationUser u where u.issuer = :issuer and u.subject = :subject and u.active = true",
                        ApplicationUser.class)
                .setParameter("issuer", caller.issuer()).setParameter("subject", caller.subject()).getResultStream().findFirst();
    }

    public ApplicationUser ensureAccount(PortalAccounts.Caller caller) {
        return account(caller).orElseGet(() -> create(caller));
    }

    public Optional<Photo> photo(PortalAccounts.Caller caller) {
        return account(caller).map(user -> em.find(AccountPhoto.class, user.getId()))
                .map(photo -> new Photo(photo.getContentType(), photo.getContent(), photo.getUpdatedAt()));
    }

    public java.util.Map<java.util.UUID, Instant> photoUpdates(java.util.Collection<java.util.UUID> users) {
        if (users.isEmpty()) return java.util.Map.of();
        var found = new java.util.HashMap<java.util.UUID, Instant>();
        em.createQuery("select p.userId, p.updatedAt from AccountPhoto p where p.userId in :users", Object[].class)
                .setParameter("users", users).getResultList()
                .forEach(row -> found.put((java.util.UUID) row[0], (Instant) row[1]));
        return found;
    }

    @SuppressWarnings("unchecked")
    public java.util.List<PublicUser> searchUsers(String foldedSearch, int size) {
        if (foldedSearch == null || foldedSearch.isBlank()) return java.util.List.of();
        java.util.List<Object[]> rows = em.createNativeQuery("SELECT id, name FROM access.search_users(CAST(?1 AS varchar), ?2)")
                .setParameter(1, foldedSearch).setParameter(2, size).getResultList();
        return rows.stream().map(row -> new PublicUser((java.util.UUID) row[0], (String) row[1])).toList();
    }

    public Optional<String> publicName(java.util.UUID user) {
        Object name = em.createNativeQuery("SELECT access.public_user_name(?1)").setParameter(1, user).getSingleResult();
        return Optional.ofNullable((String) name);
    }

    public Optional<Photo> photoOf(java.util.UUID user) {
        return Optional.ofNullable(em.find(AccountPhoto.class, user))
                .map(photo -> new Photo(photo.getContentType(), photo.getContent(), photo.getUpdatedAt()));
    }

    public Instant changePhoto(PortalAccounts.Caller caller, byte[] image, Instant now) {
        String type = image == null ? null : imageType(image);
        var user = ensureAccount(caller);
        var current = em.find(AccountPhoto.class, user.getId());
        if (image == null) {
            if (current != null) em.remove(current);
            em.flush();
            return null;
        }
        if (current == null) em.persist(current = new AccountPhoto(user, type, image, now));
        else current.replace(type, image, now);
        em.flush();
        return current.getUpdatedAt();
    }

    /** The caller's identity alone, apart from every role, address and link. */
    private void bind(PortalAccounts.Caller caller) {
        if (caller == null || caller.issuer() == null || caller.issuer().isBlank() || caller.subject() == null || caller.subject().isBlank())
            throw new AccessDeniedException("Identitet nije potvrđen.");
        if (!databaseContext) return;
        em.createNativeQuery("""
                select set_config('ribolov.issuer', :issuer, true), set_config('ribolov.subject', :subject, true),
                       set_config('ribolov.own_account', 'on', true), set_config('ribolov.site_reader', '', true),
                       set_config('ribolov.verified_email', '', true), set_config('ribolov.auth_time', '', true),
                       set_config('ribolov.assignment_id', '', true), set_config('ribolov.operation_assignment_id', '', true),
                       set_config('ribolov.invitation_hash', '', true), set_config('ribolov.account_invitation_hash', '', true)
                """).setParameter("issuer", caller.issuer()).setParameter("subject", caller.subject()).getSingleResult();
    }

    /** A local account without a role, for a user who signed in but has none yet; a deactivated one is never reopened. */
    private ApplicationUser create(PortalAccounts.Caller caller) {
        // Serialize creation of the same issuer/subject across simultaneous requests.
        if (databaseContext) em.createNativeQuery("select pg_advisory_xact_lock(hashtextextended(:identity, 0))")
                .setParameter("identity", caller.issuer() + "\n" + caller.subject()).getSingleResult();
        var again = account(caller);
        if (again.isPresent()) return again.get();
        // A deactivated account is hidden from its own user; the database says whether there is one.
        boolean closed = databaseContext ? (Boolean) em.createNativeQuery("select access.own_account_closed()").getSingleResult()
                : em.createQuery("select count(u) from ApplicationUser u where u.issuer = :issuer and u.subject = :subject and u.active = false", Long.class)
                        .setParameter("issuer", caller.issuer()).setParameter("subject", caller.subject()).getSingleResult() > 0;
        if (closed) throw new AccessDeniedException("Nalog nije aktivan.");
        var user = new ApplicationUser(caller.issuer(), caller.subject());
        String name = caller.displayName() == null || caller.displayName().isBlank() ? caller.email() : caller.displayName();
        user.updateProfile(name == null || name.isBlank() ? "Korisnik" : name, true);
        em.persist(user);
        em.flush();
        return user;
    }

    /** The type comes from the image's own signature, never from what the client claims. */
    private static String imageType(byte[] image) {
        if (image.length == 0 || image.length > AccountPhoto.MAX_BYTES)
            throw new IllegalArgumentException("Slika mora biti veličine do 256 KB.");
        if (startsWith(image, 0, 0x89, 'P', 'N', 'G', 0x0D, 0x0A, 0x1A, 0x0A)) return "image/png";
        if (startsWith(image, 0, 0xFF, 0xD8, 0xFF)) return "image/jpeg";
        if (startsWith(image, 0, 'R', 'I', 'F', 'F') && startsWith(image, 8, 'W', 'E', 'B', 'P')) return "image/webp";
        throw new IllegalArgumentException("Slika mora biti PNG, JPEG ili WebP.");
    }
    private static boolean startsWith(byte[] data, int offset, int... signature) {
        if (data.length < offset + signature.length) return false;
        for (int i = 0; i < signature.length; i++) if ((data[offset + i] & 0xFF) != signature[i]) return false;
        return true;
    }
}
