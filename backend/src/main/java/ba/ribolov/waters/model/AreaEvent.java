package ba.ribolov.waters.model;

import jakarta.persistence.*;
import java.time.*;
import java.util.UUID;

/** A dated notice by the association in charge. Permit restrictions remain in the rules module. */
@Entity
@Table(name = "area_event", schema = "waters")
public class AreaEvent {
    public enum Kind { CLOSED_SEASON, SEASON_OPENING, COMPETITION }
    public static final ZoneId ZONE = ZoneId.of("Europe/Sarajevo");

    @Id private UUID id;
    @Version private Long version;
    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "jurisdiction_id", nullable = false, updatable = false)
    private AreaJurisdiction jurisdiction;
    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20, updatable = false)
    private Kind kind;
    @Column(nullable = false, length = 160, updatable = false)
    private String title;
    @Column(name = "first_day", nullable = false, updatable = false)
    private LocalDate firstDay;
    @Column(name = "last_day", nullable = false, updatable = false)
    private LocalDate lastDay;
    @Column(name = "starts_at", updatable = false)
    private Instant startsAt;
    @Column(length = 1000, updatable = false)
    private String details;
    @Column(nullable = false)
    private boolean withdrawn;

    protected AreaEvent() {}

    public AreaEvent(AreaJurisdiction jurisdiction, Kind kind, String title, LocalDate first, LocalDate last,
                     LocalTime time, String details, Instant now) {
        var today = LocalDate.ofInstant(now, ZONE);
        if (kind == null || title == null || title.isBlank() || title.strip().length() > 160)
            throw new IllegalArgumentException("Izaberite vrstu događaja i unesite naziv do 160 znakova.");
        if (details != null && details.strip().length() > 1000)
            throw new IllegalArgumentException("Opis može imati do 1000 znakova.");
        if (first == null || last == null || first.getYear() < 1 || last.getYear() > 9998 || last.isBefore(first)
                || last.isBefore(today) || (kind != Kind.CLOSED_SEASON && !first.equals(last)))
            throw new IllegalArgumentException("Provjerite datume. Samo lovostaj može obuhvatiti više dana.");
        if ((kind == Kind.COMPETITION) != (time != null))
            throw new IllegalArgumentException("Vrijeme početka je obavezno samo za takmičenje.");
        if (time != null) {
            var local = first.atTime(time);
            if (time.getSecond() != 0 || time.getNano() != 0 || ZONE.getRules().getValidOffsets(local).size() != 1)
                throw new IllegalArgumentException("Izaberite jednoznačan sat i minutu po vremenu u Sarajevu.");
            startsAt = local.atZone(ZONE).toInstant();
            if (!startsAt.isAfter(now)) throw new IllegalArgumentException("Vrijeme početka takmičenja je prošlo.");
        }
        if (!jurisdiction.includes(now) || first.isBefore(LocalDate.ofInstant(jurisdiction.getValidFrom(), ZONE))
                || jurisdiction.getValidUntil() != null && last.plusDays(1).atStartOfDay(ZONE).toInstant().isAfter(jurisdiction.getValidUntil()))
            throw new IllegalArgumentException("Događaj mora biti u periodu nadležnosti udruženja.");
        this.id = UUID.randomUUID();
        this.jurisdiction = jurisdiction;
        this.kind = kind;
        this.title = title.strip();
        this.firstDay = first;
        this.lastDay = last;
        this.details = details == null || details.isBlank() ? null : details.strip();
    }

    public void withdraw() {
        if (withdrawn) throw new IllegalStateException("Događaj je već povučen.");
        withdrawn = true;
    }

    public UUID getId() { return id; }
    public Long getVersion() { return version; }
    public AreaJurisdiction getJurisdiction() { return jurisdiction; }
    public Kind getKind() { return kind; }
    public String getTitle() { return title; }
    public LocalDate getFirstDay() { return firstDay; }
    public LocalDate getLastDay() { return lastDay; }
    public Instant getStartsAt() { return startsAt; }
    public String getDetails() { return details; }
    public boolean isWithdrawn() { return withdrawn; }
}
