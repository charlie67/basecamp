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
import java.util.List;
import java.util.Map;

/**
 * The weather fetched for the sunset or the sunrise at one grid cell on one past day, as
 * Open-Meteo returned it. The same shape as {@link SunsetWeatherEntity}, but a row per day,
 * and kept for good: a past day's weather never changes, so it is only ever fetched once, unless
 * the configured models change.
 */
@Entity
@Table(name = "sunset_history_weather")
@Getter
@Setter
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class SunsetHistoryEntity {

	@EmbeddedId
	private SunsetHistoryId id;

	@Column(name = "fetched_at", nullable = false)
	private Instant fetchedAt;

	/** The models the responses below were asked for, so a change to the list refetches. */
	@Column(name = "models", nullable = false)
	private String models;

	/**
	 * Hourly weather and the sunset or sunrise times at the cell, for the day either side of the
	 * one asked about as well, so the hours before a sunrise and after a late sunset are there.
	 */
	@JdbcTypeCode(SqlTypes.JSON)
	@Column(name = "forecast", nullable = false)
	private Map<String, Object> forecast;

	/** Cloud at each point along the day's bearing toward the sun, nearest first. */
	@JdbcTypeCode(SqlTypes.JSON)
	@Column(name = "path", nullable = false)
	private List<Map<String, Object>> path;

	/** Null when the air quality request failed; the score goes ahead without it. */
	@JdbcTypeCode(SqlTypes.JSON)
	@Column(name = "aerosols")
	private Map<String, Object> aerosols;
}
