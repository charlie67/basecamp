package to.charlie.basecamp.domain.service;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

class NationalMapCoverageTest {

	private static NationalMapCoverage coverage;

	@BeforeAll
	static void load() {
		coverage = new NationalMapCoverage();
	}

	@ParameterizedTest(name = "{0}")
	@CsvSource({
					"Scafell Pike, -3.211, 54.454, GB",
					"Ben Nevis, -5.004, 56.797, GB",
					"Off Land's End, -5.80, 50.05, GB",
					"Mount Washington, -71.303, 44.271, US",
					"Denali, -151.007, 63.069, US",
					"Mauna Kea, -155.468, 19.821, US",
					"Zermatt, 7.749, 46.020, CH",
					"Vaduz, 9.521, 47.141, CH",
					"Galdhøpiggen, 8.312, 61.636, NO",
					"Garmisch-Partenkirchen, 11.095, 47.492, DE",
					"Chamonix, 6.869, 45.924, FR",
					"Calais, 1.858, 50.951, FR",
					"Réunion, 55.48, -21.10, FR",
					"Aneto, 0.657, 42.631, ES",
					"Teide, -16.642, 28.272, ES",
					"Mount Fuji, 138.727, 35.361, JP",
					"Banff, -115.571, 51.178, CA",
					"Uluru, 131.036, -25.345, AU",
			})
	void regionsAt_whenInACountryWithANationalMap_thenThatCountry(final String place, final double lon, final double lat,
	                                                               final String region) {
		assertThat(coverage.regionsAt(lon, lat)).containsExactly(region);
	}

	@ParameterizedTest(name = "{0}")
	@CsvSource({
					"Kosciuszko, 148.263, -36.456, AU-NSW",
					"Canberra, 149.128, -35.282, AU-NSW",
					"Cradle Mountain, 145.951, -41.684, AU-TAS",
			})
	void regionsAt_whenInAnAustralianStateWithItsOwnMap_thenThatStateAndAustralia(final String place, final double lon,
	                                                                              final double lat, final String state) {
		assertThat(coverage.regionsAt(lon, lat)).containsExactlyInAnyOrder(state, "AU");
	}

	@ParameterizedTest(name = "{0}")
	@CsvSource({
					"Dublin, -6.260, 53.350",
					"Belfast, -5.930, 54.597",
					"Courmayeur, 6.972, 45.792",
					"Innsbruck, 11.404, 47.269",
					"Mid-Atlantic, -30.0, 40.0",
					"Kathmandu, 85.324, 27.717",
					"Auckland, 174.763, -36.848",
					"Longyearbyen, 15.65, 78.22",
			})
	void regionsAt_whenNoFreeNationalMap_thenNone(final String place, final double lon, final double lat) {
		assertThat(coverage.regionsAt(lon, lat)).isEqualTo(Set.of());
	}
}
