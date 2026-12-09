package to.charlie.basecamp.domain.model.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Embeddable;
import lombok.AllArgsConstructor;
import lombok.EqualsAndHashCode;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;
import lombok.ToString;

import java.io.Serializable;
import java.time.LocalDate;

/** Key for {@link SunsetMapHistoryEntity}: a point of the map's lattice, as {@link SunsetMapPointId}, on one past day. */
@Embeddable
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@EqualsAndHashCode
@ToString
public class SunsetMapHistoryId implements Serializable {

	@Column(name = "lat_hundredths", nullable = false)
	private int latHundredths;

	@Column(name = "lon_hundredths", nullable = false)
	private int lonHundredths;

	@Column(name = "date", nullable = false)
	private LocalDate date;

	public static SunsetMapHistoryId of(final SunsetMapPointId point, final LocalDate date) {
		return new SunsetMapHistoryId(point.getLatHundredths(), point.getLonHundredths(), date);
	}

	public SunsetMapPointId point() {
		return new SunsetMapPointId(latHundredths, lonHundredths);
	}
}
