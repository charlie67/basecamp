package to.charlie.basecamp.domain.model.dto.summit;

import java.time.Instant;
import java.util.List;

/**
 * The summits in a view of the map, each with its weather.
 *
 * @param model            the one weather model the summits are forecast with
 * @param fetchedAt        when the oldest weather behind them was fetched; null with no summits
 * @param utcOffsetSeconds the offset from UTC in the middle of the view, for showing its local times
 * @param times            unix seconds of each hour forecast, from the current one on
 * @param stale            whether asking for fresh weather failed and some of it is older
 *                         cached weather instead, as old as {@code fetchedAt}
 * @param unavailable      how many summits in view have no weather at all, their lists empty
 * @param summits          highest first
 */
public record SummitWeatherResponse(
				String model,
				Instant fetchedAt,
				int utcOffsetSeconds,
				List<Long> times,
				boolean stale,
				int unavailable,
				List<SummitWeather> summits
) {}
