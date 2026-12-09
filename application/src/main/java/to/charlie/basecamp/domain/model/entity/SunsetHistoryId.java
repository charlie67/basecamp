package to.charlie.basecamp.domain.model.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Embeddable;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import lombok.AllArgsConstructor;
import lombok.EqualsAndHashCode;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;
import to.charlie.basecamp.domain.model.SunEvent;

import java.io.Serializable;
import java.time.LocalDate;

/**
 * Key for {@link SunsetHistoryEntity}: the same grid cell and event as {@link SunsetCellId},
 * on one local day in the past.
 */
@Embeddable
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@EqualsAndHashCode
public class SunsetHistoryId implements Serializable {

	@Column(name = "lat_tenths", nullable = false)
	private int latTenths;

	@Column(name = "lon_tenths", nullable = false)
	private int lonTenths;

	@Enumerated(EnumType.STRING)
	@Column(name = "event", nullable = false)
	private SunEvent event;

	@Column(name = "date", nullable = false)
	private LocalDate date;

	public static SunsetHistoryId of(final SunsetCellId cell, final LocalDate date) {
		return new SunsetHistoryId(cell.getLatTenths(), cell.getLonTenths(), cell.getEvent(), date);
	}
}
