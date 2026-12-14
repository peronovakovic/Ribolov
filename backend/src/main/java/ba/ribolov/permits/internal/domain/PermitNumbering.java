package ba.ribolov.permits.internal.domain;

import jakarta.persistence.*;

/**
 * The last permit number given out in a calendar year. Numbers run without gaps from 1 in each year and read as
 * {@code 2026-000017}; the row is locked while a permit is issued, so two issuances never share a number.
 */
@Entity
@Table(name = "permit_number", schema = "permits")
public class PermitNumbering {
    @Id
    @Column(name = "calendar_year")
    private Integer year;
    @Column(name = "last_number", nullable = false)
    private int lastNumber;

    protected PermitNumbering() {}
    public PermitNumbering(int year) { this.year = year; }

    public String next() {
        lastNumber++;
        if (lastNumber > 999_999) throw new IllegalStateException("Brojevi dozvola za ovu godinu su potrošeni.");
        return "%d-%06d".formatted(year, lastNumber);
    }

    public Integer getYear() { return year; }
    public int getLastNumber() { return lastNumber; }
}
