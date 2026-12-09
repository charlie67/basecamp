package to.charlie.basecamp.domain.service;

import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * A peak's height from OpenStreetMap's {@code ele} tag. That should be plain metres, but is free
 * text, and turns up as {@code 978 m}, {@code 3,563}, {@code 1085,5}, {@code 3200 ft} and the like.
 */
final class OsmElevation {

	private static final Pattern NUMBER = Pattern.compile("^\\s*(-?\\d+(?:[.,]\\d+)*)");
	// A comma between groups of three is a thousands separator; otherwise it is a decimal point.
	private static final Pattern THOUSANDS = Pattern.compile("^-?\\d{1,3}(,\\d{3})+$");
	private static final double METRES_PER_FOOT = 0.3048;
	// Lower than the Dead Sea or higher than Everest is a mistake in the tag.
	private static final double LOWEST = -450;
	private static final double HIGHEST = 8_900;

	private OsmElevation() {}

	/** Metres, or null where the tag is missing or makes no sense. */
	static Double parse(final String ele) {
		if (ele == null) {
			return null;
		}
		final Matcher matcher = NUMBER.matcher(ele);
		if (!matcher.find()) {
			return null;
		}
		String number = matcher.group(1);
		number = THOUSANDS.matcher(number).matches() ? number.replace(",", "") : number.replace(',', '.');
		final double metres;
		try {
			final double value = Double.parseDouble(number);
			final String unit = ele.substring(matcher.end()).trim().toLowerCase(Locale.ROOT);
			metres = unit.startsWith("ft") || unit.startsWith("feet") || unit.startsWith("'") ? value * METRES_PER_FOOT : value;
		} catch (final NumberFormatException e) {
			// Several decimal points, as in "1.085.5".
			return null;
		}
		return metres >= LOWEST && metres <= HIGHEST ? metres : null;
	}
}
