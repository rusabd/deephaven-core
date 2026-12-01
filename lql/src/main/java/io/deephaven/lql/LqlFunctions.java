//
// Copyright (c) 2016-2026 Deephaven Data Labs and Patent Pending
//
package io.deephaven.lql;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.deephaven.util.QueryConstants;

import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Pattern;

/**
 * Runtime helper functions invoked by Deephaven query expressions compiled from OCI Logging Query Language (LQL).
 */
public final class LqlFunctions {
    private static final ObjectMapper JSON_MAPPER = new ObjectMapper();
    private static final int MAX_CACHED_PATTERNS = 1024;
    private static final ConcurrentHashMap<String, Pattern> WILDCARD_CACHE = new ConcurrentHashMap<>();
    private static final ConcurrentHashMap<String, DateTimeFormatter> FORMATTER_CACHE = new ConcurrentHashMap<>();

    private static final Pattern INTERVAL_PATTERN = Pattern.compile("^([0-9]+)([dhmsDHMS])$");

    private static final class LastJsonParse {
        String source;
        JsonNode root;
    }

    private static final ThreadLocal<LastJsonParse> LAST_JSON = ThreadLocal.withInitial(LastJsonParse::new);

    private LqlFunctions() {}

    // ======================== JSON / Nested Field Extraction ========================

    /**
     * Extracts a nested field path from a JSON string or {@link Map}.
     *
     * @param container a JSON-formatted {@link String}, a {@link Map}, or {@code null}
     * @param path field path segments
     * @return the extracted value ({@link String}, {@link Long}, {@link Double}, {@link Boolean}, {@link List},
     *         {@link Map}), or {@code null} if absent or invalid
     */
    public static Object extractField(Object container, String... path) {
        if (container == null || path == null || path.length == 0) {
            return null;
        }
        if (container instanceof Map<?, ?> map) {
            Object current = map;
            for (String segment : path) {
                if (current instanceof Map<?, ?> m) {
                    current = m.get(segment);
                } else {
                    return null;
                }
            }
            return normalizeExtractedValue(current);
        }
        if (container instanceof CharSequence cs) {
            final String json = cs.toString();
            final JsonNode root = parseJsonCached(json);
            if (root == null) {
                return null;
            }
            JsonNode current = root;
            for (String segment : path) {
                if (current == null || !current.isObject()) {
                    return null;
                }
                current = current.get(segment);
            }
            return convertJsonNode(current);
        }
        return null;
    }

    private static JsonNode parseJsonCached(String json) {
        if (json.isEmpty()) {
            return null;
        }
        final LastJsonParse cache = LAST_JSON.get();
        if (json.equals(cache.source)) {
            return cache.root;
        }
        try {
            final JsonNode node = JSON_MAPPER.readTree(json);
            cache.source = json;
            cache.root = node;
            return node;
        } catch (JsonProcessingException e) {
            cache.source = json;
            cache.root = null;
            return null;
        }
    }

    private static Object convertJsonNode(JsonNode node) {
        if (node == null || node.isNull() || node.isMissingNode()) {
            return null;
        }
        if (node.isTextual()) {
            return node.asText();
        }
        if (node.isIntegralNumber()) {
            return node.asLong();
        }
        if (node.isFloatingPointNumber()) {
            return node.asDouble();
        }
        if (node.isBoolean()) {
            return node.asBoolean();
        }
        if (node.isArray()) {
            final List<Object> list = new ArrayList<>(node.size());
            for (JsonNode elem : node) {
                list.add(convertJsonNode(elem));
            }
            return Collections.unmodifiableList(list);
        }
        if (node.isObject()) {
            final Map<String, Object> map = new LinkedHashMap<>();
            for (Map.Entry<String, JsonNode> e : node.properties()) {
                map.put(e.getKey(), convertJsonNode(e.getValue()));
            }
            return Collections.unmodifiableMap(map);
        }
        return node.asText();
    }

    private static Object normalizeExtractedValue(Object value) {
        if (value instanceof Integer i) {
            return i.longValue();
        }
        if (value instanceof Short s) {
            return s.longValue();
        }
        if (value instanceof Byte b) {
            return b.longValue();
        }
        if (value instanceof Float f) {
            return f.doubleValue();
        }
        return value;
    }

    // ======================== Wildcard & Full-Text Search ========================

    /**
     * Converts an OCI Logging wildcard string (where {@code *} matches any sequence of characters) to a compiled
     * {@link Pattern}.
     */
    public static Pattern compileWildcardPattern(String wildcard) {
        if (WILDCARD_CACHE.size() > MAX_CACHED_PATTERNS) {
            WILDCARD_CACHE.clear();
        }
        return WILDCARD_CACHE.computeIfAbsent(wildcard, LqlFunctions::buildWildcardRegex);
    }

    private static Pattern buildWildcardRegex(String wildcard) {
        final StringBuilder regex = new StringBuilder(wildcard.length() + 16);
        final StringBuilder literal = new StringBuilder();
        for (int i = 0; i < wildcard.length(); i++) {
            final char c = wildcard.charAt(i);
            if (c == '*') {
                if (literal.length() > 0) {
                    regex.append(Pattern.quote(literal.toString()));
                    literal.setLength(0);
                }
                regex.append(".*");
            } else {
                literal.append(c);
            }
        }
        if (literal.length() > 0) {
            regex.append(Pattern.quote(literal.toString()));
        }
        return Pattern.compile(regex.toString(), Pattern.DOTALL);
    }

    public static boolean wildcardMatch(Object value, String pattern) {
        if (value == null || pattern == null) {
            return false;
        }
        return compileWildcardPattern(pattern).matcher(value.toString()).matches();
    }

    /**
     * Synthesized {@code logContent} matching across all columns of a row when no explicit {@code logContent} column
     * exists.
     */
    public static boolean matchesAny(String pattern, boolean wildcard, Object... values) {
        if (pattern == null || values == null) {
            return false;
        }
        final Pattern compiled = wildcard ? compileWildcardPattern(pattern) : null;
        for (Object value : values) {
            if (isNull(value)) {
                continue;
            }
            final String text = value.toString();
            if (wildcard) {
                if (compiled.matcher(text).matches()) {
                    return true;
                }
            } else if (pattern.equals(text)) {
                return true;
            }
        }
        return false;
    }

    public static String formatLogContent(Object... values) {
        if (values == null || values.length == 0) {
            return "";
        }
        final StringBuilder sb = new StringBuilder();
        for (Object value : values) {
            if (isNull(value)) {
                continue;
            }
            if (sb.length() > 0) {
                sb.append(' ');
            }
            sb.append(value);
        }
        return sb.toString();
    }

    // ======================== Null Checks ========================

    public static boolean isNull(Object value) {
        if (value == null) {
            return true;
        }
        if (value instanceof Long l) {
            return l == QueryConstants.NULL_LONG;
        }
        if (value instanceof Integer i) {
            return i == QueryConstants.NULL_INT;
        }
        if (value instanceof Double d) {
            return d == QueryConstants.NULL_DOUBLE;
        }
        if (value instanceof Float f) {
            return f == QueryConstants.NULL_FLOAT;
        }
        if (value instanceof Short s) {
            return s == QueryConstants.NULL_SHORT;
        }
        if (value instanceof Byte b) {
            return b == QueryConstants.NULL_BYTE;
        }
        if (value instanceof Character c) {
            return c == QueryConstants.NULL_CHAR;
        }
        return false;
    }

    public static boolean isNull(long value) {
        return value == QueryConstants.NULL_LONG;
    }

    public static boolean isNull(int value) {
        return value == QueryConstants.NULL_INT;
    }

    public static boolean isNull(short value) {
        return value == QueryConstants.NULL_SHORT;
    }

    public static boolean isNull(byte value) {
        return value == QueryConstants.NULL_BYTE;
    }

    public static boolean isNull(double value) {
        return value == QueryConstants.NULL_DOUBLE;
    }

    public static boolean isNull(float value) {
        return value == QueryConstants.NULL_FLOAT;
    }

    public static boolean isNull(char value) {
        return value == QueryConstants.NULL_CHAR;
    }

    public static boolean isNull(boolean value) {
        return false;
    }

    public static boolean isNotNull(Object value) {
        return !isNull(value);
    }

    public static boolean isNotNull(long value) {
        return !isNull(value);
    }

    public static boolean isNotNull(int value) {
        return !isNull(value);
    }

    public static boolean isNotNull(short value) {
        return !isNull(value);
    }

    public static boolean isNotNull(byte value) {
        return !isNull(value);
    }

    public static boolean isNotNull(double value) {
        return !isNull(value);
    }

    public static boolean isNotNull(float value) {
        return !isNull(value);
    }

    public static boolean isNotNull(char value) {
        return !isNull(value);
    }

    public static boolean isNotNull(boolean value) {
        return true;
    }

    public static boolean isTrue(Object value) {
        return Boolean.TRUE.equals(value);
    }

    public static boolean isTrue(boolean value) {
        return value;
    }

    // ======================== Dynamic Comparisons & Arithmetic ========================

    public static boolean eq(Object a, Object b) {
        final boolean aNull = isNull(a);
        final boolean bNull = isNull(b);
        if (aNull && bNull) {
            return true;
        }
        if (aNull || bNull) {
            return false;
        }
        if (a instanceof Number na && b instanceof Number nb) {
            if (isIntegral(na) && isIntegral(nb)) {
                return na.longValue() == nb.longValue();
            }
            return Double.compare(na.doubleValue(), nb.doubleValue()) == 0;
        }
        if (a instanceof Instant ia && b instanceof CharSequence sb) {
            final Instant ib = tryParseTimestamp(sb.toString());
            return ib != null && ia.equals(ib);
        }
        if (b instanceof Instant ib && a instanceof CharSequence sa) {
            final Instant ia = tryParseTimestamp(sa.toString());
            return ia != null && ia.equals(ib);
        }
        return a.equals(b);
    }

    public static boolean neq(Object a, Object b) {
        return !eq(a, b);
    }

    public static boolean gt(Object a, Object b) {
        final Integer cmp = compareNonNull(a, b);
        return cmp != null && cmp > 0;
    }

    public static boolean gte(Object a, Object b) {
        final Integer cmp = compareNonNull(a, b);
        return cmp != null && cmp >= 0;
    }

    public static boolean lt(Object a, Object b) {
        final Integer cmp = compareNonNull(a, b);
        return cmp != null && cmp < 0;
    }

    public static boolean lte(Object a, Object b) {
        final Integer cmp = compareNonNull(a, b);
        return cmp != null && cmp <= 0;
    }

    @SuppressWarnings({"rawtypes", "unchecked"})
    private static Integer compareNonNull(Object a, Object b) {
        if (isNull(a) || isNull(b)) {
            return null;
        }
        if (a instanceof Number na && b instanceof Number nb) {
            if (isIntegral(na) && isIntegral(nb)) {
                return Long.compare(na.longValue(), nb.longValue());
            }
            return Double.compare(na.doubleValue(), nb.doubleValue());
        }
        if (a instanceof Instant ia) {
            final Instant ib = toInstant(b);
            return ib == null ? null : ia.compareTo(ib);
        }
        if (b instanceof Instant ib) {
            final Instant ia = toInstant(a);
            return ia == null ? null : ia.compareTo(ib);
        }
        if (a.getClass().equals(b.getClass()) && a instanceof Comparable ca) {
            return ca.compareTo(b);
        }
        if (a instanceof CharSequence && b instanceof CharSequence) {
            return a.toString().compareTo(b.toString());
        }
        return null;
    }

    private static boolean isIntegral(Number n) {
        return n instanceof Byte || n instanceof Short || n instanceof Integer || n instanceof Long;
    }

    public static double add(Object a, Object b) {
        if (isNull(a) || isNull(b)) {
            return QueryConstants.NULL_DOUBLE;
        }
        return toDouble(a) + toDouble(b);
    }

    public static double sub(Object a, Object b) {
        if (isNull(a) || isNull(b)) {
            return QueryConstants.NULL_DOUBLE;
        }
        return toDouble(a) - toDouble(b);
    }

    public static double mul(Object a, Object b) {
        if (isNull(a) || isNull(b)) {
            return QueryConstants.NULL_DOUBLE;
        }
        return toDouble(a) * toDouble(b);
    }

    public static double div(Object a, Object b) {
        if (isNull(a) || isNull(b)) {
            return QueryConstants.NULL_DOUBLE;
        }
        return toDouble(a) / toDouble(b);
    }

    public static double negate(Object a) {
        if (isNull(a)) {
            return QueryConstants.NULL_DOUBLE;
        }
        return -toDouble(a);
    }

    private static double toDouble(Object v) {
        if (v instanceof Number n) {
            return n.doubleValue();
        }
        return Double.parseDouble(v.toString());
    }

    // ======================== String Scalar Functions ========================

    public static String concat(Object... args) {
        if (args == null || args.length == 0) {
            return "";
        }
        final StringBuilder sb = new StringBuilder();
        for (Object arg : args) {
            if (!isNull(arg)) {
                sb.append(arg);
            }
        }
        return sb.toString();
    }

    public static String upper(Object value) {
        if (isNull(value)) {
            return null;
        }
        return value.toString().toUpperCase(Locale.ROOT);
    }

    public static String lower(Object value) {
        if (isNull(value)) {
            return null;
        }
        return value.toString().toLowerCase(Locale.ROOT);
    }

    public static String substr(Object value, long start) {
        if (isNull(value) || isNull(start)) {
            return null;
        }
        final String s = value.toString();
        final int begin = (int) Math.max(0L, Math.min(start, s.length()));
        return s.substring(begin);
    }

    public static String substr(Object value, long start, long length) {
        if (isNull(value) || isNull(start) || isNull(length)) {
            return null;
        }
        final String s = value.toString();
        if (length <= 0 || start >= s.length()) {
            return "";
        }
        final int begin = (int) Math.max(0L, start);
        final int end = (int) Math.min((long) s.length(), (long) begin + length);
        return s.substring(begin, end);
    }

    public static boolean containsCi(Object haystack, Object needle) {
        return contains(haystack, needle, false);
    }

    public static boolean containsCi(Object haystack, Object needle, boolean caseSensitive) {
        return contains(haystack, needle, caseSensitive);
    }

    public static boolean containsCs(Object haystack, Object needle) {
        return contains(haystack, needle, true);
    }

    public static boolean containsCs(Object haystack, Object needle, boolean caseSensitive) {
        return contains(haystack, needle, caseSensitive);
    }

    private static boolean contains(Object haystack, Object needle, boolean caseSensitive) {
        if (isNull(haystack) || isNull(needle)) {
            return false;
        }
        final String h = haystack.toString();
        final String n = needle.toString();
        if (caseSensitive) {
            return h.contains(n);
        }
        return h.toLowerCase(Locale.ROOT).contains(n.toLowerCase(Locale.ROOT));
    }

    // ======================== Time Functions ========================

    /**
     * Parses an OCI Logging interval string matching {@code [0-9]+(d|h|m|s)} into seconds.
     */
    public static long parseIntervalSeconds(String intervalSpec) {
        if (intervalSpec == null) {
            throw new IllegalArgumentException("Interval must not be null");
        }
        final var matcher = INTERVAL_PATTERN.matcher(intervalSpec.trim());
        if (!matcher.matches()) {
            throw new IllegalArgumentException(
                    "Invalid interval '" + intervalSpec + "'; expected '[0-9]+(d|h|m|s)'");
        }
        final long amount = Long.parseLong(matcher.group(1));
        if (amount <= 0) {
            throw new IllegalArgumentException("Interval amount must be positive: " + intervalSpec);
        }
        final char unit = Character.toLowerCase(matcher.group(2).charAt(0));
        return switch (unit) {
            case 'd' -> Math.multiplyExact(amount, 86_400L);
            case 'h' -> Math.multiplyExact(amount, 3_600L);
            case 'm' -> Math.multiplyExact(amount, 60L);
            case 's' -> amount;
            default -> throw new IllegalArgumentException("Unsupported interval unit: " + unit);
        };
    }

    public static long intervalNanos(long amount, char unit) {
        final long seconds = switch (Character.toLowerCase(unit)) {
            case 'd' -> Math.multiplyExact(amount, 86_400L);
            case 'h' -> Math.multiplyExact(amount, 3_600L);
            case 'm' -> Math.multiplyExact(amount, 60L);
            case 's' -> amount;
            default -> throw new IllegalArgumentException("Unsupported interval unit: " + unit);
        };
        return Math.multiplyExact(seconds, 1_000_000_000L);
    }

    /**
     * Rounds a timestamp down to the nearest multiple of the given interval ({@code '[0-9]+(d|h|m|s)'}).
     */
    public static Instant rounddown(Object timestamp, String intervalSpec) {
        final Instant instant = toInstant(timestamp);
        if (instant == null) {
            return null;
        }
        final long stepSeconds = parseIntervalSeconds(intervalSpec);
        final long flooredSeconds = Math.floorDiv(instant.getEpochSecond(), stepSeconds) * stepSeconds;
        return Instant.ofEpochSecond(flooredSeconds);
    }

    public static long rounddownEpochMillis(long epochMillis, String intervalSpec) {
        if (epochMillis == QueryConstants.NULL_LONG) {
            return QueryConstants.NULL_LONG;
        }
        final long stepMillis = Math.multiplyExact(parseIntervalSeconds(intervalSpec), 1_000L);
        return Math.floorDiv(epochMillis, stepMillis) * stepMillis;
    }

    /**
     * Formats a timestamp into a string in UTC using either a Java {@link DateTimeFormatter} pattern or common
     * strftime-style specifiers (e.g. {@code %Y-%m-%d %H:%M:%S}).
     */
    public static String timeFormat(Object timestamp, String format) {
        if (format == null) {
            return null;
        }
        final Instant instant = toInstant(timestamp);
        if (instant == null) {
            return null;
        }
        final DateTimeFormatter formatter = FORMATTER_CACHE.computeIfAbsent(format, LqlFunctions::buildDateFormatter);
        return formatter.format(instant);
    }

    private static DateTimeFormatter buildDateFormatter(String format) {
        final String pattern = format.indexOf('%') >= 0 ? convertStrftimeToJavaPattern(format) : format;
        return DateTimeFormatter.ofPattern(pattern, Locale.ROOT).withZone(ZoneOffset.UTC);
    }

    private static String convertStrftimeToJavaPattern(String strftime) {
        final StringBuilder sb = new StringBuilder(strftime.length());
        for (int i = 0; i < strftime.length(); i++) {
            final char c = strftime.charAt(i);
            if (c == '%' && i + 1 < strftime.length()) {
                final char spec = strftime.charAt(++i);
                switch (spec) {
                    case 'Y' -> sb.append("yyyy");
                    case 'y' -> sb.append("yy");
                    case 'm' -> sb.append("MM");
                    case 'd' -> sb.append("dd");
                    case 'H' -> sb.append("HH");
                    case 'I' -> sb.append("hh");
                    case 'M' -> sb.append("mm");
                    case 'S' -> sb.append("ss");
                    case 'L' -> sb.append("SSS");
                    case 'f' -> sb.append("SSSSSS");
                    case 'p' -> sb.append("a");
                    case 'Z' -> sb.append("z");
                    case 'z' -> sb.append("Z");
                    case 'a' -> sb.append("EEE");
                    case 'A' -> sb.append("EEEE");
                    case 'b', 'h' -> sb.append("MMM");
                    case 'B' -> sb.append("MMMM");
                    case '%' -> sb.append('%');
                    default -> sb.append('%').append(spec);
                }
            } else if (c == '\'') {
                sb.append("''");
            } else if ((c >= 'A' && c <= 'Z') || (c >= 'a' && c <= 'z')) {
                sb.append('\'').append(c).append('\'');
            } else {
                sb.append(c);
            }
        }
        return sb.toString();
    }

    /**
     * Parses an ISO-8601 date-time string (with or without timezone offset, defaulting to UTC) into an {@link Instant}.
     */
    public static Instant parseTimestamp(String iso) {
        final Instant parsed = tryParseTimestamp(iso);
        if (parsed == null) {
            throw new IllegalArgumentException("Invalid ISO-8601 timestamp: '" + iso + "'");
        }
        return parsed;
    }

    private static Instant tryParseTimestamp(String iso) {
        if (iso == null || iso.isEmpty()) {
            return null;
        }
        final String trimmed = iso.trim();
        try {
            return Instant.parse(trimmed);
        } catch (DateTimeParseException ignored) {
            // Try other ISO-8601 variants
        }
        try {
            return OffsetDateTime.parse(trimmed).toInstant();
        } catch (DateTimeParseException ignored) {
            // Try ZonedDateTime
        }
        try {
            return ZonedDateTime.parse(trimmed).toInstant();
        } catch (DateTimeParseException ignored) {
            // Try LocalDateTime (e.g., '2007-04-05T14:30' from OCI spec)
        }
        try {
            return LocalDateTime.parse(trimmed).toInstant(ZoneOffset.UTC);
        } catch (DateTimeParseException ignored) {
            // Try LocalDate
        }
        try {
            return LocalDate.parse(trimmed).atStartOfDay(ZoneOffset.UTC).toInstant();
        } catch (DateTimeParseException ignored) {
            return null;
        }
    }

    private static Instant toInstant(Object timestamp) {
        if (isNull(timestamp)) {
            return null;
        }
        if (timestamp instanceof Instant instant) {
            return instant;
        }
        if (timestamp instanceof Long l) {
            return Instant.ofEpochMilli(l);
        }
        if (timestamp instanceof Number n) {
            return Instant.ofEpochMilli(n.longValue());
        }
        if (timestamp instanceof CharSequence cs) {
            return tryParseTimestamp(cs.toString());
        }
        return null;
    }

    // ======================== Array Literals ========================

    public static List<Object> array(Object... elements) {
        if (elements == null || elements.length == 0) {
            return Collections.emptyList();
        }
        return Collections.unmodifiableList(Arrays.asList(elements));
    }
}
