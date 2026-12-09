package to.charlie.basecamp.infrastructure.dal.repository;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;
import to.charlie.basecamp.domain.model.entity.SunsetMapHistoryEntity;
import to.charlie.basecamp.domain.model.entity.SunsetMapHistoryId;

@Repository
public interface SunsetMapHistoryRepository extends JpaRepository<SunsetMapHistoryEntity, SunsetMapHistoryId> {
}
