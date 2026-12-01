//
// Copyright (c) 2016-2026 Deephaven Data Labs and Patent Pending
//
package io.deephaven.engine.lql;

import io.deephaven.engine.context.ExecutionContext;
import io.deephaven.engine.table.Table;
import io.deephaven.engine.testutil.junit4.EngineCleanup;
import io.deephaven.engine.util.ScriptSession;
import io.deephaven.plugin.type.ObjectTypeLookup;
import org.junit.Rule;
import org.junit.Test;

import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;

public class LqlDeephavenSessionTest {

    @Rule
    public final EngineCleanup base = new EngineCleanup();

    private LqlDeephavenSession newSession(boolean sampleData) {
        ExecutionContext ctx = ExecutionContext.getContext();
        ObjectTypeLookup emptyLookup = obj -> Optional.empty();
        return LqlDeephavenSession.of(
                ctx.getUpdateGraph(),
                ctx.getOperationInitializer(),
                emptyLookup,
                null,
                sampleData);
    }

    @Test
    public void evaluatesBareQueriesAssignmentsAndParameters() {
        LqlDeephavenSession session = newSession(true);
        try {
            assertThat(session.scriptType()).isEqualTo("Lql");
            assertThat(session.getQueryScope().hasParamName("application")).isTrue();

            // Bare query binds to 'result'
            ScriptSession.Changes c1 = session.evaluateScript("search \"application\" | where level = 'ERROR'");
            assertThat(c1.error).isNull();
            assertThat(c1.created).containsEntry("result", "Table");
            Table result = session.getQueryScope().readParamValue("result");
            assertThat(result.size()).isEqualTo(3);

            // Re-running a bare query updates 'result'
            ScriptSession.Changes c2 = session.evaluateScript("search \"application\" | count");
            assertThat(c2.error).isNull();
            assertThat(c2.updated).containsEntry("result", "Table");
            Table countTable = session.getQueryScope().readParamValue("result");
            assertThat(countTable.size()).isEqualTo(1);
            assertThat(countTable.getColumnSource("count").getLong(countTable.getRowSet().firstRowKey()))
                    .isEqualTo(6L);

            // Multi-statement script with parameter binding, named assignment, and chained search
            ScriptSession.Changes c3 = session.evaluateScript("""
                    $lvl = 'ERROR'
                    query.from = '2019-01-03T00:05:00Z'
                    errors = search "application" | where level = $lvl and datetime >= query.from
                    by_host = search "errors" | summarize count(impact) as cnt by host
                    """);
            assertThat(c3.error).isNull();
            assertThat(c3.created).containsEntry("errors", "Table").containsEntry("by_host", "Table");

            Table errors = session.getQueryScope().readParamValue("errors");
            assertThat(errors.size()).isEqualTo(2);

            Table byHost = session.getQueryScope().readParamValue("by_host");
            assertThat(byHost.size()).isEqualTo(1);

            // Parameters persist across console commands
            ScriptSession.Changes c4 = session.evaluateScript(
                    "persisted = search \"application\" | where level = $lvl");
            assertThat(c4.error).isNull();
            Table persisted = session.getQueryScope().readParamValue("persisted");
            assertThat(persisted.size()).isEqualTo(3);
        } finally {
            session.cleanup();
        }
    }

    @Test
    public void reportsSyntaxErrorsInChanges() {
        LqlDeephavenSession session = newSession(true);
        try {
            ScriptSession.Changes changes = session.evaluateScript("search \"nonexistent\" | count");
            assertThat(changes.error).isNotNull();
            assertThat(changes.error.getMessage()).contains("No log stream found");
        } finally {
            session.cleanup();
        }
    }
}
