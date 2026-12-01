//
// Copyright (c) 2016-2026 Deephaven Data Labs and Patent Pending
//
package io.deephaven.engine.lql;

import io.deephaven.configuration.Configuration;
import io.deephaven.engine.context.QueryScope;
import io.deephaven.engine.liveness.LivenessScopeStack;
import io.deephaven.engine.table.Table;
import io.deephaven.engine.updategraph.OperationInitializer;
import io.deephaven.engine.updategraph.UpdateGraph;
import io.deephaven.engine.util.AbstractScriptSession;
import io.deephaven.engine.util.ScriptSession;
import io.deephaven.engine.util.TableTools;
import io.deephaven.lql.LqlAdapter;
import io.deephaven.lql.LqlAst.*;
import io.deephaven.lql.LqlOptions;
import io.deephaven.lql.LqlParseException;
import io.deephaven.plugin.type.ObjectTypeLookup;
import io.deephaven.util.QueryConstants;
import io.deephaven.util.SafeCloseable;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.time.Instant;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Function;

/**
 * First-class OCI Logging Query Language (LQL) {@link ScriptSession} for the Deephaven Web IDE console and notebooks.
 *
 * <p>
 * Supports executing:
 * <ul>
 * <li>Bare LQL queries ({@code search "application" | where level = 'ERROR'}), binding the output table to
 * {@code result}</li>
 * <li>Named table assignments ({@code errors = search "application" | where level = 'ERROR'})</li>
 * <li>User parameter assignments ({@code $level = 'ERROR'}) and system parameters ({@code query.from = '...'},
 * {@code query.to = '...'})</li>
 * <li>Multi-statement scripts separated by newlines or semicolons</li>
 * </ul>
 */
public class LqlDeephavenSession extends AbstractScriptSession<LqlDeephavenSession.LqlSnapshot> {
    public static final String SCRIPT_TYPE = "Lql";
    public static final String DEFAULT_RESULT_VARIABLE = "result";
    public static final String SAMPLE_DATA_PROPERTY = "deephaven.lql.sampleData";

    private final Map<String, Object> bindings = Collections.synchronizedMap(new LinkedHashMap<>());
    private final Map<String, Object> parameters = Collections.synchronizedMap(new LinkedHashMap<>());

    public static LqlDeephavenSession of(
            final UpdateGraph updateGraph,
            final OperationInitializer operationInitializer,
            final ObjectTypeLookup objectTypeLookup,
            @Nullable final ScriptSession.Listener listener) {
        final boolean loadSampleData =
                Configuration.getInstance().getBooleanWithDefault(SAMPLE_DATA_PROPERTY, false);
        return of(updateGraph, operationInitializer, objectTypeLookup, listener, loadSampleData);
    }

    public static LqlDeephavenSession of(
            final UpdateGraph updateGraph,
            final OperationInitializer operationInitializer,
            final ObjectTypeLookup objectTypeLookup,
            @Nullable final ScriptSession.Listener listener,
            final boolean loadSampleData) {
        final LqlDeephavenSession session =
                new LqlDeephavenSession(updateGraph, operationInitializer, objectTypeLookup, listener);
        session.publishInitial();
        if (loadSampleData) {
            session.seedSampleStreams();
        }
        return session;
    }

    private LqlDeephavenSession(
            final UpdateGraph updateGraph,
            final OperationInitializer operationInitializer,
            final ObjectTypeLookup objectTypeLookup,
            @Nullable final ScriptSession.Listener listener) {
        super(updateGraph, operationInitializer, objectTypeLookup, listener);
    }

    private void seedSampleStreams() {
        try (final SafeCloseable ignored = LivenessScopeStack.open((ScriptSessionQueryScope) getQueryScope(), false)) {
            executionContext.apply(() -> {
                final Table app = TableTools.newTable(
                        TableTools.instantCol("datetime",
                                Instant.parse("2019-01-03T00:04:01Z"),
                                Instant.parse("2019-01-03T00:04:05Z"),
                                Instant.parse("2019-01-03T00:05:33Z"),
                                Instant.parse("2019-01-03T00:06:39Z"),
                                Instant.parse("2019-01-03T00:06:59Z"),
                                Instant.parse("2019-01-03T00:06:59Z")),
                        TableTools.stringCol("level", "ERROR", "INFO", "WARNING", "ERROR", "ERROR", "INFO"),
                        TableTools.stringCol("host", "host1", "host1", "host2", "host2", "host2", "host2"),
                        TableTools.stringCol("message",
                                "download failed...",
                                "host list updated...",
                                "reached 70% file size limit...",
                                "reached 90% file size limit...",
                                "reached 95% file size limit...",
                                "fs clean up started..."),
                        TableTools.longCol("impact",
                                2L,
                                QueryConstants.NULL_LONG,
                                1L,
                                4L,
                                5L,
                                QueryConstants.NULL_LONG));
                getQueryScope().putParam("application", app);
            });
        }
    }

    @Override
    protected void evaluate(String command, @Nullable String scriptName) {
        if (command == null || command.isBlank()) {
            return;
        }
        final LqlScript script = LqlAdapter.parseScript(command);
        for (LqlStatement stmt : script.statements()) {
            if (stmt instanceof ParamAssignStatement paramStmt) {
                final Object value = evalConstantExpr(paramStmt.value());
                parameters.put(paramStmt.name(), value);
            } else if (stmt instanceof TableAssignStatement assignStmt) {
                final Table result = Lql.evaluateQuery(assignStmt.query(), currentTables(), currentOptions());
                getQueryScope().putParam(assignStmt.targetName(), result);
            } else if (stmt instanceof QueryStatement queryStmt) {
                final Table result = Lql.evaluateQuery(queryStmt.query(), currentTables(), currentOptions());
                getQueryScope().putParam(DEFAULT_RESULT_VARIABLE, result);
            }
        }
    }

    private Map<String, Table> currentTables() {
        final Map<String, Table> tables = new LinkedHashMap<>();
        synchronized (bindings) {
            for (Map.Entry<String, Object> entry : bindings.entrySet()) {
                if (entry.getValue() instanceof Table table) {
                    tables.put(entry.getKey(), table);
                }
            }
        }
        return tables;
    }

    private LqlOptions currentOptions() {
        final LqlOptions.Builder builder = LqlOptions.builder();
        synchronized (parameters) {
            for (Map.Entry<String, Object> entry : parameters.entrySet()) {
                if ("query.timestampColumn".equals(entry.getKey())) {
                    builder.timestampColumn(entry.getValue() == null ? null : entry.getValue().toString());
                } else {
                    builder.putParameter(entry.getKey(), entry.getValue());
                }
            }
        }
        return builder.build();
    }

    private static Object evalConstantExpr(Expr expr) {
        if (expr instanceof StringLiteral sl) {
            return sl.value();
        }
        if (expr instanceof LongLiteral ll) {
            return ll.value();
        }
        if (expr instanceof DoubleLiteral dl) {
            return dl.value();
        }
        if (expr instanceof BooleanLiteral bl) {
            return bl.value();
        }
        if (expr instanceof NullLiteral) {
            return null;
        }
        if (expr instanceof IntervalLiteral il) {
            return il.raw();
        }
        throw new LqlParseException("Parameter assignment requires a literal value, got: " + expr);
    }

    public Map<String, Object> getParameters() {
        synchronized (parameters) {
            return Map.copyOf(parameters);
        }
    }

    @Override
    protected LqlSnapshot emptySnapshot() {
        return new LqlSnapshot(Collections.emptyMap());
    }

    @Override
    protected LqlSnapshot takeSnapshot() {
        synchronized (bindings) {
            return new LqlSnapshot(new LinkedHashMap<>(bindings));
        }
    }

    @Override
    protected Changes createDiff(LqlSnapshot from, LqlSnapshot to, RuntimeException e) {
        final Changes diff = new Changes();
        diff.error = e;
        for (final Map.Entry<String, Object> entry : to.scope.entrySet()) {
            final String name = entry.getKey();
            final Object existingValue = from.scope.get(name);
            final Object newValue = entry.getValue();
            applyVariableChangeToDiff(diff, name, existingValue, newValue);
        }
        for (final Map.Entry<String, Object> entry : from.scope.entrySet()) {
            final String name = entry.getKey();
            if (to.scope.containsKey(name)) {
                continue;
            }
            applyVariableChangeToDiff(diff, name, entry.getValue(), null);
        }
        return diff;
    }

    @Override
    protected <T> T getVariable(String name) throws QueryScope.MissingVariableException {
        synchronized (bindings) {
            if (!bindings.containsKey(name)) {
                throw new QueryScope.MissingVariableException(name);
            }
            // noinspection unchecked
            return (T) bindings.get(name);
        }
    }

    @Override
    protected Set<String> getVariableNames() {
        synchronized (bindings) {
            return new LinkedHashSet<>(bindings.keySet());
        }
    }

    @Override
    protected boolean hasVariable(String name) {
        return bindings.containsKey(name);
    }

    @Override
    protected Object setVariable(String name, @Nullable Object value) {
        final Object oldValue = bindings.put(name, value);
        observeScopeChanges();
        return oldValue;
    }

    @Override
    protected <T> Map<String, T> getAllValues(
            @Nullable Function<Object, T> valueMapper,
            @NotNull QueryScope.ParamFilter<T> filter) {
        final Map<String, T> result = new HashMap<>();
        synchronized (bindings) {
            for (final Map.Entry<String, Object> entry : bindings.entrySet()) {
                final String name = entry.getKey();
                Object value = entry.getValue();
                if (valueMapper != null) {
                    value = valueMapper.apply(value);
                }
                // noinspection unchecked
                if (filter.accept(name, (T) value)) {
                    // noinspection unchecked
                    result.put(name, (T) value);
                }
            }
        }
        return result;
    }

    @Override
    public String scriptType() {
        return SCRIPT_TYPE;
    }

    protected static class LqlSnapshot implements Snapshot {
        private final Map<String, Object> scope;

        LqlSnapshot(Map<String, Object> scope) {
            this.scope = Objects.requireNonNull(scope, "scope");
        }

        @Override
        public void close() {
            // no-op
        }
    }
}
