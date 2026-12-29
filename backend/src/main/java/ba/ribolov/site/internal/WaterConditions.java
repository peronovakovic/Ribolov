package ba.ribolov.site.internal;

import ba.ribolov.waters.model.AreaGuide;
import java.time.*;
import java.time.format.DateTimeParseException;
import java.util.*;
import org.springframework.stereotype.Service;
import tools.jackson.databind.JsonNode;
import static ba.ribolov.site.internal.AssociationSite.BUSINESS_ZONE;

/** All timestamps in the three feeds refer to Sarajevo local time. */
@Service
class WaterConditions {
    record Day(LocalDate day, Double low, Double high, Double windMax, Double rainMm, String sunrise, String sunset) {}
    record Weather(LocalDateTime at, Double temperature, Double wind, Double direction, List<Day> days) {}
    record Station(String source, String river, String name, Double distanceKm, LocalDateTime at, double levelCm,
                   LocalDateTime previousAt, Double previousCm, Double waterC, boolean delayed) {}
    record Report(Weather weather, List<Station> stations, Integer suggested, List<String> unavailable) {}
    private record Reading(LocalDateTime at, double value) {}

    private final ConditionsFeeds feeds;
    private final Clock clock;

    WaterConditions(ConditionsFeeds feeds, Clock clock) {
        this.feeds = feeds;
        this.clock = clock;
    }

    Report load(PublicWaters.Water water) {
        var weather = feeds.forecast(water);
        var rhmz = feeds.rhmz();
        var stations = feeds.stations();
        var levels = feeds.levels();
        return combine(water, weather.join(), rhmz.join(), stations.join(), levels.join(), LocalDateTime.now(clock.withZone(BUSINESS_ZONE)));
    }

    static Report combine(PublicWaters.Water water, JsonNode forecast, JsonNode rs, JsonNode metadata,
                          JsonNode levels, LocalDateTime now) {
        var stations = new ArrayList<Station>();
        var unavailable = new ArrayList<String>();
        if (rs.isArray()) {
            for (var row : rs) {
                var at = timestamp(row.path("Вријеме").asString(""));
                var cm = number(row.path("Водостај"));
                if (valid(at, cm, now)) {
                    var temp = number(row.path("Температура Воде"));
                    add(stations, water, "RHMZ", latin(row.path("Ријека")), latin(row.path("Станица")),
                            number(row.path("Lat")), number(row.path("Lon")), new Reading(at, cm), null,
                            temp != null && temp >= -5 && temp <= 50 ? temp : null, now);
                }
            }
        }
        if (stations.isEmpty()) unavailable.add("RHMZ");
        int before = stations.size();
        if (metadata.path("Rec").isArray() && levels.isArray()) {
            var catalog = new HashMap<String, JsonNode>();
            for (var row : metadata.path("Rec")) {
                String id = row.path("id").asString("");
                if (!id.isBlank()) catalog.put(id, row);
            }
            for (var row : levels) {
                var station = catalog.get(row.path("id").asString(""));
                if (station == null || !"cm".equals(row.path("unit").asString("")) || !row.path("values").isArray()) continue;
                var readings = new TreeMap<LocalDateTime, Reading>();
                for (var point : row.path("values")) {
                    var at = timestamp(point.path("date").asString("") + "T" + point.path("time").asString(""));
                    var cm = number(point.path("level"));
                    if (valid(at, cm, now)) readings.put(at, new Reading(at, cm));
                }
                if (readings.isEmpty()) continue;
                var latest = readings.pollLastEntry().getValue();
                add(stations, water, "SAVA", station.path("vodotoknaziv").asString(""), station.path("ime").asString(""),
                        number(station.path("x")), number(station.path("y")), latest,
                        readings.isEmpty() ? null : readings.lastEntry().getValue(), null, now);
            }
        }
        if (stations.size() == before) unavailable.add("SAVA");
        stations.sort(Comparator.comparing(Station::distanceKm, Comparator.nullsLast(Comparator.naturalOrder()))
                .thenComparing(Station::river).thenComparing(Station::name));
        Integer suggested = null;
        if (water.kind() == AreaGuide.Kind.RIVER) {
            String title = words(water.title());
            for (int i = 0; i < stations.size(); i++) {
                var s = stations.get(i);
                if (s.distanceKm() != null && s.distanceKm() <= 50 && !s.delayed() && title.contains(words(s.river()))) {
                    suggested = i;
                    break;
                }
            }
        }
        return new Report(weather(forecast, now), List.copyOf(stations), suggested, List.copyOf(unavailable));
    }

    private static String words(String name) {
        return " " + AssociationSite.fold(name).replaceAll("[^a-z0-9]+", " ").strip() + " ";
    }

    private static void add(List<Station> rows, PublicWaters.Water water, String source, String river, String name,
                            Double lat, Double lon, Reading latest, Reading previous, Double temp, LocalDateTime now) {
        if (river.isBlank() || name.isBlank() || name.length() > 150 || river.length() > 150) return;
        Double km = null;
        if (water.latitude() != null && water.longitude() != null && lat != null && lon != null
                && Math.abs(lat) <= 90 && Math.abs(lon) <= 180) {
            double a = Math.toRadians(water.latitude()), b = Math.toRadians(lat);
            double h = Math.pow(Math.sin((a - b) / 2), 2) + Math.cos(a) * Math.cos(b)
                    * Math.pow(Math.sin(Math.toRadians(water.longitude() - lon) / 2), 2);
            km = Math.round(127420 * Math.asin(Math.sqrt(Math.min(1, h)))) / 10.0;
        }
        rows.add(new Station(source, river.strip(), name.strip(), km, latest.at(), latest.value(),
                previous == null ? null : previous.at(), previous == null ? null : previous.value(),
                temp, latest.at().isBefore(now.minusHours(3))));
    }

    private static boolean valid(LocalDateTime at, Double cm, LocalDateTime now) {
        return cm != null && Math.abs(cm) < 5000 && at != null
                && !at.isAfter(now.plusMinutes(5)) && !at.isBefore(now.minusDays(1));
    }

    private static Double number(JsonNode value) {
        try {
            double n = Double.parseDouble(value.asString(""));
            return Double.isFinite(n) ? n : null;
        } catch (NumberFormatException ex) { return null; }
    }

    private static LocalDateTime timestamp(String value) {
        try { return LocalDateTime.parse(value); }
        catch (DateTimeParseException ex) { return null; }
    }

    private static String solar(JsonNode value, LocalDate date) {
        var at = timestamp(value.asString(""));
        return at == null || !at.toLocalDate().equals(date) ? null : at.toLocalTime().toString();
    }

    private static Weather weather(JsonNode data, LocalDateTime now) {
        var current = data.path("current");
        var at = timestamp(current.path("time").asString(""));
        if (at == null || at.isAfter(now.plusMinutes(5)) || at.isBefore(now.minusHours(2))
                || !BUSINESS_ZONE.getId().equals(data.path("timezone").asString(""))) return null;
        var daily = data.path("daily");
        var days = new ArrayList<Day>();
        for (int i = 0; i < 3; i++) {
            var date = now.toLocalDate().plusDays(i);
            if (!date.toString().equals(daily.path("time").path(i).asString(""))) return null;
            days.add(new Day(date, number(daily.path("temperature_2m_min").path(i)), number(daily.path("temperature_2m_max").path(i)),
                    number(daily.path("wind_speed_10m_max").path(i)), number(daily.path("precipitation_sum").path(i)),
                    solar(daily.path("sunrise").path(i), date), solar(daily.path("sunset").path(i), date)));
        }
        var temp = number(current.path("temperature_2m"));
        return temp == null ? null : new Weather(at, temp, number(current.path("wind_speed_10m")),
                number(current.path("wind_direction_10m")), List.copyOf(days));
    }

    private static String latin(JsonNode text) {
        String letters = "абвгдђежзијклљмнњопрстћуфхцчџш";
        String[] latin = "a b v g d đ e ž z i j k l lj m n nj o p r s t ć u f h c č dž š".split(" ");
        var out = new StringBuilder();
        for (char c : text.asString("").toCharArray()) {
            int index = letters.indexOf(Character.toLowerCase(c));
            if (index < 0) out.append(c);
            else {
                String token = latin[index];
                out.append(Character.isUpperCase(c) ? Character.toUpperCase(token.charAt(0)) + token.substring(1) : token);
            }
        }
        return out.toString();
    }
}
