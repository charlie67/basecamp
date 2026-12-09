package to.charlie.basecamp.domain.model.entity;

import jakarta.persistence.Column;
import jakarta.persistence.EmbeddedId;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.time.Instant;

/** A half-degree tile whose peaks have been fetched from OpenStreetMap, and when. */
@Entity
@Table(name = "summit_tile")
@Getter
@Setter
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class SummitTileEntity {

	@EmbeddedId
	private SummitTileId id;

	@Column(name = "fetched_at", nullable = false)
	private Instant fetchedAt;
}
