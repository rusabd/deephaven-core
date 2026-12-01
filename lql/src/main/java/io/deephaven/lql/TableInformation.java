//
// Copyright (c) 2016-2026 Deephaven Data Labs and Patent Pending
//
package io.deephaven.lql;

import io.deephaven.qst.table.TableHeader;
import io.deephaven.qst.table.TableSpec;

import java.util.Objects;

/**
 * Metadata and QST reference for a table exposed as a log stream in an LQL {@link Scope}.
 */
public final class TableInformation {
    private final String name;
    private final TableHeader header;
    private final TableSpec spec;

    private TableInformation(String name, TableHeader header, TableSpec spec) {
        this.name = Objects.requireNonNull(name, "name");
        this.header = Objects.requireNonNull(header, "header");
        this.spec = Objects.requireNonNull(spec, "spec");
    }

    public static TableInformation of(String name, TableHeader header, TableSpec spec) {
        return new TableInformation(name, header, spec);
    }

    public String name() {
        return name;
    }

    public TableHeader header() {
        return header;
    }

    public TableSpec spec() {
        return spec;
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) {
            return true;
        }
        if (!(o instanceof TableInformation that)) {
            return false;
        }
        return name.equals(that.name) && header.equals(that.header) && spec.equals(that.spec);
    }

    @Override
    public int hashCode() {
        return Objects.hash(name, header, spec);
    }

    @Override
    public String toString() {
        return "TableInformation{name='" + name + "', header=" + header + ", spec=" + spec + "}";
    }
}
