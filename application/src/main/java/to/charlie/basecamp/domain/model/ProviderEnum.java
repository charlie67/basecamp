package to.charlie.basecamp.domain.model;

public enum ProviderEnum {
	OS_MAPS,
	MAP_BOX,
	/** The free national mapping agencies' maps, one {@link NationalMap} per map name. */
	NATIONAL,
	/** OS in Great Britain and each country's national map elsewhere, as one layer. */
	TOPO
}
