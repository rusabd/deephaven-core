//
// Copyright (c) 2016-2026 Deephaven Data Labs and Patent Pending
//
package io.deephaven.lql;

import java.time.Instant;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

/**
 * Configuration and parameter bindings for LQL query compilation, including user parameters ({@code $name}) and OCI
 * Logging system parameters ({@code query.from}, {@code query.to}).
 */
public final class LqlOptions {
    public static final String PARAM_QUERY_FROM = "query.from";
    public static final String PARAM_QUERY_TO = "query.to";

    private static final LqlOptions EMPTY = builder().build();

    private final Map<String, Object> parameters;
    private final String queryFrom;
    private final String queryTo;
    private final String timestampColumn;

    private LqlOptions(Map<String, Object> parameters, String queryFrom, String queryTo, String timestampColumn) {
        this.parameters = Collections.unmodifiableMap(new LinkedHashMap<>(parameters));
        this.queryFrom = queryFrom;
        this.queryTo = queryTo;
        this.timestampColumn = timestampColumn;
    }

    public static LqlOptions empty() {
        return EMPTY;
    }

    public static Builder builder() {
        return new Builder();
    }

    public Map<String, Object> parameters() {
        return parameters;
    }

    public Optional<String> queryFrom() {
        return Optional.ofNullable(queryFrom);
    }

    public Optional<String> queryTo() {
        return Optional.ofNullable(queryTo);
    }

    /**
     * Optional timestamp column name to automatically filter using {@code query.from} and {@code query.to} immediately
     * after the {@code search} clause.
     */
    public Optional<String> timestampColumn() {
        return Optional.ofNullable(timestampColumn);
    }

    public Optional<Object> resolveParameter(String rawName) {
        final String key = rawName.startsWith("$") ? rawName.substring(1) : rawName;
        if (PARAM_QUERY_FROM.equals(key) && queryFrom != null) {
            return Optional.of(queryFrom);
        }
        if (PARAM_QUERY_TO.equals(key) && queryTo != null) {
            return Optional.of(queryTo);
        }
        if (parameters.containsKey(key)) {
            return Optional.ofNullable(parameters.get(key));
        }
        return Optional.empty();
    }

    public boolean hasParameter(String rawName) {
        final String key = rawName.startsWith("$") ? rawName.substring(1) : rawName;
        if (PARAM_QUERY_FROM.equals(key) && queryFrom != null) {
            return true;
        }
        if (PARAM_QUERY_TO.equals(key) && queryTo != null) {
            return true;
        }
        return parameters.containsKey(key);
    }

    public static final class Builder {
        private final Map<String, Object> parameters = new LinkedHashMap<>();
        private String queryFrom;
        private String queryTo;
        private String timestampColumn;

        private Builder() {}

        public Builder putParameter(String name, Object value) {
            Objects.requireNonNull(name, "name");
            final String key = name.startsWith("$") ? name.substring(1) : name;
            if (PARAM_QUERY_FROM.equals(key)) {
                this.queryFrom = value == null ? null : value.toString();
            } else if (PARAM_QUERY_TO.equals(key)) {
                this.queryTo = value == null ? null : value.toString();
            } else {
                this.parameters.put(key, value);
            }
            return this;
        }

        public Builder putAllParameters(Map<String, ?> params) {
            Objects.requireNonNull(params, "params");
            for (Map.Entry<String, ?> e : params.entrySet()) {
                putParameter(e.getKey(), e.getValue());
            }
            return this;
        }

        public Builder queryFrom(String isoDateTime) {
            this.queryFrom = isoDateTime;
            return this;
        }

        public Builder queryFrom(Instant instant) {
            this.queryFrom = instant == null ? null : instant.toString();
            return this;
        }

        public Builder queryTo(String isoDateTime) {
            this.queryTo = isoDateTime;
            return this;
        }

        public Builder queryTo(Instant instant) {
            this.queryTo = instant == null ? null : instant.toString();
            return this;
        }

        public Builder timestampColumn(String columnName) {
            this.timestampColumn = columnName;
            return this;
        }

        public LqlOptions build() {
            return new LqlOptions(parameters, queryFrom, queryTo, timestampColumn);
        }
    }
}
