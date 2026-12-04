package ba.ribolov.people.internal.application;

import java.util.List;

/** People of the same association with the same name and birth date; the operator must decide before a new person is saved. */
public class DuplicateCandidates extends RuntimeException {
    private final transient List<PersonRegistry.View> candidates;

    public DuplicateCandidates(List<PersonRegistry.View> candidates) {
        super("U evidenciji udruženja već postoji osoba s istim imenom, prezimenom i datumom rođenja.");
        this.candidates = List.copyOf(candidates);
    }

    public List<PersonRegistry.View> candidates() { return candidates; }
}
