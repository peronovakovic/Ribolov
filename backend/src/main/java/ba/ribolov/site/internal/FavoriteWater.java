package ba.ribolov.site.internal;

import ba.ribolov.people.model.PersonAccount;
import ba.ribolov.waters.model.FishingArea;
import jakarta.persistence.*;
import java.time.Instant;
import java.util.UUID;

@Entity
@Table(name = "favorite_water", schema = "site",
        uniqueConstraints = @UniqueConstraint(columnNames = {"account_id", "area_id"}))
class FavoriteWater {
    @Id private UUID id;
    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "account_id", nullable = false, updatable = false)
    private PersonAccount account;
    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "area_id", nullable = false, updatable = false)
    private FishingArea area;
    @Column(name = "saved_at", nullable = false, updatable = false)
    private Instant savedAt;

    protected FavoriteWater() {}

    FavoriteWater(PersonAccount account, FishingArea area, Instant savedAt) {
        this.id = UUID.randomUUID();
        this.account = account;
        this.area = area;
        this.savedAt = savedAt;
    }
}
