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
 * The weather fetched for one point of the map overlay's lattice on one past day, as Open-Meteo
 * returned it. Like {@link SunsetMapWeatherEntity}, but kept for good: a past day's weather
 * never changes, so it is only fetched again if the map's model does.
 */
@Entity
@Table(name = "sunset_map_history_weather")
@Getter
@Setter
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class SunsetMapHistoryEntity {

	@EmbeddedId
	private SunsetMapHistoryId id;

	@Column(name = "fetched_at", nullable = false)
	private Instant fetchedAt;

	/** The model the forecast was asked for, so a change of model refetches. */
	@Column(name = "model", nullable = false)
	private String model;

	/**
	 * Hourly weather and the sunset and sunrise times at the point, for the day either side of
	 * the one asked about as well, so the hours before a sunrise and after a late sunset are there.
	 */
	@JdbcTypeCode(SqlTypes.JSON)
	@Column(name = "forecast", nullable = false)
	private Map<String, Object> forecast;
}
