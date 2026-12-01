//
// Copyright (c) 2016-2026 Deephaven Data Labs and Patent Pending
//
package io.deephaven.lql;

import io.deephaven.qst.table.TableHeader;
import io.deephaven.qst.table.TableSpec;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * Default {@link Scope} implementation supporting both exact stream names and OCI-style hierarchical prefix matching
 * ({@code "compartment"} matches {@code "compartment/logGroup/logName"}, and {@code "compartment/logGroup"} matches
 * {@code "compartment/logGroup/logName"}).
 */
public final class ScopeStaticImpl implements Scope {
    private final Map<String, TableInformation> tables;

    private ScopeStaticImpl(Map<String, TableInformation> tables) {
        this.tables = Map.copyOf(tables);
    }

    public static Builder builder() {
        return new Builder();
    }

    @Override
    public List<TableInformation> resolve(String streamSpec) {
        Objects.requireNonNull(streamSpec, "streamSpec");
        final String normalized = stripTrailingSlash(streamSpec);

        // 1. Exact match takes precedence
        final TableInformation exact = tables.get(normalized);
        if (exact != null) {
            return List.of(exact);
        }

        // 2. Hierarchical prefix match (compartment or compartment/logGroup)
        final String prefix = normalized + "/";
        final List<TableInformation> matches = new ArrayList<>();
        for (Map.Entry<String, TableInformation> entry : tables.entrySet()) {
            if (entry.getKey().startsWith(prefix)) {
                matches.add(entry.getValue());
            }
        }
        matches.sort(Comparator.comparing(TableInformation::name));
        return List.copyOf(matches);
    }

    public Map<String, TableInformation> tables() {
        return tables;
    }

    private static String stripTrailingSlash(String s) {
        int end = s.length();
        while (end > 1 && s.charAt(end - 1) == '/') {
            end--;
        }
        return s.substring(0, end);
    }

    public static final class Builder {
        private final Map<String, TableInformation> tables = new LinkedHashMap<>();

        private Builder() {}

        public Builder addTable(TableInformation info) {
            Objects.requireNonNull(info, "info");
            tables.put(stripTrailingSlash(info.name()), info);
            return this;
        }

        public Builder addTable(String name, TableHeader header, TableSpec spec) {
            return addTable(TableInformation.of(name, header, spec));
        }

        public Builder addAllTables(Iterable<TableInformation> infos) {
            for (TableInformation info : infos) {
                addTable(info);
            }
            return this;
        }

        public ScopeStaticImpl build() {
            return new ScopeStaticImpl(tables);
        }
    }
}
