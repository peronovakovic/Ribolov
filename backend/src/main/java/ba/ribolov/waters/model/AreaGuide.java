package ba.ribolov.waters.model;

import jakarta.persistence.*;
import java.util.UUID;

/** The association's visitor information, scoped to a single period of jurisdiction. A point is not a legal boundary. */
@Entity
@Table(name = "area_guide", schema = "waters")
public class AreaGuide {
    public enum Kind { RIVER, LAKE, REVIR, OTHER }

    @Id private UUID id;
    @Version private Long version;
    @OneToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "jurisdiction_id", nullable = false, unique = true, updatable = false)
    private AreaJurisdiction jurisdiction;
    @Column(nullable = false, length = 160)
    private String title;
    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 16)
    private Kind kind;
    private Double latitude;
    private Double longitude;
    @Column(length = 1000)
    private String directions;
    @Column(nullable = false, length = 4000)
    private String rules;
    @Column(nullable = false)
    private boolean published;

    protected AreaGuide() {}

    public AreaGuide(AreaJurisdiction jurisdiction) {
        this.id = UUID.randomUUID();
        this.jurisdiction = jurisdiction;
    }

    public void edit(String title, Kind kind, Double latitude, Double longitude, String directions, String rules, boolean published) {
        if (title == null || title.isBlank() || title.strip().length() > 160 || kind == null)
            throw new IllegalArgumentException("Unesite naziv do 160 znakova i izaberite vrstu vode.");
        if ((latitude == null) != (longitude == null) || latitude != null && (!Double.isFinite(latitude)
                || !Double.isFinite(longitude) || Math.abs(latitude) > 85 || Math.abs(longitude) > 180))
            throw new IllegalArgumentException("Unesite obje koordinate u rasponu karte ili ostavite obje prazne.");
        if (directions != null && directions.strip().length() > 1000)
            throw new IllegalArgumentException("Opis pristupa može imati do 1000 znakova.");
        if (rules == null || rules.isBlank() || rules.strip().length() > 4000)
            throw new IllegalArgumentException("Unesite pravila ribolova do 4000 znakova.");
        this.title = title.strip();
        this.kind = kind;
        this.latitude = latitude;
        this.longitude = longitude;
        this.directions = directions == null || directions.isBlank() ? null : directions.strip();
        this.rules = rules.strip();
        this.published = published;
    }

    public Long getVersion() { return version; }
    public String getTitle() { return title; }
    public Kind getKind() { return kind; }
    public Double getLatitude() { return latitude; }
    public Double getLongitude() { return longitude; }
    public String getDirections() { return directions; }
    public String getRules() { return rules; }
    public boolean isPublished() { return published; }
    public AreaJurisdiction getJurisdiction() { return jurisdiction; }
}
