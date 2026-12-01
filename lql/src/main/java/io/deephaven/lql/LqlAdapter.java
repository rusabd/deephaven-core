//
// Copyright (c) 2016-2026 Deephaven Data Labs and Patent Pending
//
package io.deephaven.lql;

import io.deephaven.lql.LqlAst.LqlQuery;
import io.deephaven.lql.LqlAst.LqlScript;
import io.deephaven.qst.table.TableSpec;

import java.util.Objects;

/**
 * Main public entrypoint for parsing and compiling OCI Logging Query Language (LQL) queries into Deephaven QST
 * {@link TableSpec} graphs.
 */
public final class LqlAdapter {
    private LqlAdapter() {}

    /**
     * Parses a single LQL query string into its AST without resolving table schemas.
     *
     * @param query the LQL query string
     * @return the parsed AST
     */
    public static LqlQuery parseAst(String query) {
        return LqlParser.parse(query);
    }

    /**
     * Parses a multi-statement LQL console/notebook script (supporting parameter bindings, table assignments, and bare
     * queries).
     *
     * @param script the LQL script text
     * @return the parsed script AST
     */
    public static LqlScript parseScript(String script) {
        return LqlParser.parseScript(script);
    }

    /**
     * Compiles a pre-parsed {@link LqlQuery} AST into a {@link TableSpec}.
     *
     * @param query the parsed query AST
     * @param scope the scope resolving log stream names to Deephaven tables
     * @param options parameter bindings and query window configuration
     * @return the compiled QST {@link TableSpec}
     */
    public static TableSpec compileQuery(LqlQuery query, Scope scope, LqlOptions options) {
        Objects.requireNonNull(query, "query");
        Objects.requireNonNull(scope, "scope");
        Objects.requireNonNull(options, "options");
        return new LqlCompiler(scope, options).compile(query);
    }

    /**
     * Parses and compiles an LQL query into a {@link TableSpec} using default {@link LqlOptions#empty() options}.
     *
     * @param query the LQL query string
     * @param scope the scope resolving log stream names to Deephaven tables
     * @return the compiled QST {@link TableSpec}
     */
    public static TableSpec parseLql(String query, Scope scope) {
        return parseLql(query, scope, LqlOptions.empty());
    }

    /**
     * Parses and compiles an LQL query into a {@link TableSpec}.
     *
     * @param query the LQL query string
     * @param scope the scope resolving log stream names to Deephaven tables
     * @param options parameter bindings and query window configuration
     * @return the compiled QST {@link TableSpec}
     */
    public static TableSpec parseLql(String query, Scope scope, LqlOptions options) {
        Objects.requireNonNull(scope, "scope");
        Objects.requireNonNull(options, "options");
        final LqlQuery ast = LqlParser.parse(query);
        return new LqlCompiler(scope, options).compile(ast);
    }
}
