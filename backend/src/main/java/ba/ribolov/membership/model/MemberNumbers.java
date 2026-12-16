package ba.ribolov.membership.model;

import java.time.LocalDate;

/** Checks of the identification numbers a member gives the association. */
final class MemberNumbers {
    private MemberNumbers() {}

    /**
     * A JMBG has 13 digits: day, month and the last three digits of the year of birth, then the region, the serial
     * number and a control digit. It must agree with the person's birth date, so a number of someone else is refused.
     */
    static String nationalId(String value, LocalDate birthDate) {
        if (value == null || value.isBlank()) return null;
        var number = value.strip();
        if (!number.matches("[0-9]{13}")) throw new IllegalArgumentException("JMBG mora imati tačno 13 cifara.");
        int[] d = number.chars().map(c -> c - '0').toArray();
        int sum = 7 * (d[0] + d[6]) + 6 * (d[1] + d[7]) + 5 * (d[2] + d[8]) + 4 * (d[3] + d[9]) + 3 * (d[4] + d[10]) + 2 * (d[5] + d[11]);
        int control = 11 - sum % 11;
        if (control > 9) control = 0;
        if (control != d[12]) throw new IllegalArgumentException("JMBG nije ispravan: kontrolna cifra se ne slaže.");
        if (birthDate != null && !number.startsWith(String.format("%02d%02d%03d", birthDate.getDayOfMonth(), birthDate.getMonthValue(), birthDate.getYear() % 1000)))
            throw new IllegalArgumentException("JMBG se ne slaže s datumom rođenja osobe.");
        return number;
    }

    /** The number of an identity card as printed on it; spaces around it are dropped and letters are kept upper case. */
    static String identityCard(String value) {
        if (value == null || value.isBlank()) return null;
        var number = value.strip().toUpperCase(java.util.Locale.ROOT);
        if (number.length() > 30 || !number.matches("[A-Z0-9 /-]+"))
            throw new IllegalArgumentException("Broj lične karte može imati najviše 30 slova i cifara.");
        return number;
    }
}
