package to.charlie.basecamp.infrastructure.dal.repository;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;
import to.charlie.basecamp.domain.model.entity.SunsetHistoryEntity;
import to.charlie.basecamp.domain.model.entity.SunsetHistoryId;

@Repository
public interface SunsetHistoryRepository extends JpaRepository<SunsetHistoryEntity, SunsetHistoryId> {
}
