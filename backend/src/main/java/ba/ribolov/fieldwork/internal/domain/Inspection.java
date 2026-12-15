package ba.ribolov.fieldwork.internal.domain;

import ba.ribolov.access.model.ApplicationUser;
import ba.ribolov.access.model.TerritorialAuthorization;
import ba.ribolov.organizations.model.Organization;
import ba.ribolov.permits.api.PermitChecks.Verdict;
import ba.ribolov.permits.model.Permit;
import ba.ribolov.waters.model.FishingArea;
import jakarta.persistence.*;
import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

/**
 * One recorded encounter of a warden with an inspected person (KON-01). It is confirmed when it is saved and never
 * changes; corrections are added as {@link InspectionSupplement}s (KON-04). It names no person: the only link to one is
 * the permit that was checked (KON-03). An irregularity is the warden's finding, not an established offence (KON-02).
 */
@Entity
@org.hibernate.annotations.Immutable
@Table(name = "inspection", schema = "fieldwork")
public class Inspection {
    /**
     * What the person showed. PERMIT: a permit the system knows. UNKNOWN_NUMBER: a number that the association did not
     * issue, which is not yet proof of an invalid document. OLD_DOCUMENT: a paper permit from before the system.
     */
    public enum Document { PERMIT, UNKNOWN_NUMBER, OLD_DOCUMENT, NOT_PRESENTED }
    /** How the number was read; null when there was none. */
    public enum NumberSource { QR, TYPED }
    /** How the place was determined (PRO-02). For now the warden always chooses the area. */
    public enum LocationMethod { MANUAL }
    public enum Finding { NO_IRREGULARITY, IRREGULARITY, INCONCLUSIVE }
    public enum Irregularity { NO_VALID_PERMIT, ANOTHERS_PERMIT, PLACE_NOT_ALLOWED, GEAR_OR_METHOD, CATCH, OTHER }
    public static final int MAX_NOTE = 1000;

    /** Chosen by the client before the first attempt to save, so that a repeated one is recognized (SIN-01, SIN-02). */
    @Id
    private UUID id;
    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "organization_id", nullable = false, updatable = false, foreignKey = @ForeignKey(name = "fk_inspection_organization"))
    private Organization organization;
    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "inspector_id", nullable = false, updatable = false, foreignKey = @ForeignKey(name = "fk_inspection_inspector"))
    private ApplicationUser inspector;
    /** The authorization in effect, which names the warden's role and the area. */
    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "authorization_id", nullable = false, updatable = false, foreignKey = @ForeignKey(name = "fk_inspection_authorization"))
    private TerritorialAuthorization authorization;
    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "area_id", nullable = false, updatable = false, foreignKey = @ForeignKey(name = "fk_inspection_area"))
    private FishingArea area;
    @Enumerated(EnumType.STRING)
    @Column(name = "location_method", nullable = false, length = 20, updatable = false)
    private LocationMethod locationMethod;
    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20, updatable = false)
    private Document document;
    @Enumerated(EnumType.STRING)
    @Column(name = "number_source", length = 20, updatable = false)
    private NumberSource numberSource;
    /** The number that was not found; a known permit carries its own. */
    @Column(name = "unknown_number", length = 20, updatable = false)
    private String unknownNumber;
    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "permit_id", updatable = false, foreignKey = @ForeignKey(name = "fk_inspection_permit"))
    private Permit permit;
    /** The outcome of the check that the warden saw, and the moment of the server's data it was based on. */
    @Enumerated(EnumType.STRING)
    @Column(length = 30, updatable = false)
    private Verdict verdict;
    @Column(name = "checked_at", updatable = false)
    private Instant checkedAt;
    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20, updatable = false)
    private Finding finding;
    @Enumerated(EnumType.STRING)
    @Column(length = 30, updatable = false)
    private Irregularity irregularity;
    /** Describes an irregularity, or gives the reason of any other outcome that is not a plain valid permit. */
    @Column(length = MAX_NOTE, updatable = false)
    private String note;
    @Column(name = "recorded_at", nullable = false, updatable = false)
    private Instant recordedAt;

    protected Inspection() {}

    private Inspection(UUID id, TerritorialAuthorization authorization, Outcome outcome, Instant now) {
        this.id = Objects.requireNonNull(id);
        this.authorization = Objects.requireNonNull(authorization);
        this.inspector = authorization.getAssignment().getUser();
        this.organization = authorization.getAssignment().getOrganization();
        this.area = authorization.getArea();
        this.locationMethod = LocationMethod.MANUAL;
        this.finding = outcome.finding();
        this.irregularity = outcome.irregularity();
        this.note = outcome.note();
        this.recordedAt = Objects.requireNonNull(now);
    }

    /** The warden's finding, checked for what KON-02 requires with it. */
    public record Outcome(Finding finding, Irregularity irregularity, String note) {
        public Outcome {
            if (finding == null) throw new IllegalArgumentException("Izaberite nalaz kontrole.");
            if (finding == Finding.IRREGULARITY && irregularity == null) throw new IllegalArgumentException("Izaberite vrstu nepravilnosti.");
            if (finding != Finding.IRREGULARITY && irregularity != null)
                throw new IllegalArgumentException("Vrsta nepravilnosti se bira samo uz nalaz uočene nepravilnosti.");
            note = note == null || note.isBlank() ? null : note.strip();
            if (note != null && note.length() > MAX_NOTE) throw new IllegalArgumentException("Napomena može imati najviše " + MAX_NOTE + " znakova.");
        }
    }

    /** An inspection of a permit that the system knows, with the outcome of its check. */
    public static Inspection ofPermit(UUID id, TerritorialAuthorization authorization, Permit permit, Verdict verdict, Instant checkedAt,
                                      NumberSource source, Outcome outcome, Instant now) {
        var inspection = new Inspection(id, authorization, outcome, now);
        if (!permit.getOrganization().getId().equals(inspection.organization.getId()))
            throw new IllegalArgumentException("Kontrola se vodi za dozvolu udruženja ribočuvara.");
        inspection.document = Document.PERMIT;
        inspection.permit = permit;
        inspection.verdict = Objects.requireNonNull(verdict);
        inspection.checkedAt = Objects.requireNonNull(checkedAt);
        inspection.numberSource = source(source);
        inspection.requireExplanation();
        return inspection;
    }
    /** An inspection with a number that the association has not issued. */
    public static Inspection ofUnknownNumber(UUID id, TerritorialAuthorization authorization, String number, NumberSource source,
                                             Outcome outcome, Instant now) {
        var inspection = new Inspection(id, authorization, outcome, now);
        inspection.document = Document.UNKNOWN_NUMBER;
        inspection.unknownNumber = Objects.requireNonNull(number);
        inspection.checkedAt = now;
        inspection.numberSource = source(source);
        inspection.requireExplanation();
        return inspection;
    }
    /** KON-03: an inspection without a permit of the system: none was shown, or an old paper one. */
    public static Inspection withoutPermit(UUID id, TerritorialAuthorization authorization, Document document, Outcome outcome, Instant now) {
        if (document != Document.OLD_DOCUMENT && document != Document.NOT_PRESENTED)
            throw new IllegalArgumentException("Izaberite da dozvola nije predočena ili da je predočen stari dokument.");
        var inspection = new Inspection(id, authorization, outcome, now);
        inspection.document = document;
        inspection.requireExplanation();
        return inspection;
    }

    /** Only a valid permit without an irregularity speaks for itself (UI-03); everything else needs a few words. */
    private void requireExplanation() {
        if (note != null || (finding == Finding.NO_IRREGULARITY && verdict == Verdict.VALID)) return;
        throw new IllegalArgumentException(switch (finding) {
            case IRREGULARITY -> "Opišite uočenu nepravilnost.";
            case INCONCLUSIVE -> "Navedite zašto nalaz nije moguće potvrditi.";
            case NO_IRREGULARITY -> "Objasnite nalaz bez nepravilnosti kada dozvola ne važi ili nije provjerena.";
        });
    }
    private static NumberSource source(NumberSource source) {
        if (source == null) throw new IllegalArgumentException("Navedite da li je broj skeniran ili ukucan.");
        return source;
    }

    /** The number the person showed, or null. */
    public String getNumber() { return permit != null ? permit.getNumber() : unknownNumber; }

    public UUID getId() { return id; }
    public Organization getOrganization() { return organization; }
    public ApplicationUser getInspector() { return inspector; }
    public TerritorialAuthorization getAuthorization() { return authorization; }
    public FishingArea getArea() { return area; }
    public LocationMethod getLocationMethod() { return locationMethod; }
    public Document getDocument() { return document; }
    public NumberSource getNumberSource() { return numberSource; }
    public Permit getPermit() { return permit; }
    public Verdict getVerdict() { return verdict; }
    public Instant getCheckedAt() { return checkedAt; }
    public Finding getFinding() { return finding; }
    public Irregularity getIrregularity() { return irregularity; }
    public String getNote() { return note; }
    public Instant getRecordedAt() { return recordedAt; }
}
