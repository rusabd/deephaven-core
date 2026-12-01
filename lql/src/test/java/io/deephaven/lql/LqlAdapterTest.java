//
// Copyright (c) 2016-2026 Deephaven Data Labs and Patent Pending
//
package io.deephaven.lql;

import io.deephaven.qst.column.header.ColumnHeader;
import io.deephaven.qst.table.AggregateAllTable;
import io.deephaven.qst.table.AggregateTable;
import io.deephaven.qst.table.Graphviz;
import io.deephaven.qst.table.HeadTable;
import io.deephaven.qst.table.MergeTable;
import io.deephaven.qst.table.SortTable;
import io.deephaven.qst.table.TableHeader;
import io.deephaven.qst.table.TableSpec;
import io.deephaven.qst.table.TicketTable;
import io.deephaven.qst.table.UpdateViewTable;
import io.deephaven.qst.table.ViewTable;
import io.deephaven.qst.table.WhereTable;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class LqlAdapterTest {

    private static final TableHeader APP_HEADER = TableHeader.of(
            ColumnHeader.ofInstant("datetime"),
            ColumnHeader.ofString("level"),
            ColumnHeader.ofString("host"),
            ColumnHeader.ofString("message"),
            ColumnHeader.ofLong("impact"));

    private static final TableHeader EXTRA_HEADER = TableHeader.of(
            ColumnHeader.ofInstant("datetime"),
            ColumnHeader.ofString("level"),
            ColumnHeader.ofString("host"),
            ColumnHeader.ofString("region"));

    private static ScopeStaticImpl defaultScope() {
        return ScopeStaticImpl.builder()
                .addTable("application", APP_HEADER, ticket("application"))
                .addTable("comp1/grp1/log1", APP_HEADER, ticket("comp1/grp1/log1"))
                .addTable("comp1/grp1/log2", APP_HEADER, ticket("comp1/grp1/log2"))
                .addTable("comp1/grp2/log3", EXTRA_HEADER, ticket("comp1/grp2/log3"))
                .build();
    }

    private static TicketTable ticket(String name) {
        return TicketTable.of(("lqlref/" + name).getBytes(StandardCharsets.UTF_8));
    }

    @Test
    void resolvesExactAndHierarchicalStreams() {
        Scope scope = defaultScope();

        TableSpec exact = LqlAdapter.parseLql("search \"application\"", scope);
        assertThat(exact).isEqualTo(ticket("application"));

        TableSpec group = LqlAdapter.parseLql("search \"comp1/grp1\"", scope);
        assertThat(group).isInstanceOf(MergeTable.class);
        assertThat(((MergeTable) group).tables()).containsExactly(
                ticket("comp1/grp1/log1"),
                ticket("comp1/grp1/log2"));

        // Compartment search spans heterogeneous schemas -> aligns and merges all 3
        TableSpec compartment = LqlAdapter.parseLql("search \"comp1\"", scope);
        assertThat(compartment).isInstanceOf(MergeTable.class);
        assertThat(((MergeTable) compartment).tables()).hasSize(3);
    }

    @Test
    void compilesTabularAndAggregateOperatorsToExpectedQstNodes() {
        Scope scope = defaultScope();

        TableSpec whereSpec = LqlAdapter.parseLql("search \"application\" | where level = 'ERROR'", scope);
        assertThat(whereSpec).isInstanceOf(WhereTable.class);

        TableSpec topSpec = LqlAdapter.parseLql("search \"application\" | top 3 by impact", scope);
        assertThat(topSpec).isInstanceOf(HeadTable.class);
        assertThat(((HeadTable) topSpec).parent()).isInstanceOf(SortTable.class);

        TableSpec sortSpec = LqlAdapter.parseLql("search \"application\" | sort by host desc, impact asc", scope);
        assertThat(sortSpec).isInstanceOf(SortTable.class);

        TableSpec dedupSpec = LqlAdapter.parseLql("search \"application\" | dedup host", scope);
        assertThat(dedupSpec).isInstanceOf(ViewTable.class);
        assertThat(((ViewTable) dedupSpec).parent()).isInstanceOf(AggregateAllTable.class);

        TableSpec selectSpec = LqlAdapter.parseLql(
                "search \"application\" | select level, impact + 10 as impact", scope);
        assertThat(selectSpec).isInstanceOf(ViewTable.class);

        TableSpec extendSpec = LqlAdapter.parseLql(
                "search \"application\" | extend concat(host, '.local') as fqn", scope);
        assertThat(extendSpec).isInstanceOf(UpdateViewTable.class);

        TableSpec countSpec = LqlAdapter.parseLql("search \"application\" | count", scope);
        assertThat(countSpec).isInstanceOf(AggregateTable.class);

        TableSpec sumSpec = LqlAdapter.parseLql(
                "search \"application\" | summarize count(impact) as impact by level, rounddown(datetime, '1m') as timestamp",
                scope);
        assertThat(Graphviz.toDot(sumSpec)).contains("aggBy");
    }

    @Test
    void rejectsUnknownStreamsFieldsParametersAndFunctions() {
        Scope scope = defaultScope();

        assertThatThrownBy(() -> LqlAdapter.parseLql("search \"does-not-exist\"", scope))
                .isInstanceOf(LqlParseException.class)
                .hasMessageContaining("No log stream found");

        assertThatThrownBy(() -> LqlAdapter.parseLql("search \"application\" | where missing = 1", scope))
                .isInstanceOf(LqlParseException.class)
                .hasMessageContaining("Unknown field 'missing'");

        assertThatThrownBy(() -> LqlAdapter.parseLql("search \"application\" | where level = $unset", scope))
                .isInstanceOf(LqlParseException.class)
                .hasMessageContaining("Unbound parameter 'unset'");

        assertThatThrownBy(() -> LqlAdapter.parseLql("search \"application\" | select bogus_fn(level)", scope))
                .isInstanceOf(UnsupportedLqlOperationException.class)
                .hasMessageContaining("bogus_fn");

        assertThatThrownBy(() -> LqlAdapter.parseLql("search \"application\" | summarize median(impact)", scope))
                .isInstanceOf(UnsupportedLqlOperationException.class)
                .hasMessageContaining("median");

        assertThatThrownBy(() -> LqlAdapter.parseLql(
                "search \"application\" | select rounddown(datetime, '99w')", scope))
                .isInstanceOf(LqlParseException.class)
                .hasMessageContaining("Invalid interval");
    }
}
