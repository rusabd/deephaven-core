//
// Copyright (c) 2016-2026 Deephaven Data Labs and Patent Pending
//
package io.deephaven.lql;

import java.util.List;

/**
 * Pluggable resolver mapping OCI Logging stream specifications (e.g. {@code "compartment/logGroup/logName"},
 * {@code "compartment/logGroup"}, {@code "compartment"}, or a simple table name) to one or more Deephaven tables.
 */
@FunctionalInterface
public interface Scope {
    /**
     * Resolves a single log stream specification to matching table(s).
     *
     * @param streamSpec the stream specifier string from a {@code search "..."} clause
     * @return matching tables in deterministic order (empty if no stream matches)
     */
    List<TableInformation> resolve(String streamSpec);
}
