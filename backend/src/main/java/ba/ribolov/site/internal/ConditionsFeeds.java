package ba.ribolov.site.internal;

import java.net.URI;
import java.net.URLEncoder;
import java.net.http.*;
import java.nio.charset.StandardCharsets;
import java.time.*;
import java.util.LinkedHashMap;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.MissingNode;

/** Only fixed public sources. A request carries no session, profile or journal data. */
@Component
class ConditionsFeeds {
    static final String RHMZ = "https://www.rhmzrs.com/data/feeds/hydro/hydro.json";
    static final String STATIONS = "https://voda.ba/scr/getstanicemore.wbsp";
    static final String LEVELS = "https://voda.ba/scr/getxmlvalues.php";

    private record Cached(Instant until, CompletableFuture<JsonNode> result) {}
    private final LinkedHashMap<URI, Cached> cache = new LinkedHashMap<>();
    private final HttpClient client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(3)).build();
    private final JsonMapper json = JsonMapper.builder().build();
    private final Clock clock;
    private final String apiKey;
    private final boolean enabled;

    ConditionsFeeds(Clock clock, @Value("${ribolov.conditions.open-meteo-key:}") String apiKey,
                    @Value("${ribolov.conditions.enabled:true}") boolean enabled) {
        this.clock = clock;
        this.apiKey = apiKey.strip();
        this.enabled = enabled;
    }

    CompletableFuture<JsonNode> forecast(PublicWaters.Water water) {
        if (water.latitude() == null || water.longitude() == null)
            return CompletableFuture.completedFuture(MissingNode.getInstance());
        String host = apiKey.isEmpty() ? "api.open-meteo.com" : "customer-api.open-meteo.com";
        return fetch("https://" + host + "/v1/forecast?latitude=" + water.latitude() + "&longitude=" + water.longitude()
                + "&timezone=Europe%2FSarajevo&forecast_days=3&current=temperature_2m,wind_speed_10m,wind_direction_10m"
                + "&daily=temperature_2m_min,temperature_2m_max,precipitation_sum,wind_speed_10m_max,sunrise,sunset"
                + (apiKey.isEmpty() ? "" : "&apikey=" + URLEncoder.encode(apiKey, StandardCharsets.UTF_8)), 20);
    }

    CompletableFuture<JsonNode> rhmz() { return fetch(RHMZ, 10); }
    CompletableFuture<JsonNode> stations() { return fetch(STATIONS, 360); }
    CompletableFuture<JsonNode> levels() { return fetch(LEVELS, 10); }

    // Share concurrent loads across visitors. A source failure is retried after a minute.
    private synchronized CompletableFuture<JsonNode> fetch(String address, int minutes) {
        if (!enabled) return CompletableFuture.completedFuture(MissingNode.getInstance());
        var uri = URI.create(address);
        var now = clock.instant();
        var cached = cache.get(uri);
        if (cached != null && now.isBefore(cached.until())) return cached.result();
        var request = HttpRequest.newBuilder(uri).timeout(Duration.ofSeconds(6))
                .header("Accept", "application/json").GET().build();
        var result = client.sendAsync(request, HttpResponse.BodyHandlers.ofByteArray())
                .orTimeout(6, TimeUnit.SECONDS)
                .thenApply(response -> {
                    if (response.statusCode() != 200 || response.body().length > 512_000)
                        return (JsonNode) MissingNode.getInstance();
                    var tree = json.readTree(response.body());
                    return tree != null && (tree.isObject() || tree.isArray()) ? tree : MissingNode.getInstance();
                }).exceptionally(error -> MissingNode.getInstance());
        if (cache.size() >= 256 && !cache.containsKey(uri)) cache.pollFirstEntry();
        var entry = new Cached(now.plusSeconds(minutes * 60L), result);
        cache.put(uri, entry);
        result.thenAccept(node -> {
            if (node.isMissingNode()) synchronized (this) {
                cache.replace(uri, entry, new Cached(now.plusSeconds(60), result));
            }
        });
        return result;
    }
}
