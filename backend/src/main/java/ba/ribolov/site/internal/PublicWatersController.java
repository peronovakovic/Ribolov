package ba.ribolov.site.internal;

import ba.ribolov.waters.model.AreaGuide;
import java.util.UUID;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1/public/waters")
class PublicWatersController {
    private final PublicWaters waters;

    private final WaterConditions conditions;

    PublicWatersController(PublicWaters waters, WaterConditions conditions) {
        this.waters = waters;
        this.conditions = conditions;
    }

    @GetMapping
    ResponseEntity<PublicWaters.Page> search(@RequestParam(required = false) String search,
            @RequestParam(required = false) AreaGuide.Kind kind, @RequestParam(defaultValue = "0") int page) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(waters.search(search, kind, page));
    }

    @GetMapping("/{id}/conditions")
    ResponseEntity<WaterConditions.Report> conditions(@PathVariable UUID id) {
        // Resolve the current published point and end the read transaction before calling external sources.
        var location = waters.location(id);
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(conditions.load(location));
    }

    @GetMapping("/{id}")
    ResponseEntity<PublicWaters.Details> details(@PathVariable UUID id) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(waters.details(id));
    }
}
