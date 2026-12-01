//
// Copyright (c) 2016-2026 Deephaven Data Labs and Patent Pending
//
package io.deephaven.engine.lql;

import io.deephaven.engine.table.ColumnSource;
import io.deephaven.engine.table.Table;
import io.deephaven.engine.testutil.junit4.EngineCleanup;
import io.deephaven.engine.util.TableTools;
import io.deephaven.lql.LqlOptions;
import io.deephaven.qst.table.TableSpec;
import io.deephaven.util.QueryConstants;
import org.junit.Rule;
import org.junit.Test;

import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

public class LqlEngineTest {

    @Rule
    public final EngineCleanup base = new EngineCleanup();

    /**
     * Builds the 6-row "application" dataset directly from the OCI Logging Query Language Specification examples.
     */
    private static Table applicationTable() {
        return TableTools.newTable(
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
    }

    private static Table jsonLogsTable() {
        return TableTools.newTable(
                TableTools.instantCol("datetime",
                        Instant.parse("2024-06-01T10:00:10Z"),
                        Instant.parse("2024-06-01T10:00:45Z"),
                        Instant.parse("2024-06-01T10:02:05Z")),
                TableTools.stringCol("type", "http", "http", "audit"),
                TableTools.stringCol("data",
                        "{\"statusCode\":200,\"isPar\":true,\"message\":\"ok\",\"a\":10,\"b\":5,\"request\":{\"URL\":\"/v1/items\"},\"$event\":\"e1\",\"first name\":\"Ada\",\"an example of escaped (\\\") double quotes\":\"yes\"}",
                        "{\"statusCode\":500,\"isPar\":false,\"message\":\"ERROR: timeout\",\"a\":20,\"b\":30,\"request\":{\"URL\":\"/v1/orders\"}}",
                        "{\"statusCode\":200,\"isPar\":true,\"message\":\"audit entry\"}"));
    }

    @Test
    public void whereExplicitAndOptionalAndBooleanOps() {
        Map<String, Table> scope = Map.of("application", applicationTable());

        Table t1 = Lql.evaluate("search \"application\" | where level = 'ERROR'", scope);
        assertThat(t1.size()).isEqualTo(3);
        assertThat(longValues(t1, "impact")).containsExactly(2L, 4L, 5L);

        // Optional 'where' keyword
        Table t2 = Lql.evaluate("search \"application\" | level = 'ERROR' and impact >= 4", scope);
        assertThat(t2.size()).isEqualTo(2);
        assertThat(longValues(t2, "impact")).containsExactly(4L, 5L);

        // 'not(...)' and 'or'
        Table t3 = Lql.evaluate("search \"application\" | where not (level = 'ERROR') or impact = 2", scope);
        assertThat(t3.size()).isEqualTo(4);
    }

    @Test
    public void topByColumnExpressionAndWildcard() {
        Map<String, Table> scope = Map.of("application", applicationTable());

        Table top3 = Lql.evaluate("search \"application\" | top 3 by impact", scope);
        assertThat(longValues(top3, "impact")).containsExactly(5L, 4L, 2L);

        Table topExpr = Lql.evaluate("search \"application\" | top 2 by (impact * 2 + 1)", scope);
        assertThat(longValues(topExpr, "impact")).containsExactly(5L, 4L);
        assertThat(topExpr.getDefinition().getColumnNames()).doesNotContain("__lql_top_0");

        Table topStar = Lql.evaluate("search \"application\" | top 2 by *", scope);
        assertThat(topStar.size()).isEqualTo(2);
    }

    @Test
    public void sortSingleAndMultiColumn() {
        Map<String, Table> scope = Map.of("application", applicationTable());

        Table sortedDesc = Lql.evaluate("search \"application\" | sort by impact desc", scope);
        assertThat(longValues(sortedDesc, "impact")).containsExactly(
                5L, 4L, 2L, 1L, QueryConstants.NULL_LONG, QueryConstants.NULL_LONG);

        Table multiSort = Lql.evaluate("search \"application\" | sort by host desc, impact desc", scope);
        assertThat(stringValues(multiSort, "host")).containsExactly(
                "host2", "host2", "host2", "host2", "host1", "host1");
        assertThat(longValues(multiSort, "impact")).containsExactly(
                5L, 4L, 1L, QueryConstants.NULL_LONG, 2L, QueryConstants.NULL_LONG);

        // Default order is ascending
        Table asc = Lql.evaluate("search \"application\" | where isnotnull(impact) | sort by impact", scope);
        assertThat(longValues(asc, "impact")).containsExactly(1L, 2L, 4L, 5L);
    }

    @Test
    public void dedupSingleAndMultipleColumns() {
        Map<String, Table> scope = Map.of("application", applicationTable());

        Table dedupHost = Lql.evaluate("search \"application\" | dedup host", scope);
        assertThat(dedupHost.size()).isEqualTo(2);
        assertThat(stringValues(dedupHost, "host")).containsExactly("host1", "host2");
        assertThat(stringValues(dedupHost, "level")).containsExactly("ERROR", "WARNING");
        assertThat(longValues(dedupHost, "impact")).containsExactly(2L, 1L);
        assertThat(dedupHost.getDefinition().getColumnNames())
                .containsExactly("datetime", "level", "host", "message", "impact");

        Table dedupPair = Lql.evaluate("search \"application\" | dedup host, impact", scope);
        assertThat(dedupPair.size()).isEqualTo(6);
    }

    @Test
    public void selectAndExtendAndMixedCaseAliases() {
        Map<String, Table> scope = Map.of("application", applicationTable());

        Table selected = Lql.evaluate(
                "search \"application\" | select level, host, impact + 10 as impact, datetime as Timestamp",
                scope);
        assertThat(selected.getDefinition().getColumnNames())
                .containsExactly("level", "host", "impact", "Timestamp");
        // NULL_LONG + 10 must remain NULL_LONG per OCI spec
        assertThat(longValues(selected, "impact")).containsExactly(
                12L, QueryConstants.NULL_LONG, 11L, 14L, 15L, QueryConstants.NULL_LONG);

        Table extended = Lql.evaluate(
                "search \"application\" | extend concat(host, '.us.oracle.com') as fqn",
                scope);
        assertThat(extended.getDefinition().getColumnNames())
                .containsExactly("datetime", "level", "host", "message", "impact", "fqn");
        assertThat(stringValues(extended, "fqn")).containsExactly(
                "host1.us.oracle.com", "host1.us.oracle.com",
                "host2.us.oracle.com", "host2.us.oracle.com",
                "host2.us.oracle.com", "host2.us.oracle.com");

        Table withWildcard = Lql.evaluate(
                "search \"application\" | select *, upper(host) as HostUpper | where HostUpper = 'HOST1'",
                scope);
        assertThat(withWildcard.size()).isEqualTo(2);
    }

    @Test
    public void countAndSummarizeAggregations() {
        Map<String, Table> scope = Map.of("application", applicationTable());

        Table countTable = Lql.evaluate("search \"application\" | count", scope);
        assertThat(countTable.size()).isEqualTo(1);
        assertThat(longValues(countTable, "count")).containsExactly(6L);

        // Exact example from OCI spec: count(impact) skips nulls, grouped by level and 1-minute bucket
        Table summarized = Lql.evaluate("""
                search "application"
                  | summarize count(impact) as impact, count() as total by level, rounddown(datetime, '1m') as timestamp
                  | sort by timestamp asc, level asc
                """, scope);
        assertThat(summarized.getDefinition().getColumnNames())
                .containsExactly("level", "timestamp", "impact", "total");
        assertThat(stringValues(summarized, "level")).containsExactly("ERROR", "INFO", "WARNING", "ERROR", "INFO");
        assertThat(longValues(summarized, "impact")).containsExactly(1L, 0L, 1L, 2L, 0L);
        assertThat(longValues(summarized, "total")).containsExactly(1L, 1L, 1L, 2L, 1L);

        // Whole-stream summarize (no 'by') testing sum, avg, min, max, first, last, count
        Table whole = Lql.evaluate("""
                search "application"
                  | summarize sum(impact) as s, avg(impact) as a, min(impact) as mn, max(impact) as mx,
                              first(host) as f, last(host) as l, count(impact) as nonNull, count() as allRows
                """, scope);
        assertThat(whole.size()).isEqualTo(1);
        assertThat(longValues(whole, "s")).containsExactly(12L);
        assertThat(doubleValues(whole, "a")).containsExactly(3.0);
        assertThat(longValues(whole, "mn")).containsExactly(1L);
        assertThat(longValues(whole, "mx")).containsExactly(5L);
        assertThat(stringValues(whole, "f")).containsExactly("host1");
        assertThat(stringValues(whole, "l")).containsExactly("host2");
        assertThat(longValues(whole, "nonNull")).containsExactly(4L);
        assertThat(longValues(whole, "allRows")).containsExactly(6L);
    }

    @Test
    public void nestedJsonFieldsAndQuotedSpecialCharacters() {
        Map<String, Table> scope = Map.of("json_logs", jsonLogsTable());

        Table filtered = Lql.evaluate("search \"json_logs\" | data.statusCode = 200 and data.isPar", scope);
        assertThat(filtered.size()).isEqualTo(2);
        assertThat(stringValues(filtered, "type")).containsExactly("http", "audit");

        Table projected = Lql.evaluate("""
                search "json_logs"
                  | where data.request.URL = '/v1/items'
                  | select data.message as msg,
                           data."$event" as evt,
                           data."first name" as firstName,
                           data."an example of escaped ("") double quotes" as escaped,
                           data.a + data.b as total
                """, scope);
        assertThat(projected.size()).isEqualTo(1);
        assertThat(objectValues(projected, "msg")).containsExactly("ok");
        assertThat(objectValues(projected, "evt")).containsExactly("e1");
        assertThat(objectValues(projected, "firstName")).containsExactly("Ada");
        assertThat(objectValues(projected, "escaped")).containsExactly("yes");
        assertThat(doubleValues(projected, "total")).containsExactly(15.0);
    }

    @Test
    public void logContentWildcardsAndScalarFunctions() {
        Map<String, Table> scope = Map.of("application", applicationTable());

        // Synthetic logContent (no explicit logContent column in applicationTable)
        Table exactLog = Lql.evaluate("search \"application\" | where logContent = 'ERROR'", scope);
        assertThat(exactLog.size()).isEqualTo(3);

        Table wildcardLog = Lql.evaluate("search \"application\" | where logContent = '*file size*'", scope);
        assertThat(wildcardLog.size()).isEqualTo(3);

        // Explicit logContent column
        Table withLogContent = TableTools.newTable(
                TableTools.stringCol("logContent", "INFO started", "ERROR boom", "WARN slow"));
        Table explicitLog = Lql.evaluate(
                "search \"raw\" | where logContent = '*ERROR*'",
                Map.of("raw", withLogContent));
        assertThat(explicitLog.size()).isEqualTo(1);
        assertThat(stringValues(explicitLog, "logContent")).containsExactly("ERROR boom");

        // Double-quoted wildcard literal per OCI Literals spec ("acc-*")
        Table wildcardHost = Lql.evaluate("search \"application\" | where host = \"host2*\"", scope);
        assertThat(wildcardHost.size()).isEqualTo(4);

        // Scalar functions: contains_ci, contains_cs, upper, lower, substr, time_format, isnull, isnotnull
        Table fnResult = Lql.evaluate("""
                search "application"
                  | where contains_ci(message, 'DOWNLOAD') and contains_cs(level, 'ERROR', true) and isnotnull(impact)
                  | select upper(host) as u, lower(level) as l, substr(message, 0, 8) as sub,
                           time_format(datetime, 'yyyy-MM-dd HH:mm') as fmt, isnull(impact) as nullImpact
                """, scope);
        assertThat(fnResult.size()).isEqualTo(1);
        assertThat(stringValues(fnResult, "u")).containsExactly("HOST1");
        assertThat(stringValues(fnResult, "l")).containsExactly("error");
        assertThat(stringValues(fnResult, "sub")).containsExactly("download");
        assertThat(stringValues(fnResult, "fmt")).containsExactly("2019-01-03 00:04");
        assertThat(booleanValues(fnResult, "nullImpact")).containsExactly(false);
    }

    @Test
    public void parametersAndSystemTimeWindow() {
        Map<String, Table> scope = Map.of("application", applicationTable());

        // User parameter + explicit query.from / query.to in where
        LqlOptions explicitOpts = LqlOptions.builder()
                .putParameter("$level", "ERROR")
                .putParameter("minImpact", 3L)
                .queryFrom("2019-01-03T00:05:00")
                .queryTo("2019-01-03T00:07:00Z")
                .build();

        Table t1 = Lql.evaluate(
                "search \"application\" | where level = $level and impact >= $minImpact and datetime >= query.from and datetime <= query.to",
                scope,
                explicitOpts);
        assertThat(longValues(t1, "impact")).containsExactly(4L, 5L);

        // Automatic time window via timestampColumn
        LqlOptions autoWindowOpts = LqlOptions.builder()
                .queryFrom("2019-01-03T00:05:00")
                .queryTo("2019-01-03T00:06:40")
                .timestampColumn("datetime")
                .build();

        Table t2 = Lql.evaluate("search \"application\" | sort by datetime asc", scope, autoWindowOpts);
        assertThat(t2.size()).isEqualTo(2);
        assertThat(longValues(t2, "impact")).containsExactly(1L, 4L);
    }

    @Test
    public void hierarchicalMultiStreamSearchAndMerge() {
        Table log1 = TableTools.newTable(
                TableTools.stringCol("level", "ERROR", "INFO"),
                TableTools.stringCol("host", "h1", "h1"),
                TableTools.longCol("impact", 10L, 1L));
        Table log2 = TableTools.newTable(
                TableTools.stringCol("level", "ERROR"),
                TableTools.stringCol("host", "h2"),
                TableTools.stringCol("region", "us-phoenix-1"));

        Map<String, Table> scope = new LinkedHashMap<>();
        scope.put("comp1/grp1/log1", log1);
        scope.put("comp1/grp1/log2", log2);

        // Prefix search on "comp1/grp1" merges heterogeneous schemas (padding missing columns with nulls)
        Table merged = Lql.evaluate(
                "search \"comp1/grp1\" | where level = 'ERROR' | sort by host asc",
                scope);
        assertThat(merged.size()).isEqualTo(2);
        assertThat(stringValues(merged, "host")).containsExactly("h1", "h2");
        assertThat(longValues(merged, "impact")).containsExactly(10L, QueryConstants.NULL_LONG);
        assertThat(stringValues(merged, "region")).containsExactly(null, "us-phoenix-1");

        // Dry run produces valid TableSpec without executing
        TableSpec spec = Lql.dryRun("search \"comp1/grp1\" | count", scope, LqlOptions.empty());
        assertThat(spec).isNotNull();
    }

    // ======================== Column Extraction Helpers ========================

    private static List<String> stringValues(Table table, String col) {
        ColumnSource<?> src = table.getColumnSource(col);
        List<String> out = new ArrayList<>();
        var it = table.getRowSet().iterator();
        while (it.hasNext()) {
            Object v = src.get(it.nextLong());
            out.add(v == null ? null : v.toString());
        }
        return out;
    }

    private static List<Object> objectValues(Table table, String col) {
        ColumnSource<?> src = table.getColumnSource(col);
        List<Object> out = new ArrayList<>();
        var it = table.getRowSet().iterator();
        while (it.hasNext()) {
            out.add(src.get(it.nextLong()));
        }
        return out;
    }

    private static List<Long> longValues(Table table, String col) {
        ColumnSource<?> src = table.getColumnSource(col);
        List<Long> out = new ArrayList<>();
        var it = table.getRowSet().iterator();
        while (it.hasNext()) {
            out.add(src.getLong(it.nextLong()));
        }
        return out;
    }

    private static List<Double> doubleValues(Table table, String col) {
        ColumnSource<?> src = table.getColumnSource(col);
        List<Double> out = new ArrayList<>();
        var it = table.getRowSet().iterator();
        while (it.hasNext()) {
            out.add(src.getDouble(it.nextLong()));
        }
        return out;
    }

    private static List<Boolean> booleanValues(Table table, String col) {
        ColumnSource<?> src = table.getColumnSource(col);
        List<Boolean> out = new ArrayList<>();
        var it = table.getRowSet().iterator();
        while (it.hasNext()) {
            out.add((Boolean) src.get(it.nextLong()));
        }
        return out;
    }
}
