package ba.ribolov.inbox.internal;

import ba.ribolov.people.model.PersonAccount;
import jakarta.persistence.*;
import java.util.UUID;

/** A private address for one link. Populated on linking and refreshed on verified sign-in. */
@Entity
@Table(name = "angler_contact", schema = "notifications")
class AnglerContact {
    @Id
    private UUID id;
    @OneToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "account_id", nullable = false, unique = true, updatable = false)
    private PersonAccount account;
    @Column(length = 254)
    private String email;

    protected AnglerContact() {}
}
