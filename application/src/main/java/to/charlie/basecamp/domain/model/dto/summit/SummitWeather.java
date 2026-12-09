package to.charlie.basecamp.domain.model.dto.summit;

import java.util.List;

/**
 * One summit and its weather at its own height, hour by hour, in step with
 * {@link SummitWeatherResponse#times()}. Any value is null for an hour the model had nothing for,
 * and every list is empty for a summit with no weather at all.
 *
 * @param id                 the peak's OpenStreetMap node
 * @param name               null for a peak OpenStreetMap has no name for
 * @param elevation          metres
 * @param elevationEstimated whether the height is the terrain's there, OpenStreetMap having none
 * @param temperature        °C
 * @param feelsLike          °C, with the wind chill
 * @param windSpeed          km/h
 * @param humidity           relative humidity, %
 * @param precipitation      mm over the hour, from the grid cell the summit is in
 * @param inCloud            whether the summit is in the cloud
 * @param cloudBase          metres: the base of the cloud the summit is in, or else of the nearest
 *                           above it; null where there is none up to {@code cloudCheckedTo}
 * @param cloudBaseLower     whether the cloud reaches as low as the forecast goes, so its base is
 *                           {@code cloudBase} or somewhere lower
 * @param cloudTopBelow      metres: the top of cloud lying below the summit; null where there is none
 * @param cloudCheckedTo     metres: how high the cloud was looked for
 * @param cloudFromRain      whether the summit is taken to be in cloud for the rain falling on it,
 *                           rather than for the air at its height, so the cloud's heights are unknown
 * @param modelGround        metres: the average height of the forecast's grid square, which a
 *                           summit far above shows the forecast is too coarse to see the hill;
 *                           null for a summit with no weather
 */
public record SummitWeather(
				long id,
				String name,
				double lat,
				double lon,
				double elevation,
				boolean elevationEstimated,
				List<Double> temperature,
				List<Double> feelsLike,
				List<Double> windSpeed,
				List<Double> humidity,
				List<Double> precipitation,
				List<Boolean> inCloud,
				List<Double> cloudBase,
				List<Boolean> cloudBaseLower,
				List<Double> cloudTopBelow,
				List<Double> cloudCheckedTo,
				List<Boolean> cloudFromRain,
				Double modelGround
) {}
