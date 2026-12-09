package to.charlie.basecamp.infrastructure.dal.repository;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;
import to.charlie.basecamp.domain.model.entity.SummitWeatherEntity;
import to.charlie.basecamp.domain.model.entity.SunsetMapPointId;

@Repository
public interface SummitWeatherRepository extends JpaRepository<SummitWeatherEntity, SunsetMapPointId> {
}
