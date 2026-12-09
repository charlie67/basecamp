package to.charlie.basecamp.domain.model.dto.summit;

/** An area to fetch the peaks of ahead of time, edges in degrees. */
public record SummitAreaRequest(String name, Double south, Double west, Double north, Double east) {}
