package to.charlie.basecamp.infrastructure.dal.dao;

import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;
import to.charlie.basecamp.domain.model.entity.SummitEntity;
import to.charlie.basecamp.domain.model.entity.SummitTileEntity;
import to.charlie.basecamp.infrastructure.dal.repository.SummitRepository;
import to.charlie.basecamp.infrastructure.dal.repository.SummitTileRepository;

import java.sql.Types;
import java.util.List;

@Component
@RequiredArgsConstructor
public class SummitDao {

	// An area of mountains can hold tens of thousands of peaks, which one insert apiece, as
	// saveAll would make them, takes far too long.
	private static final int BATCH_SIZE = 1_000;
	private static final String INSERT = "insert into summit (osm_id, lat, lon, name, elevation_m, elevation_estimated) "
					+ "values (?, ?, ?, ?, ?, ?) "
					// A peak moved into this area from one held elsewhere is moved, not doubled.
					+ "on conflict (osm_id) do update set lat = excluded.lat, lon = excluded.lon, name = excluded.name, "
					+ "elevation_m = excluded.elevation_m, elevation_estimated = excluded.elevation_estimated";

	private final SummitRepository summitRepository;
	private final SummitTileRepository summitTileRepository;
	private final JdbcTemplate jdbcTemplate;

	/**
	 * Swaps the peaks held for an area for a fresh set, and marks its tiles fetched, all at once:
	 * a peak taken off OpenStreetMap goes, and nobody sees the area half replaced. The area is
	 * half-open, like the tiles, and every one of the peaks must lie within it.
	 */
	@Transactional
	public void replaceArea(final double south, final double west, final double north, final double east,
	                        final List<SummitEntity> summits, final List<SummitTileEntity> tiles) {
		summitRepository.deleteInArea(south, west, north, east);
		jdbcTemplate.batchUpdate(INSERT, summits, BATCH_SIZE, (statement, summit) -> {
			statement.setLong(1, summit.getOsmId());
			statement.setDouble(2, summit.getLat());
			statement.setDouble(3, summit.getLon());
			statement.setString(4, summit.getName());
			if (summit.getElevation() == null) {
				statement.setNull(5, Types.DOUBLE);
			} else {
				statement.setDouble(5, summit.getElevation());
			}
			statement.setBoolean(6, summit.isElevationEstimated());
		});
		summitTileRepository.saveAll(tiles);
	}
}
