package ba.ribolov.permits.internal.domain;

import ba.ribolov.permits.internal.domain.PermitRequest.StartMode;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import java.util.Objects;

/**
 * The period of a permit as the product's duration allows it (DOZ-02), in business days: from {@code firstDay} to the
 * day before {@code endDay}. A first day that is today starts when the permit is issued, a later one at its midnight.
 */
public record RequestedPeriod(StartMode startMode, LocalDate firstDay, LocalDate endDay) {
    private static final DateTimeFormatter DAY = DateTimeFormatter.ofPattern("dd.MM.yyyy.");

    /**
     * A day permit needs its day, a range its first and last day, and a calendar year permit today's date for the
     * current year or the first of January of the next year.
     */
    public static RequestedPeriod of(ProductVersion version, LocalDate firstDay, LocalDate lastDay, LocalDate today) {
        Objects.requireNonNull(version);
        if (firstDay == null) throw new IllegalArgumentException("Unesite prvi dan dozvole.");
        if (firstDay.isBefore(today)) throw new IllegalArgumentException("Dozvola ne može važiti unazad. Prvi dan može biti najranije današnji.");
        LocalDate endDay = switch (version.getDuration()) {
            case DAY -> {
                if (lastDay != null && !lastDay.equals(firstDay)) throw new IllegalArgumentException("Dnevna dozvola važi jedan dan.");
                yield firstDay.plusDays(1);
            }
            case DATE_RANGE -> {
                if (lastDay == null) throw new IllegalArgumentException("Unesite posljednji dan dozvole.");
                if (lastDay.isBefore(firstDay)) throw new IllegalArgumentException("Posljednji dan dozvole ne može biti prije prvog.");
                long days = ChronoUnit.DAYS.between(firstDay, lastDay) + 1;
                if (days > version.getMaxDays())
                    throw new IllegalArgumentException("Ova dozvola važi najviše " + version.getMaxDays() + " dana, a izabrano je " + days + ".");
                yield lastDay.plusDays(1);
            }
            case CALENDAR_YEAR -> {
                // Bought during the year it starts when issued; for the next year it starts on the first of January.
                boolean current = firstDay.getYear() == today.getYear();
                if (current ? !firstDay.equals(today) : firstDay.getYear() != today.getYear() + 1 || firstDay.getDayOfYear() != 1)
                    throw new IllegalArgumentException("Godišnja dozvola važi od danas do kraja godine ili od 01.01." + (today.getYear() + 1) + ".");
                LocalDate yearEnd = LocalDate.of(firstDay.getYear() + 1, 1, 1);
                if (lastDay != null && !lastDay.equals(yearEnd.minusDays(1)))
                    throw new IllegalArgumentException("Godišnja dozvola važi do kraja kalendarske godine.");
                yield yearEnd;
            }
        };
        return new RequestedPeriod(firstDay.equals(today) ? StartMode.AT_ISSUE : StartMode.ON_DATE, firstDay, endDay);
    }

    public LocalDate lastDay() { return endDay.minusDays(1); }
    /** As the period reads, with the last day included. */
    public String label() {
        return firstDay.equals(lastDay()) ? firstDay.format(DAY) : "od " + firstDay.format(DAY) + " do " + lastDay().format(DAY);
    }
}
