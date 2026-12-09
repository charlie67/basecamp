package to.charlie.basecamp.domain.model.dto.summit;

/**
 * A summit without its weather, for showing on the map while that is fetched.
 *
 * @param id                 the peak's OpenStreetMap node
 * @param name               null for a peak OpenStreetMap has no name for
 * @param elevation          metres
 * @param elevationEstimated whether the height is the terrain's there, OpenStreetMap having none
 */
public record SummitPeak(long id, String name, double lat, double lon, double elevation, boolean elevationEstimated) {}
