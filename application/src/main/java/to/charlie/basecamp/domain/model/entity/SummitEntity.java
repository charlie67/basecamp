package to.charlie.basecamp.domain.model.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

/** A peak as OpenStreetMap has it, keyed by its OpenStreetMap node. */
@Entity
@Table(name = "summit")
@Getter
@Setter
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class SummitEntity {

	@Id
	@Column(name = "osm_id")
	private Long osmId;

	@Column(name = "lat", nullable = false)
	private double lat;

	@Column(name = "lon", nullable = false)
	private double lon;

	/** Null for the many small peaks OpenStreetMap has no name for. */
	@Column(name = "name")
	private String name;

	/** Metres. Null while a peak without an {@code ele} tag has not yet been shown. */
	@Column(name = "elevation_m")
	private Double elevation;

	/** Whether {@link #elevation} is the terrain's height there rather than OpenStreetMap's. */
	@Column(name = "elevation_estimated", nullable = false)
	private boolean elevationEstimated;
}
