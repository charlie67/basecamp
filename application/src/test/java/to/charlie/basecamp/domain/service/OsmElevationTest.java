package to.charlie.basecamp.domain.service;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;

class OsmElevationTest {

	@Test
	void parse_whenPlainMetres_thenAsTheyAre() {
		assertThat(OsmElevation.parse("1085")).isEqualTo(1085.0);
		assertThat(OsmElevation.parse("978.2")).isEqualTo(978.2);
		assertThat(OsmElevation.parse("978 m")).isEqualTo(978.0);
		assertThat(OsmElevation.parse(" 978m")).isEqualTo(978.0);
	}

	@Test
	void parse_whenComma_thenThousandsOrDecimalByWhatFollows() {
		assertThat(OsmElevation.parse("3,563")).isEqualTo(3563.0);
		assertThat(OsmElevation.parse("1085,5")).isEqualTo(1085.5);
	}

	@Test
	void parse_whenFeet_thenConvertedToMetres() {
		assertThat(OsmElevation.parse("3209 ft")).isCloseTo(978.1, within(0.1));
		assertThat(OsmElevation.parse("3209'")).isCloseTo(978.1, within(0.1));
	}

	@Test
	void parse_whenSeveralValues_thenTheFirst() {
		assertThat(OsmElevation.parse("978;980")).isEqualTo(978.0);
	}

	@Test
	void parse_whenMissingOrNonsense_thenNull() {
		assertThat(OsmElevation.parse(null)).isNull();
		assertThat(OsmElevation.parse("")).isNull();
		assertThat(OsmElevation.parse("unknown")).isNull();
		assertThat(OsmElevation.parse("1.085.5")).isNull();
		assertThat(OsmElevation.parse("98765")).isNull();
	}
}
