//
// Copyright (c) 2016-2026 Deephaven Data Labs and Patent Pending
//
package io.deephaven.engine.lql;

import io.deephaven.base.log.LogOutput;
import io.deephaven.base.log.LogOutput.ObjFormatter;
import io.deephaven.engine.context.ExecutionContext;
import io.deephaven.engine.context.QueryScope;
import io.deephaven.engine.table.ColumnDefinition;
import io.deephaven.engine.table.Table;
import io.deephaven.engine.table.TableDefinition;
import io.deephaven.engine.table.impl.TableCreatorImpl;
import io.deephaven.internal.log.LoggerFactory;
import io.deephaven.io.logger.Logger;
import io.deephaven.lql.LqlAdapter;
import io.deephaven.lql.LqlAst.LqlQuery;
import io.deephaven.lql.LqlOptions;
import io.deephaven.lql.Scope;
import io.deephaven.lql.ScopeStaticImpl;
import io.deephaven.lql.TableInformation;
import io.deephaven.qst.column.header.ColumnHeader;
import io.deephaven.qst.table.Graphviz;
import io.deephaven.qst.table.TableHeader;
import io.deephaven.qst.table.TableHeader.Builder;
import io.deephaven.qst.table.TableSpec;
import io.deephaven.qst.table.TicketTable;
import io.deephaven.qst.type.Type;
import io.deephaven.util.annotations.InternalUseOnly;
import io.deephaven.util.annotations.ScriptApi;

import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Map;
import java.util.Map.Entry;
import java.util.Objects;
import java.util.function.Function;

/**
 * OCI Logging Query Language (LQL) execution entrypoint over the Deephaven table engine.
 */
public final class Lql {
    private static final Logger log = LoggerFactory.getLogger(Lql.class);

    private Lql() {}

    @ScriptApi
    public static Table evaluate(String lql) {
        return evaluate(lql, currentScriptSessionNamedTables(), LqlOptions.empty());
    }

    @ScriptApi
    public static Table evaluate(String lql, LqlOptions options) {
        return evaluate(lql, currentScriptSessionNamedTables(), options);
    }

    @ScriptApi
    public static Table evaluate(String lql, Map<String, Table> scope) {
        return evaluate(lql, scope, LqlOptions.empty());
    }

    @ScriptApi
    public static Table evaluate(String lql, Map<String, Table> scope, LqlOptions options) {
        Objects.requireNonNull(scope, "scope");
        Objects.requireNonNull(options, "options");
        final Map<TicketTable, Table> map = new HashMap<>(scope.size());
        final TableSpec tableSpec = parseLql(lql, scope, options, Lql::lqlref, map);
        log.debug().append("Executing LQL. Graphviz representation:").nl()
                .append(ToGraphvizDot.INSTANCE, tableSpec).endl();
        return tableSpec.logic().create(new TableCreatorTicketInterceptor(TableCreatorImpl.INSTANCE, map));
    }

    @InternalUseOnly
    public static Table evaluateQuery(LqlQuery query, Map<String, Table> scope, LqlOptions options) {
        Objects.requireNonNull(query, "query");
        Objects.requireNonNull(scope, "scope");
        Objects.requireNonNull(options, "options");
        final Map<TicketTable, Table> map = new HashMap<>(scope.size());
        final TableSpec tableSpec = LqlAdapter.compileQuery(query, adaptScope(scope, map, Lql::lqlref), options);
        log.debug().append("Executing LQL AST. Graphviz representation:").nl()
                .append(ToGraphvizDot.INSTANCE, tableSpec).endl();
        return tableSpec.logic().create(new TableCreatorTicketInterceptor(TableCreatorImpl.INSTANCE, map));
    }

    @ScriptApi
    public static TableSpec dryRun(String lql) {
        return dryRun(lql, currentScriptSessionNamedTables(), LqlOptions.empty());
    }

    @ScriptApi
    public static TableSpec dryRun(String lql, LqlOptions options) {
        return dryRun(lql, currentScriptSessionNamedTables(), options);
    }

    @ScriptApi
    public static TableSpec dryRun(String lql, Map<String, Table> scope, LqlOptions options) {
        Objects.requireNonNull(scope, "scope");
        Objects.requireNonNull(options, "options");
        final TableSpec tableSpec = parseLql(lql, scope, options, Lql::lqlref, null);
        log.info().append("Dry run LQL. Graphviz representation:").nl()
                .append(ToGraphvizDot.INSTANCE, tableSpec).endl();
        return tableSpec;
    }

    @InternalUseOnly
    public static TableSpec parseLql(
            String lql,
            Map<String, Table> scope,
            LqlOptions options,
            Function<String, TicketTable> ticketFunction,
            Map<TicketTable, Table> out) {
        return LqlAdapter.parseLql(lql, adaptScope(scope, out, ticketFunction), options);
    }

    private static TicketTable lqlref(String streamName) {
        return TicketTable.of(("lqlref/" + streamName).getBytes(StandardCharsets.UTF_8));
    }

    private static Scope adaptScope(
            Map<String, Table> scope,
            Map<TicketTable, Table> out,
            Function<String, TicketTable> ticketFunction) {
        final ScopeStaticImpl.Builder builder = ScopeStaticImpl.builder();
        for (Entry<String, Table> e : scope.entrySet()) {
            final String streamName = e.getKey();
            final Table table = e.getValue();
            final TicketTable spec = ticketFunction.apply(streamName);
            final TableHeader header = adapt(table.getDefinition());
            builder.addTable(TableInformation.of(streamName, header, spec));
            if (out != null) {
                out.put(spec, table);
            }
        }
        return builder.build();
    }

    private static Map<String, Table> currentScriptSessionNamedTables() {
        final QueryScope queryScope = ExecutionContext.getContext().getQueryScope();
        // noinspection unchecked,rawtypes
        return (Map<String, Table>) (Map) queryScope.toMap(queryScope::unwrapObject, (n, t) -> t instanceof Table);
    }

    private static TableHeader adapt(TableDefinition tableDef) {
        final Builder builder = TableHeader.builder();
        for (ColumnDefinition<?> cd : tableDef.getColumns()) {
            builder.addHeaders(adapt(cd));
        }
        return builder.build();
    }

    private static ColumnHeader<?> adapt(ColumnDefinition<?> columnDef) {
        return ColumnHeader.of(columnDef.getName(), Type.find(columnDef.getDataType(), columnDef.getComponentType()));
    }

    private enum ToGraphvizDot implements ObjFormatter<TableSpec> {
        INSTANCE;

        @Override
        public void format(LogOutput logOutput, TableSpec tableSpec) {
            logOutput.append(Graphviz.toDot(tableSpec));
        }
    }
}
