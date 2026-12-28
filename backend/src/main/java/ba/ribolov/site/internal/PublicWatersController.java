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

    PublicWatersController(PublicWaters waters) { this.waters = waters; }

    @GetMapping
    ResponseEntity<PublicWaters.Page> search(@RequestParam(required = false) String search,
            @RequestParam(required = false) AreaGuide.Kind kind, @RequestParam(defaultValue = "0") int page) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(waters.search(search, kind, page));
    }

    @GetMapping("/{id}")
    ResponseEntity<PublicWaters.Details> details(@PathVariable UUID id) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(waters.details(id));
    }
}
