package to.charlie.basecamp.domain.model.entity;

import jakarta.persistence.Column;
import jakarta.persistence.EmbeddedId;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

import java.time.Instant;
import java.util.Map;

/**
 * The weather last fetched for one cell of the summits layer, as Open-Meteo returned it: at the
 * ground and at the pressure levels around the summits in the cell. Keyed like the sunset map's
 * lattice, though on a lattice of its own.
 */
@Entity
@Table(name = "summit_weather")
@Getter
@Setter
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class SummitWeatherEntity {

	@EmbeddedId
	private SunsetMapPointId id;

	@Column(name = "fetched_at", nullable = false)
	private Instant fetchedAt;

	/** The model the forecast was asked for, so a change of model refetches. */
	@Column(name = "model", nullable = false)
	private String model;

	@JdbcTypeCode(SqlTypes.JSON)
	@Column(name = "forecast", nullable = false)
	private Map<String, Object> forecast;
}
