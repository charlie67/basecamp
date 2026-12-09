package to.charlie.basecamp.domain.service;

import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;
import to.charlie.basecamp.configuration.SummitProperties;
import to.charlie.basecamp.domain.model.dto.summit.SummitAreaRequest;
import to.charlie.basecamp.domain.model.dto.summit.SummitAreaResponse;
import to.charlie.basecamp.domain.model.entity.SummitPreloadAreaEntity;
import to.charlie.basecamp.infrastructure.dal.repository.SummitPreloadAreaRepository;
import to.charlie.basecamp.infrastructure.dal.repository.SummitTileRepository;

import java.time.Instant;
import java.util.List;

import static org.springframework.http.HttpStatus.BAD_REQUEST;

/** The areas added on the site whose peaks are fetched ahead of time, and how far that has got. */
@Service
@RequiredArgsConstructor
public class SummitAreaService {

	private static final int MAX_NAME_LENGTH = 100;

	private final SummitPreloadAreaRepository areaRepository;
	private final SummitTileRepository tileRepository;
	private final SummitPreloader preloader;
	private final SummitProperties properties;

	public List<SummitAreaResponse> list() {
		final Instant fresh = Instant.now().minus(properties.getPeaksTtl());
		return areaRepository.findAllByOrderByCreatedAtAsc().stream().map(area -> response(area, fresh)).toList();
	}

	/** Adds an area and starts fetching its peaks straight away. */
	public SummitAreaResponse add(final SummitAreaRequest request) {
		final String name = request.name() == null ? "" : request.name().strip();
		if (name.isEmpty() || name.length() > MAX_NAME_LENGTH) {
			throw new ResponseStatusException(BAD_REQUEST, "name must be 1 to " + MAX_NAME_LENGTH + " characters");
		}
		final Double south = request.south();
		final Double west = request.west();
		final Double north = request.north();
		final Double east = request.east();
		// Written so that NaN fails too, which a plain range check would let through.
		if (south == null || west == null || north == null || east == null
						|| !(Math.abs(south) <= 90) || !(Math.abs(north) <= 90) || !(Math.abs(west) <= 180) || !(Math.abs(east) <= 180)
						|| !(south < north) || !(west < east)) {
			throw new ResponseStatusException(BAD_REQUEST,
							"south and north must be within ±90, west and east within ±180, and each pair in order");
		}
		if (SummitService.Tiles.of(south, west, north, east).count() > properties.getMaxPreloadTiles()) {
			throw new ResponseStatusException(HttpStatus.UNPROCESSABLE_CONTENT, "Area too large to fetch ahead - zoom in");
		}

		final SummitPreloadAreaEntity saved = areaRepository.save(SummitPreloadAreaEntity.builder()
						.name(name).south(south).west(west).north(north).east(east).createdAt(Instant.now())
						.build());
		preloader.start();
		return response(saved, Instant.now().minus(properties.getPeaksTtl()));
	}

	/** Stops fetching an area ahead of time. Its peaks are kept, like any others already fetched. */
	public void remove(final long id) {
		if (!areaRepository.existsById(id)) {
			throw new ResponseStatusException(HttpStatus.NOT_FOUND);
		}
		areaRepository.deleteById(id);
	}

	private SummitAreaResponse response(final SummitPreloadAreaEntity area, final Instant fresh) {
		final SummitService.Tiles tiles = SummitService.Tiles.of(area.getSouth(), area.getWest(), area.getNorth(), area.getEast());
		final long fetched = tileRepository.countFetchedSince(tiles.firstRow(), tiles.firstCol(), tiles.lastRow(), tiles.lastCol(), fresh);
		return new SummitAreaResponse(area.getId(), area.getName(), area.getSouth(), area.getWest(), area.getNorth(),
						area.getEast(), area.getCreatedAt(), tiles.count(), (int) fetched);
	}
}
