package ba.ribolov.journal.internal;

import jakarta.persistence.*;
import java.util.UUID;

@Entity
@Table(name = "catch_photo", schema = "journal")
class CatchPhoto {
    @Id UUID id;
    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "entry_id", nullable = false, updatable = false)
    private CatchEntry entry;
    @Column(name = "position_no", nullable = false, updatable = false)
    private int position;
    @Column(nullable = false, updatable = false, length = 1048576)
    private byte[] content;

    protected CatchPhoto() {}

    CatchPhoto(CatchEntry entry, int position, byte[] jpeg) {
        this.id = UUID.randomUUID();
        this.entry = entry;
        this.position = position;
        this.content = jpeg;
    }
}
