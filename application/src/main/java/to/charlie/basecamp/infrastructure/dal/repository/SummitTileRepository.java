package to.charlie.basecamp.infrastructure.dal.repository;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;
import to.charlie.basecamp.domain.model.entity.SummitTileEntity;
import to.charlie.basecamp.domain.model.entity.SummitTileId;

import java.time.Instant;

@Repository
public interface SummitTileRepository extends JpaRepository<SummitTileEntity, SummitTileId> {

	/** How many of the tiles in a block have had their peaks fetched since the given time. */
	@Query("select count(t) from SummitTileEntity t where t.id.latIndex between :firstRow and :lastRow "
					+ "and t.id.lonIndex between :firstCol and :lastCol and t.fetchedAt > :since")
	long countFetchedSince(@Param("firstRow") int firstRow, @Param("firstCol") int firstCol,
	                       @Param("lastRow") int lastRow, @Param("lastCol") int lastCol, @Param("since") Instant since);
}
