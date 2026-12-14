package ba.ribolov.permits.internal.domain;

import ba.ribolov.access.model.RoleAssignment;
import ba.ribolov.waters.model.FishingArea;
import jakarta.persistence.*;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.Collections;
import java.util.HashSet;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

/**
 * One version of a permit product: what is offered, at what price and for which areas, from {@code validFrom}
 * until {@code validUntil} or until the next version of the product takes over. A draft is edited by the
 * administrator and invisible to operators; once published, the version never changes (DOZ-01, DOZ-03).
 */
@Entity
@org.hibernate.annotations.DynamicUpdate
@Table(name = "product_version", schema = "permits")
public class ProductVersion {
    public enum Purpose { STANDARD, TOURIST }
    /** DOZ-02: one calendar day, a chosen range of calendar days up to {@code maxDays}, or the calendar year. */
    public enum Duration { DAY, DATE_RANGE, CALENDAR_YEAR }
    public static final int MAX_AREAS = 50;

    /** The terms of a version as the administrator enters them; the price is text with a decimal point. */
    public record Offer(String name, Purpose purpose, Boolean membershipRequired, String price, String exemptionBasis,
                        Duration duration, Integer maxDays, LocalDate validFrom, LocalDate validUntil, String terms) {}

    @Id
    private UUID id;
    @jakarta.persistence.Version
    private Long version;
    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "product_id", nullable = false, updatable = false, foreignKey = @ForeignKey(name = "fk_version_product"))
    private PermitProduct product;
    @Column(nullable = false, length = 120)
    private String name;
    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20)
    private Purpose purpose;
    @Column(name = "membership_required", nullable = false)
    private boolean membershipRequired;
    @Column(nullable = false, precision = 10, scale = 2)
    private BigDecimal price;
    @Column(name = "exemption_basis", length = 500)
    private String exemptionBasis;
    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20)
    private Duration duration;
    @Column(name = "max_days")
    private Integer maxDays;
    @Column(name = "valid_from", nullable = false)
    private LocalDate validFrom;
    @Column(name = "valid_until")
    private LocalDate validUntil;
    @Column(length = 4000)
    private String terms;
    @ManyToMany(fetch = FetchType.LAZY)
    @JoinTable(name = "product_version_area", schema = "permits",
            joinColumns = @JoinColumn(name = "version_id", foreignKey = @ForeignKey(name = "fk_version_area_version")),
            inverseJoinColumns = @JoinColumn(name = "area_id", foreignKey = @ForeignKey(name = "fk_version_area_area")))
    private Set<FishingArea> areas = new HashSet<>();
    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "created_by_id", nullable = false, updatable = false, foreignKey = @ForeignKey(name = "fk_version_author"))
    private RoleAssignment createdBy;
    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;
    @Column(name = "published_at")
    private Instant publishedAt;
    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "published_by_id", foreignKey = @ForeignKey(name = "fk_version_publisher"))
    private RoleAssignment publishedBy;

    protected ProductVersion() {}

    /** A new draft of the product. */
    public ProductVersion(PermitProduct product, RoleAssignment administrator, Offer offer, Set<FishingArea> areas, Instant now, LocalDate today) {
        this.product = Objects.requireNonNull(product);
        this.createdBy = PermitProduct.administrator(administrator, product.getOrganization());
        this.createdAt = Objects.requireNonNull(now);
        this.id = UUID.randomUUID();
        apply(offer, areas, today);
    }

    /** A draft that starts from a published version; the administrator then sets its new start and changes. */
    public static ProductVersion draftFrom(ProductVersion published, RoleAssignment administrator, Instant now, LocalDate today) {
        if (!published.isPublished()) throw new IllegalArgumentException("Nova verzija polazi od objavljene verzije.");
        LocalDate start = published.validFrom.isBefore(today) ? today : published.validFrom.plusDays(1);
        LocalDate end = published.validUntil != null && published.validUntil.isAfter(start) ? published.validUntil : null;
        var offer = new Offer(published.name, published.purpose, published.membershipRequired, published.price.toPlainString(),
                published.exemptionBasis, published.duration, published.maxDays, start, end, published.terms);
        return new ProductVersion(published.product, administrator, offer, published.areas, now, today);
    }

    /** Changes a draft; a published version is final and a later change is a new version. */
    public void revise(RoleAssignment administrator, Offer offer, Set<FishingArea> areas, LocalDate today) {
        PermitProduct.administrator(administrator, product.getOrganization());
        if (isPublished()) throw new IllegalStateException("Objavljena verzija se ne mijenja. Pripremite novu verziju.");
        if (product.isRetired()) throw new IllegalStateException("Proizvod je povučen iz prodaje i ne dobija nove verzije.");
        apply(offer, areas, today);
    }

    /** Publishing makes the version final. Whether the issuer manages every area for the whole offer is checked by the caller. */
    public void publish(RoleAssignment administrator, Instant now, LocalDate today) {
        requirePublishable(administrator, today);
        publishedAt = Objects.requireNonNull(now);
        publishedBy = administrator;
    }

    /** The checks of {@link #publish} that need nothing outside the version, without changing it. */
    public void requirePublishable(RoleAssignment administrator, LocalDate today) {
        PermitProduct.administrator(administrator, product.getOrganization());
        if (isPublished()) throw new IllegalStateException("Verzija je već objavljena. Osvježite pregled.");
        if (product.isRetired()) throw new IllegalStateException("Proizvod je povučen iz prodaje i ne dobija nove verzije.");
        if (validFrom.isBefore(today)) throw new IllegalArgumentException("Ponuda ne može početi prije današnjeg dana. Promijenite početak.");
    }

    private void apply(Offer offer, Set<FishingArea> areas, LocalDate today) {
        if (offer == null) throw new IllegalArgumentException("Unesite podatke o proizvodu.");
        if (offer.name() == null || offer.name().isBlank() || offer.name().strip().length() > 120)
            throw new IllegalArgumentException("Naziv proizvoda mora imati od 1 do 120 znakova.");
        if (offer.purpose() == null) throw new IllegalArgumentException("Izaberite namjenu: standardna ili turistička dozvola.");
        if (offer.membershipRequired() == null) throw new IllegalArgumentException("Navedite da li proizvod traži članstvo u udruženju.");
        var amount = price(offer.price());
        String basis = offer.exemptionBasis() == null || offer.exemptionBasis().isBlank() ? null : offer.exemptionBasis().strip();
        if (amount.signum() == 0 && basis == null)
            throw new IllegalArgumentException("Besplatna dozvola traži osnovu oslobađanja, na primjer odluku udruženja.");
        if (amount.signum() > 0 && basis != null)
            throw new IllegalArgumentException("Osnova oslobađanja se unosi samo za proizvod s cijenom nula.");
        if (basis != null && basis.length() > 500) throw new IllegalArgumentException("Osnova oslobađanja može imati najviše 500 znakova.");
        if (offer.duration() == null) throw new IllegalArgumentException("Izaberite trajanje dozvole.");
        if (offer.duration() == Duration.DATE_RANGE) {
            if (offer.maxDays() == null || offer.maxDays() < 2 || offer.maxDays() > 365)
                throw new IllegalArgumentException("Za raspon datuma unesite najveći broj dana, od 2 do 365.");
        } else if (offer.maxDays() != null) throw new IllegalArgumentException("Najveći broj dana se unosi samo za raspon datuma.");
        if (offer.validFrom() == null) throw new IllegalArgumentException("Unesite prvi dan ponude.");
        if (offer.validFrom().isBefore(today)) throw new IllegalArgumentException("Ponuda ne može početi prije današnjeg dana.");
        if (offer.validUntil() != null && !offer.validUntil().isAfter(offer.validFrom()))
            throw new IllegalArgumentException("Posljednji dan ponude ne može biti prije prvog.");
        String text = offer.terms() == null || offer.terms().isBlank() ? null : offer.terms().strip();
        if (text != null && text.length() > 4000) throw new IllegalArgumentException("Uslovi mogu imati najviše 4000 znakova.");
        if (areas == null || areas.isEmpty()) throw new IllegalArgumentException("Izaberite barem jedno područje koje dozvola obuhvata.");
        if (areas.size() > MAX_AREAS) throw new IllegalArgumentException("Proizvod može obuhvatiti najviše " + MAX_AREAS + " područja.");
        this.name = offer.name().strip();
        this.purpose = offer.purpose();
        this.membershipRequired = offer.membershipRequired();
        this.price = amount;
        this.exemptionBasis = basis;
        this.duration = offer.duration();
        this.maxDays = offer.duration() == Duration.DATE_RANGE ? offer.maxDays() : null;
        this.validFrom = offer.validFrom();
        this.validUntil = offer.validUntil();
        this.terms = text;
        // Changed in place, so that Hibernate writes only the rows of areas added or removed.
        this.areas.retainAll(areas);
        this.areas.addAll(areas);
    }

    /** A price in BAM: zero or more, with a decimal point and at most two decimals. */
    public static BigDecimal price(String text) {
        if (text == null || !text.strip().matches("\\d{1,8}(\\.\\d{1,2})?"))
            throw new IllegalArgumentException("Cijena mora biti broj s najviše dvije decimale, na primjer 15.00, ili 0 za besplatnu dozvolu.");
        return new BigDecimal(text.strip()).setScale(2);
    }

    public boolean isPublished() { return publishedAt != null; }
    public UUID getId() { return id; }
    public Long getVersion() { return version; }
    public PermitProduct getProduct() { return product; }
    public String getName() { return name; }
    public Purpose getPurpose() { return purpose; }
    public boolean isMembershipRequired() { return membershipRequired; }
    public BigDecimal getPrice() { return price; }
    public String getExemptionBasis() { return exemptionBasis; }
    public Duration getDuration() { return duration; }
    public Integer getMaxDays() { return maxDays; }
    public LocalDate getValidFrom() { return validFrom; }
    public LocalDate getValidUntil() { return validUntil; }
    public String getTerms() { return terms; }
    public Set<FishingArea> getAreas() { return Collections.unmodifiableSet(areas); }
    public RoleAssignment getCreatedBy() { return createdBy; }
    public Instant getCreatedAt() { return createdAt; }
    public Instant getPublishedAt() { return publishedAt; }
    public RoleAssignment getPublishedBy() { return publishedBy; }
}
