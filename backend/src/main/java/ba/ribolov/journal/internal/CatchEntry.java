package ba.ribolov.journal.internal;

import ba.ribolov.people.model.PersonAccount;
import jakarta.persistence.*;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.UUID;

@Entity
@Table(name = "catch_entry", schema = "journal")
class CatchEntry {
    @Id UUID id;
    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "account_id", nullable = false, updatable = false)
    private PersonAccount account;
    @Version Long version;
    @Column(name = "caught_on", nullable = false) LocalDate caughtOn;
    @Column(nullable = false, length = 80) String species;
    // The angler's own description of the fishing spot, independent of any official jurisdiction.
    @Column(nullable = false, length = 160) String spot;
    Double latitude;
    Double longitude;
    @Column(name = "weight_kg", precision = 7, scale = 3) BigDecimal weightKg;
    @Column(name = "length_cm", precision = 5, scale = 1) BigDecimal lengthCm;
    @Column(nullable = false) boolean released;
    @Column(nullable = false) boolean ranked;
    @Column(length = 1000) String note;
    @Column(name = "created_at", nullable = false, updatable = false) private Instant createdAt;
    @Column(name = "updated_at", nullable = false) private Instant updatedAt;

    protected CatchEntry() {}

    CatchEntry(PersonAccount account, Instant now) {
        this.id = UUID.randomUUID();
        this.account = account;
        this.createdAt = now;
    }

    void edit(CatchJournal.Input input, Instant now) {
        if (input.caughtOn() == null || input.caughtOn().isAfter(LocalDate.ofInstant(now, CatchJournal.ZONE))
                || input.caughtOn().getYear() < 1)
            throw new IllegalArgumentException("Unesite datum ulova do današnjeg dana.");
        if (input.species() == null || input.species().isBlank() || input.species().strip().length() > 80)
            throw new IllegalArgumentException("Unesite vrstu ribe do 80 znakova.");
        if (input.spot() == null || input.spot().isBlank() || input.spot().strip().length() > 160)
            throw new IllegalArgumentException("Opišite mjesto ulova u najviše 160 znakova.");
        if ((input.latitude() == null) != (input.longitude() == null) || input.latitude() != null
                && (!Double.isFinite(input.latitude()) || !Double.isFinite(input.longitude())
                || Math.abs(input.latitude()) > 90 || Math.abs(input.longitude()) > 180))
            throw new IllegalArgumentException("Provjerite obje koordinate ili ih ostavite prazne.");
        if (input.note() != null && input.note().strip().length() > 1000)
            throw new IllegalArgumentException("Bilješka može imati do 1000 znakova.");
        if (input.released() == null) throw new IllegalArgumentException("Označite je li riba vraćena u vodu.");
        // Approval applies to the saved entry only. Edits require a new, explicit choice.
        ranked = false;
        caughtOn = input.caughtOn();
        species = input.species().strip().replaceAll("\\s+", " ");
        spot = input.spot().strip();
        weightKg = measure(input.weightKg(), 3, "Težina");
        lengthCm = measure(input.lengthCm(), 1, "Dužina");
        latitude = input.latitude();
        longitude = input.longitude();
        released = input.released();
        note = input.note() == null || input.note().isBlank() ? null : input.note().strip();
        // Photo-only edits must also advance the optimistic lock.
        updatedAt = updatedAt == null || now.isAfter(updatedAt) ? now : updatedAt.plusNanos(1000);
    }

    void participate(boolean include) {
        if (include && weightKg == null && lengthCm == null)
            throw new IllegalArgumentException("Za rang-listu unesite težinu ili dužinu ulova.");
        ranked = include;
    }

    private static BigDecimal measure(BigDecimal value, int decimals, String label) {
        if (value == null) return null;
        if (value.signum() <= 0 || value.compareTo(BigDecimal.valueOf(10000)) >= 0 || value.stripTrailingZeros().scale() > decimals)
            throw new IllegalArgumentException(label + " mora biti veća od nule i manja od 10000. Broj dozvoljenih decimala je " + decimals + ".");
        return value;
    }
}
