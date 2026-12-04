package ba.ribolov.people.model;

import jakarta.persistence.*;
import java.text.Normalizer;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

/** An individual, independent of user accounts and of the number of memberships. */
@Entity
@org.hibernate.annotations.DynamicUpdate
@Table(name = "person", schema = "people")
public class Person {
    /** Pilot scope covers adults only; widening it needs rules for minors and guardians first. */
    public static final int MINIMUM_AGE = 18;
    private static final Set<String> COUNTRIES = Set.of(Locale.getISOCountries());

    @Id
    private UUID id;
    @Version
    private Long version;
    @Column(name = "first_name", nullable = false, length = 100)
    private String firstName;
    @Column(name = "last_name", nullable = false, length = 100)
    private String lastName;
    @Column(name = "normalized_name", nullable = false, length = 210)
    private String normalizedName;
    @Column(name = "birth_date", nullable = false)
    private LocalDate birthDate;
    // ISO 3166-1 alpha-2 country of residence, not citizenship; null means unknown.
    @Column(name = "residence_country", length = 2)
    private String residenceCountry;
    @Column(length = 254)
    private String email;
    @Column(length = 50)
    private String phone;
    @Enumerated(EnumType.STRING)
    @Column(name = "identity_status", nullable = false, length = 20)
    private IdentityStatus identityStatus;
    @OneToMany(mappedBy = "person", fetch = FetchType.LAZY)
    private List<PersonRegistration> registrations = new ArrayList<>();
    @OneToMany(mappedBy = "person", fetch = FetchType.LAZY)
    private List<IdentityVerification> verifications = new ArrayList<>();

    protected Person() {}

    /** @param today the business date of entry, used for the age rule */
    public Person(String firstName, String lastName, LocalDate birthDate, String residenceCountry,
            String email, String phone, LocalDate today) {
        this.id = UUID.randomUUID();
        this.identityStatus = IdentityStatus.UNVERIFIED;
        setIdentity(firstName, lastName, birthDate, today);
        updateContact(residenceCountry, email, phone);
    }

    /**
     * @return true when the name or birth date changed; an earlier identity check was made for
     *         the previous data, so the person must be verified again
     */
    public boolean updateIdentity(String firstName, String lastName, LocalDate birthDate, LocalDate today) {
        var before = List.of(this.firstName, this.lastName, this.birthDate);
        setIdentity(firstName, lastName, birthDate, today);
        boolean changed = !before.equals(List.of(this.firstName, this.lastName, this.birthDate));
        if (changed) identityStatus = IdentityStatus.UNVERIFIED;
        return changed;
    }

    public void updateContact(String residenceCountry, String email, String phone) {
        this.residenceCountry = country(residenceCountry);
        this.email = email(email);
        this.phone = phone(phone);
    }

    private void setIdentity(String firstName, String lastName, LocalDate birthDate, LocalDate today) {
        Objects.requireNonNull(today);
        String first = name(firstName, "Ime");
        String last = name(lastName, "Prezime");
        if (birthDate == null) throw new IllegalArgumentException("Datum rođenja je obavezan.");
        if (birthDate.isAfter(today)) throw new IllegalArgumentException("Datum rođenja ne može biti u budućnosti.");
        if (birthDate.plusYears(MINIMUM_AGE).isAfter(today))
            throw new IllegalArgumentException("Osoba mora imati najmanje " + MINIMUM_AGE + " navršenih godina.");
        this.firstName = first;
        this.lastName = last;
        this.birthDate = birthDate;
        this.normalizedName = normalize(first + " " + last);
    }

    /** Lower case without diacritics and punctuation: "Đorđe  Šarić-Ilić" becomes "dorde saric ilic". */
    public static String normalize(String text) {
        if (text == null) return "";
        String folded = Normalizer.normalize(text.strip().toLowerCase(Locale.ROOT), Normalizer.Form.NFD)
                .replaceAll("\\p{M}+", "").replace("đ", "d").replace("ß", "ss").replace("ł", "l").replace("ø", "o").replace("æ", "ae");
        return folded.replaceAll("[^\\p{L}\\p{N}]+", " ").strip();
    }

    private static String name(String value, String label) {
        if (value == null || value.isBlank() || value.strip().length() > 100 || normalize(value).isEmpty())
            throw new IllegalArgumentException(label + " mora imati od 1 do 100 znakova i sadržavati slovo.");
        return value.strip().replaceAll("\\s+", " ");
    }
    private static String country(String value) {
        if (value == null || value.isBlank()) return null;
        String country = value.strip().toUpperCase(Locale.ROOT);
        if (!COUNTRIES.contains(country)) throw new IllegalArgumentException("Država prebivališta nije ispravna.");
        return country;
    }
    /** @throws IllegalArgumentException when the address is missing or not valid */
    public static String normalizeEmail(String value) {
        String email = email(value);
        if (email == null) throw new IllegalArgumentException("Unesite adresu e-pošte.");
        return email;
    }
    private static String email(String value) {
        if (value == null || value.isBlank()) return null;
        String email = value.strip().toLowerCase(Locale.ROOT);
        if (email.length() > 254 || !email.matches("[a-z0-9.!#$%&'*+/=?^_`{|}~-]+@[a-z0-9](?:[a-z0-9.-]*[a-z0-9])?\\.[a-z]{2,63}"))
            throw new IllegalArgumentException("Adresa e-pošte nije ispravna.");
        return email;
    }
    private static String phone(String value) {
        if (value == null || value.isBlank()) return null;
        String phone = value.strip();
        if (!phone.matches("[0-9+()/ .-]{5,50}")) throw new IllegalArgumentException("Broj telefona nije ispravan.");
        return phone;
    }

    void addRegistration(PersonRegistration registration) { registrations.add(registration); }
    void verified(IdentityVerification verification) {
        verifications.add(verification);
        identityStatus = IdentityStatus.VERIFIED;
    }

    public UUID getId() { return id; }
    public Long getVersion() { return version; }
    public String getFirstName() { return firstName; }
    public String getLastName() { return lastName; }
    public String getNormalizedName() { return normalizedName; }
    public LocalDate getBirthDate() { return birthDate; }
    public String getResidenceCountry() { return residenceCountry; }
    public String getEmail() { return email; }
    public String getPhone() { return phone; }
    public IdentityStatus getIdentityStatus() { return identityStatus; }
    public List<PersonRegistration> getRegistrations() { return Collections.unmodifiableList(registrations); }
    public List<IdentityVerification> getVerifications() { return Collections.unmodifiableList(verifications); }
}
