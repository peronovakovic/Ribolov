package ba.ribolov.waters.model;

import jakarta.persistence.*;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.UUID;

@Entity
@org.hibernate.annotations.DynamicUpdate
@Table(name = "fishing_area", schema = "waters")
public class FishingArea {
    @Id
    private UUID id;
    @Version
    private Long version;
    @Column(nullable = false, length = 240)
    private String name;
    @OneToMany(mappedBy = "area", fetch = FetchType.LAZY)
    private List<AreaJurisdiction> jurisdictions = new ArrayList<>();

    protected FishingArea() {}

    public FishingArea(String name) {
        this.id = UUID.randomUUID();
        rename(name);
    }

    public void rename(String name) {
        if (name == null || name.isBlank() || name.strip().length() > 240)
            throw new IllegalArgumentException("Naziv područja mora imati od 1 do 240 znakova.");
        this.name = name.strip();
    }

    void addJurisdiction(AreaJurisdiction jurisdiction) { jurisdictions.add(jurisdiction); }

    public UUID getId() { return id; }
    public Long getVersion() { return version; }
    public String getName() { return name; }
    public List<AreaJurisdiction> getJurisdictions() { return Collections.unmodifiableList(jurisdictions); }
}
