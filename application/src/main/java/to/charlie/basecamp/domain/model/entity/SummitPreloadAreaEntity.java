package to.charlie.basecamp.domain.model.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.time.Instant;

/** An area added on the site whose peaks are fetched ahead of being looked at. Edges in degrees. */
@Entity
@Table(name = "summit_preload_area")
@Getter
@Setter
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class SummitPreloadAreaEntity {

	@Id
	@GeneratedValue(strategy = GenerationType.IDENTITY)
	private Long id;

	@Column(name = "name", nullable = false)
	private String name;

	@Column(name = "south", nullable = false)
	private double south;

	@Column(name = "west", nullable = false)
	private double west;

	@Column(name = "north", nullable = false)
	private double north;

	@Column(name = "east", nullable = false)
	private double east;

	@Column(name = "created_at", nullable = false)
	private Instant createdAt;
}
