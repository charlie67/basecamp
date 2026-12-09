package to.charlie.basecamp.domain.model.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Embeddable;
import lombok.AllArgsConstructor;
import lombok.EqualsAndHashCode;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;
import lombok.ToString;

import java.io.Serializable;

/**
 * Key for {@link SummitTileEntity}: which half-degree tile, counted from the equator and the
 * prime meridian, so that tile (0, 0) runs from 0° to 0.5° in both.
 */
@Embeddable
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@EqualsAndHashCode
@ToString
public class SummitTileId implements Serializable {

	@Column(name = "lat_index", nullable = false)
	private int latIndex;

	@Column(name = "lon_index", nullable = false)
	private int lonIndex;
}
