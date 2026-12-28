package ba.ribolov.site.internal;

import ba.ribolov.waters.model.AreaGuide;
import java.time.*;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;
import static org.assertj.core.api.Assertions.assertThat;

class WaterConditionsTests {
    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final LocalDateTime NOW = LocalDateTime.parse("2026-06-20T15:10");
    private static final PublicWaters.Water VRBAS = new PublicWaters.Water(UUID.randomUUID(), "Rijeka Vrbas – tok",
            AreaGuide.Kind.RIVER, "Područje", "Udruženje", 44.76, 17.19);
    private static final String RS = """
            [{"Ријека":"Врбас","Станица":"Бања Лука","Lat":44.76468,"Lon":17.18852,
              "Вријеме":"2026-06-20T15:00:00","Водостај":-12.5,"Температура Воде":14.5},
             {"Ријека":"Босна","Станица":"Друга","Lat":44.76,"Lon":17.19,
              "Вријеме":"2026-06-20T14:00:00","Водостај":0,"Температура Воде":"*"},
             {"Ријека":"Врбас","Станица":"Стара","Вријеме":"2026-06-19T15:00:00","Водостај":22},
             {"Ријека":"Врбас","Станица":"Грешка","Вријеме":"2026-06-20T15:00:00","Водостај":"-"}]
            """;
    private static final String META = """
            {"Rec":[{"id":"1","ime":"HS Test","vodotoknaziv":"Una","x":44.1,"y":16.8}]}
            """;
    private static final String LEVELS = """
            [{"id":"1","unit":"cm","values":[{"date":"2026-06-20","time":"11:30:00","level":"42.7"},
              {"date":"2026-06-20","time":"11:00:00","level":"39.4"},{"date":"2026-06-21","time":"08:00:00","level":"100"}]},
             {"id":"1","unit":"m3/s","values":[{"date":"2026-06-20","time":"15:00:00","level":"30"}]}]
            """;
    private static final String WEATHER = """
            {"timezone":"Europe/Sarajevo","current":{"time":"2026-06-20T15:00","temperature_2m":21.4,
              "wind_speed_10m":8.5,"wind_direction_10m":177},"daily":{"time":["2026-06-20","2026-06-21","2026-06-22"],
              "temperature_2m_min":[14,15,16],"temperature_2m_max":[24,25,26],"precipitation_sum":[0,2.5,null],
              "wind_speed_10m_max":[14,18,19],"sunrise":["2026-06-20T05:04"],"sunset":["2026-06-20T20:36"]}}
            """;

    @Test
    void currentWeatherAndThreeDaysKeepNullSeparateFromZero() {
        var data = WaterConditions.combine(VRBAS, JSON.readTree(WEATHER), JSON.readTree("[]"),
                JSON.readTree("{}"), JSON.readTree("[]"), NOW);
        assertThat(data.weather().temperature()).isEqualTo(21.4);
        assertThat(data.weather().days()).hasSize(3);
        assertThat(data.weather().days().getFirst().sunrise()).isEqualTo("05:04");
        assertThat(data.weather().days().getFirst().sunset()).isEqualTo("20:36");
        assertThat(data.weather().days()).extracting(WaterConditions.Day::rainMm).containsExactly(0.0, 2.5, null);
        assertThat(data.unavailable()).containsExactly("RHMZ", "SAVA");
    }

    @Test
    void aNearbyStationOnAnotherRiverIsNotSuggestedAndUnavailableSourcesAreIndependent() {
        var data = WaterConditions.combine(VRBAS, JSON.readTree("{}"), JSON.readTree(RS),
                JSON.readTree(META), JSON.readTree(LEVELS), NOW);
        assertThat(data.weather()).isNull();
        assertThat(data.stations()).hasSize(3);
        assertThat(data.stations().getFirst().waterC()).isNull();
        var chosen = data.stations().get(data.suggested());
        assertThat(chosen.name()).isEqualTo("Banja Luka");
        assertThat(chosen.levelCm()).isEqualTo(-12.5);
        assertThat(chosen.waterC()).isEqualTo(14.5);
        var other = data.stations().getLast();
        assertThat(other.delayed()).isTrue();
        assertThat(other.levelCm()).isEqualTo(42.7);
        assertThat(other.previousCm()).isEqualTo(39.4);
        assertThat(data.unavailable()).isEmpty();
    }

    @Test
    void noCoordinatesStillAllowsManualStationSelectionAndNoNetworkWhenDisabled() {
        var water = new PublicWaters.Water(UUID.randomUUID(), "Vrbas", AreaGuide.Kind.RIVER, "Tok", "Klub", null, null);
        var data = WaterConditions.combine(water, JSON.readTree("{}"), JSON.readTree(RS), JSON.readTree("{}"), JSON.readTree("[]"), NOW);
        assertThat(data.suggested()).isNull();
        assertThat(data.stations()).hasSize(2).allSatisfy(station -> assertThat(station.distanceKm()).isNull());
        var clock = Clock.systemUTC();
        var off = new WaterConditions(new ConditionsFeeds(clock, "", false), clock).load(VRBAS);
        assertThat(off.weather()).isNull();
        assertThat(off.stations()).isEmpty();
    }
}
