package to.charlie.basecamp.domain.model.dto.summit;

import java.time.Instant;

/**
 * An area whose peaks are fetched ahead of time, and how far that has got.
 *
 * @param tiles        how many half-degree tiles the area takes in
 * @param tilesFetched how many of them have their peaks, and recently enough not to need them again
 */
public record SummitAreaResponse(
				long id,
				String name,
				double south,
				double west,
				double north,
				double east,
				Instant createdAt,
				int tiles,
				int tilesFetched
) {}
