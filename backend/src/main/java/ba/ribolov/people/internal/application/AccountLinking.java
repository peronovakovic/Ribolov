package ba.ribolov.people.internal.application;

import ba.ribolov.access.api.OneTimeLinks;
import ba.ribolov.access.api.OperationalAccess;
import ba.ribolov.access.api.PortalAccounts;
import ba.ribolov.access.api.Role;
import ba.ribolov.notifications.api.EmailDelivery;
import ba.ribolov.people.internal.domain.AccountInvitation;
import ba.ribolov.people.internal.domain.AccountLinkCode;
import ba.ribolov.people.internal.domain.PersonEvent;
import ba.ribolov.people.model.Person;
import ba.ribolov.people.model.PersonAccount;
import jakarta.persistence.EntityManager;
import jakarta.persistence.EntityNotFoundException;
import jakarta.persistence.LockModeType;
import jakarta.persistence.OptimisticLockException;
import java.security.SecureRandom;
import java.time.Instant;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Connects a person to their own portal account. Staff invite a person whose identity they have
 * checked in person; the person accepts with a verified e-mail address and a one-time code sent to
 * that address. Knowing a membership number or a birth date is never enough.
 */
@Service
@Transactional
public class AccountLinking {
    /** Part of the signed link text, so these links are useless anywhere else. */
    static final String LINK_PURPOSE = "account-link";
    private static final SecureRandom CODES = new SecureRandom();

    /** A wrong code is counted, so the attempt is kept even though the request fails. */
    public static class WrongCode extends IllegalArgumentException {
        WrongCode(int remaining) {
            super(remaining > 0 ? "Kod nije ispravan. Preostalo pokušaja: " + remaining + "."
                    : "Kod nije ispravan. Zatražite novi kod.");
        }
    }

    /** {@code version} is the version of the person, so an identity change made meanwhile is noticed. */
    public record Invite(Long version, String email) {}
    /** {@code version} is the version of the invitation. */
    public record Change(Long version) {}
    /** {@code version} is the version of the account link. */
    public record Unlink(Long version, String reason) {}
    public record Preview(String organization, String firstName, String lastName, Instant expiresAt) {}
    public record Linked(String organization, String firstName, String lastName) {}
    public record CodeSent(Instant expiresAt, Instant resendAfter) {}

    private final EntityManager em;
    private final OperationalAccess access;
    private final PortalAccounts accounts;
    private final OneTimeLinks links;
    private final PersonRegistry registry;
    private final EmailDelivery mail;
    private final boolean databaseContext;
    public AccountLinking(EntityManager em, OperationalAccess access, PortalAccounts accounts, OneTimeLinks links,
            PersonRegistry registry, EmailDelivery mail, @Value("${ribolov.database.identity-context:true}") boolean databaseContext) {
        this.em = em; this.access = access; this.accounts = accounts; this.links = links; this.registry = registry;
        this.mail = mail; this.databaseContext = databaseContext;
    }

    public PersonRegistry.Details invite(OperationalAccess.Caller caller, UUID contextId, UUID personId, Invite request) {
        var context = access.require(caller, contextId, PersonRegistry.STAFF);
        var registration = registry.requireOwn(context, personId);
        var person = registration.getPerson();
        registry.version(person, request.version());
        var now = registry.now();
        if (currentAccount(person, LockModeType.NONE) != null) throw new IllegalStateException("Osoba već ima povezan korisnički nalog.");
        var open = em.createQuery("select i from AccountInvitation i where i.person = :person and i.acceptedAt is null and i.revokedAt is null",
                AccountInvitation.class).setParameter("person", person).setLockMode(LockModeType.PESSIMISTIC_WRITE).getResultList();
        for (var previous : open) {
            if (previous.pendingAt(now)) throw new IllegalStateException("Poziv je već poslan i još važi. Opozovite ga prije slanja novog.");
            previous.revoke(now); // An expired invitation is closed so that only one is ever open.
        }
        em.flush();
        var id = UUID.randomUUID();
        var invitation = new AccountInvitation(id, person, context, request.email(), links.digest(links.token(LINK_PURPOSE, id)), now);
        em.persist(invitation);
        em.flush();
        em.persist(PersonEvent.invited(context, invitation, now));
        em.flush();
        return registry.details(registration);
    }

    public PersonRegistry.Details revokeInvitation(OperationalAccess.Caller caller, UUID contextId, UUID personId, UUID invitationId, Change request) {
        var context = access.require(caller, contextId, PersonRegistry.STAFF);
        var registration = registry.requireOwn(context, personId);
        var invitation = invitationId == null ? null : em.find(AccountInvitation.class, invitationId, LockModeType.PESSIMISTIC_WRITE);
        if (invitation == null || !invitation.getPerson().getId().equals(personId)
                || !invitation.getOrganization().getId().equals(context.getOrganization().getId()))
            throw new EntityNotFoundException("Poziv nije dostupan.");
        if (request.version() == null || !request.version().equals(invitation.getVersion()))
            throw new OptimisticLockException("Podaci su promijenjeni. Osvježite pregled.");
        var now = registry.now();
        if (!invitation.pendingAt(now)) throw new IllegalStateException("Poziv više nije na čekanju.");
        invitation.revoke(now);
        em.flush();
        em.persist(PersonEvent.invitationRevoked(context, invitation, now));
        em.flush();
        return registry.details(registration);
    }

    /** For a wrongly connected account. The account keeps existing, but no longer represents this person. */
    public PersonRegistry.Details unlink(OperationalAccess.Caller caller, UUID contextId, UUID personId, Unlink request) {
        var context = access.require(caller, contextId, PersonRegistry.STAFF);
        if (context.getRole() != Role.ASSOCIATION_ADMIN) throw new AccessDeniedException("Vezu s nalogom prekida administrator udruženja.");
        var registration = registry.requireOwn(context, personId);
        if (request.reason() == null || request.reason().isBlank() || request.reason().strip().length() > 1000)
            throw new IllegalArgumentException("Unesite razlog promjene, najviše 1000 znakova.");
        var account = currentAccount(registration.getPerson(), LockModeType.PESSIMISTIC_WRITE);
        if (account == null) throw new IllegalStateException("Osoba nema povezan korisnički nalog.");
        if (request.version() == null || !request.version().equals(account.getVersion()))
            throw new OptimisticLockException("Podaci su promijenjeni. Osvježite pregled.");
        var now = registry.now();
        account.end(now);
        em.flush();
        em.persist(PersonEvent.unlinked(context, account, request.reason(), now));
        em.flush();
        return registry.details(registration);
    }

    /** Opening a link only shows what it would connect; nothing changes until the person confirms. */
    @Transactional(readOnly = true)
    public Preview preview(PortalAccounts.Caller caller, String token) {
        String email = recipient(caller, token);
        var invitation = find(token, false);
        requirePending(invitation, email);
        var person = invitation.getPerson();
        return new Preview(invitation.getOrganization().getName(), person.getFirstName(), person.getLastName(), invitation.getExpiresAt());
    }

    /**
     * Sends a new code to the invited address. The code is written first, so row policies are checked
     * before anything is sent; a failed delivery rolls it back. A message that arrives although saving
     * failed afterwards carries a code that is never valid.
     */
    public CodeSent sendCode(PortalAccounts.Caller caller, String token) {
        String email = recipient(caller, token);
        var invitation = find(token, true);
        requirePending(invitation, email);
        var now = registry.now();
        var latest = latestCode(invitation, caller);
        if (latest != null && now.isBefore(latest.getCreatedAt().plus(AccountLinkCode.RESEND_AFTER)))
            throw new IllegalStateException("Kod je upravo poslan. Novi kod možete zatražiti za minut.");
        String code = "%06d".formatted(CODES.nextInt(1_000_000));
        var sent = new AccountLinkCode(UUID.randomUUID(), invitation, caller.issuer(), caller.subject(), code, now);
        em.persist(sent);
        em.flush();
        try {
            // The message names the association only, like the invitation itself.
            mail.send(invitation.getEmail(), "Kod za povezivanje naloga",
                    "Kod za povezivanje vašeg naloga u portalu Ribolov s evidencijom ribolovca udruženja "
                    + invitation.getOrganization().getName() + " je:\n\n" + code + "\n\n"
                    + "Kod važi 10 minuta. Unesite ga na stranici poziva u portalu.\n\n"
                    + "Ako niste vi zatražili kod, ne prosljeđujte ga nikome i javite se udruženju.");
        } catch (RuntimeException failure) {
            // The reason is not shown or logged: it could contain the address.
            throw new IllegalStateException("Slanje koda nije uspjelo. Pokušajte ponovo za nekoliko minuta.");
        }
        return new CodeSent(sent.getExpiresAt(), sent.getCreatedAt().plus(AccountLinkCode.RESEND_AFTER));
    }

    @Transactional(noRollbackFor = WrongCode.class)
    public Linked accept(PortalAccounts.Caller caller, String token, String code) {
        String email = recipient(caller, token);
        var invitation = find(token, true);
        requirePending(invitation, email);
        var now = registry.now();
        confirm(invitation, caller, code == null ? null : code.strip(), now);
        var angler = accounts.ensureAngler(caller, now);
        var person = invitation.getPerson();
        if (!em.createQuery("select a from PersonAccount a where a.endedAt is null and (a.person = :person or a.user = :user)", PersonAccount.class)
                .setParameter("person", person).setParameter("user", angler.getUser()).getResultList().isEmpty())
            throw new IllegalStateException("Osoba već ima povezan nalog ili je vaš nalog već povezan s drugom osobom.");
        var account = new PersonAccount(person, angler.getUser(), now);
        em.persist(account);
        em.flush();
        invitation.accept(account, now);
        em.flush();
        em.persist(PersonEvent.linked(angler, invitation, account, now));
        em.flush();
        return new Linked(invitation.getOrganization().getName(), person.getFirstName(), person.getLastName());
    }

    /** Binds the transaction to the verified identity and to this one link. */
    private String recipient(PortalAccounts.Caller caller, String token) {
        String email = accounts.requireVerified(caller);
        String digest = links.digest(token);
        if (databaseContext) em.createNativeQuery("""
                select set_config('ribolov.account_invitation_hash', :hash, true), set_config('ribolov.account_invitation_worker', '', true)
                """).setParameter("hash", digest).getSingleResult();
        return email;
    }
    /** The invitation row is locked by the caller, which serializes attempts on its codes. */
    private void confirm(AccountInvitation invitation, PortalAccounts.Caller caller, String code, Instant now) {
        var latest = latestCode(invitation, caller);
        if (latest == null || !latest.usableAt(now))
            throw new IllegalStateException("Kod je istekao, iskorišten ili nije zatražen. Zatražite novi kod.");
        if (!latest.matches(code)) {
            latest.failed();
            em.flush();
            throw new WrongCode(latest.remainingAttempts());
        }
        // The database independently compares this digest of the entered code with the stored one.
        if (databaseContext) em.createNativeQuery("select set_config('ribolov.account_link_code_hash', :hash, true)")
                .setParameter("hash", AccountLinkCode.hash(latest.getId(), code)).getSingleResult();
        latest.use(now);
        em.flush();
    }
    private AccountLinkCode latestCode(AccountInvitation invitation, PortalAccounts.Caller caller) {
        return em.createQuery("select c from AccountLinkCode c where c.invitation = :invitation and c.issuer = :issuer"
                        + " and c.subject = :subject order by c.createdAt desc, c.id", AccountLinkCode.class)
                .setParameter("invitation", invitation).setParameter("issuer", caller.issuer()).setParameter("subject", caller.subject())
                .setMaxResults(1).getResultStream().findFirst().orElse(null);
    }
    private AccountInvitation find(String token, boolean lock) {
        var query = em.createQuery("select i from AccountInvitation i join fetch i.person join fetch i.organization where i.tokenHash = :hash",
                AccountInvitation.class).setParameter("hash", links.digest(token));
        if (lock) query.setLockMode(LockModeType.PESSIMISTIC_WRITE);
        return query.getResultStream().findFirst().orElseThrow(() -> new EntityNotFoundException("Poziv nije dostupan."));
    }
    /** A link opened with another address is reported exactly like a missing one. */
    private void requirePending(AccountInvitation invitation, String email) {
        if (!invitation.getEmail().equals(email)) throw new EntityNotFoundException("Poziv nije dostupan.");
        var now = registry.now();
        if (!invitation.pendingAt(now) || !invitation.authorizesAt(now))
            throw new IllegalStateException("Poziv je istekao, opozvan, iskorišten ili više nije važeći.");
    }
    private PersonAccount currentAccount(Person person, LockModeType lock) {
        return em.createQuery("select a from PersonAccount a where a.person = :person and a.endedAt is null", PersonAccount.class)
                .setParameter("person", person).setLockMode(lock).getResultStream().findFirst().orElse(null);
    }
}
