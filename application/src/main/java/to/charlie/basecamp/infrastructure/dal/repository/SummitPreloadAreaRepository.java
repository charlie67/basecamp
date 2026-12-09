package to.charlie.basecamp.infrastructure.dal.repository;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;
import to.charlie.basecamp.domain.model.entity.SummitPreloadAreaEntity;

import java.util.List;

@Repository
public interface SummitPreloadAreaRepository extends JpaRepository<SummitPreloadAreaEntity, Long> {

	List<SummitPreloadAreaEntity> findAllByOrderByCreatedAtAsc();
}
