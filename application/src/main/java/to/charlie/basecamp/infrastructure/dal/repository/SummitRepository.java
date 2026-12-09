package to.charlie.basecamp.infrastructure.dal.repository;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;
import to.charlie.basecamp.domain.model.entity.SummitEntity;

import java.util.List;

@Repository
public interface SummitRepository extends JpaRepository<SummitEntity, Long> {

	@Query("select s from SummitEntity s where s.lat between :south and :north and s.lon between :west and :east")
	List<SummitEntity> findInArea(@Param("south") double south, @Param("west") double west,
	                              @Param("north") double north, @Param("east") double east);

	/** Half-open, like the tiles, so a peak on the edge between two areas belongs to one of them. */
	@Modifying
	@Query("delete from SummitEntity s where s.lat >= :south and s.lat < :north and s.lon >= :west and s.lon < :east")
	int deleteInArea(@Param("south") double south, @Param("west") double west,
	                 @Param("north") double north, @Param("east") double east);
}
