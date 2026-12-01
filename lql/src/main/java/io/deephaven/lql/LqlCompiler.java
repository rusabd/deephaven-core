//
// Copyright (c) 2016-2026 Deephaven Data Labs and Patent Pending
//
package io.deephaven.lql;

import io.deephaven.api.ColumnName;
import io.deephaven.api.Pair;
import io.deephaven.api.RawString;
import io.deephaven.api.Selectable;
import io.deephaven.api.SortColumn;
import io.deephaven.api.agg.Aggregation;
import io.deephaven.api.agg.Count;
import io.deephaven.api.agg.CountWhere;
import io.deephaven.api.agg.spec.AggSpec;
import io.deephaven.api.expression.Expression;
import io.deephaven.api.expression.Function;
import io.deephaven.api.filter.Filter;
import io.deephaven.api.filter.FilterComparison;
import io.deephaven.api.filter.FilterPattern;
import io.deephaven.api.literal.Literal;
import io.deephaven.api.util.NameValidator;
import io.deephaven.lql.LqlAst.*;
import io.deephaven.qst.column.header.ColumnHeader;
import io.deephaven.qst.table.AggregateAllTable;
import io.deephaven.qst.table.AggregateTable;
import io.deephaven.qst.table.DropColumnsTable;
import io.deephaven.qst.table.MergeTable;
import io.deephaven.qst.table.SelectDistinctTable;
import io.deephaven.qst.table.SortTable;
import io.deephaven.qst.table.TableHeader;
import io.deephaven.qst.table.TableSpec;
import io.deephaven.qst.table.UpdateViewTable;
import io.deephaven.qst.table.ViewTable;
import io.deephaven.qst.table.WhereTable;
import io.deephaven.qst.type.Type;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Compiles a parsed {@link LqlQuery} AST into a Deephaven QST {@link TableSpec}.
 */
final class LqlCompiler {
    private static final String FN_PREFIX = LqlFunctions.class.getName() + ".";
    private static final Type<Object> DYNAMIC_TYPE = Type.find(Object.class);
    private static final Type<String> STRING_TYPE = Type.stringType();
    private static final Type<Instant> INSTANT_TYPE = Type.instantType();
    private static final Type<Boolean> BOOLEAN_TYPE = Type.booleanType();
    private static final Type<Long> LONG_TYPE = Type.longType();
    private static final Type<Double> DOUBLE_TYPE = Type.doubleType();

    private final Scope scope;
    private final LqlOptions options;
    private int tempCounter = 0;

    LqlCompiler(Scope scope, LqlOptions options) {
        this.scope = Objects.requireNonNull(scope, "scope");
        this.options = Objects.requireNonNull(options, "options");
    }

    TableSpec compile(LqlQuery query) {
        StreamState state = compileSearch(query.search());
        state = applyOptionalTimeWindow(state);
        for (PipeOp op : query.operations()) {
            state = compilePipeOp(state, op);
        }
        return state.tableSpec();
    }

    // ======================== Search & Multi-Stream Merge ========================

    private StreamState compileSearch(SearchOp search) {
        final Map<TableSpec, TableInformation> resolved = new LinkedHashMap<>();
        for (String streamSpec : search.streams()) {
            final List<TableInformation> matches = scope.resolve(streamSpec);
            if (matches == null || matches.isEmpty()) {
                throw new LqlParseException("No log stream found matching '" + streamSpec + "'");
            }
            for (TableInformation info : matches) {
                resolved.putIfAbsent(info.spec(), info);
            }
        }

        final List<TableInformation> tables = new ArrayList<>(resolved.values());
        if (tables.size() == 1) {
            return StreamState.fromHeader(tables.get(0).spec(), tables.get(0).header());
        }

        // Multiple tables: align schemas if needed before MergeTable
        final boolean identicalSchemas = allSchemasIdentical(tables);
        if (identicalSchemas) {
            final MergeTable.Builder merge = MergeTable.builder();
            for (TableInformation info : tables) {
                merge.addTables(info.spec());
            }
            return StreamState.fromHeader(merge.build(), tables.get(0).header());
        }

        final LinkedHashMap<String, Type<?>> unifiedColumns = new LinkedHashMap<>();
        for (TableInformation info : tables) {
            for (ColumnHeader<?> ch : info.header()) {
                final Type<?> existing = unifiedColumns.get(ch.name());
                if (existing == null) {
                    unifiedColumns.put(ch.name(), ch.componentType());
                } else if (!existing.equals(ch.componentType())) {
                    throw new LqlParseException(String.format(
                            "Incompatible types for column '%s' across merged streams: %s vs %s",
                            ch.name(), existing.clazz().getSimpleName(), ch.componentType().clazz().getSimpleName()));
                }
            }
        }

        final MergeTable.Builder merge = MergeTable.builder();
        for (TableInformation info : tables) {
            final Set<String> present = new LinkedHashSet<>();
            for (ColumnHeader<?> ch : info.header()) {
                present.add(ch.name());
            }
            TableSpec aligned = info.spec();
            final List<Selectable> missingNulls = new ArrayList<>();
            for (Map.Entry<String, Type<?>> entry : unifiedColumns.entrySet()) {
                if (!present.contains(entry.getKey())) {
                    missingNulls.add(Selectable.of(
                            ColumnName.of(entry.getKey()),
                            typedNullExpression(entry.getValue())));
                }
            }
            if (!missingNulls.isEmpty()) {
                aligned = UpdateViewTable.builder().parent(aligned).addAllColumns(missingNulls).build();
            }
            final ViewTable.Builder view = ViewTable.builder().parent(aligned);
            for (String colName : unifiedColumns.keySet()) {
                view.addColumns(ColumnName.of(colName));
            }
            merge.addTables(view.build());
        }

        final TableHeader.Builder unifiedHeader = TableHeader.builder();
        for (Map.Entry<String, Type<?>> entry : unifiedColumns.entrySet()) {
            unifiedHeader.addHeaders(ColumnHeader.of(entry.getKey(), entry.getValue()));
        }
        return StreamState.fromHeader(merge.build(), unifiedHeader.build());
    }

    private static boolean allSchemasIdentical(List<TableInformation> tables) {
        final TableHeader first = tables.get(0).header();
        for (int i = 1; i < tables.size(); i++) {
            final TableHeader next = tables.get(i).header();
            if (!first.equals(next)) {
                return false;
            }
        }
        return true;
    }

    private StreamState applyOptionalTimeWindow(StreamState state) {
        if (options.timestampColumn().isEmpty()) {
            return state;
        }
        if (options.queryFrom().isEmpty() && options.queryTo().isEmpty()) {
            return state;
        }
        final String tsColName = options.timestampColumn().get();
        final FieldBinding tsField = state.findField(tsColName);
        if (tsField == null) {
            throw new LqlParseException("Configured timestamp column '" + tsColName + "' not found in log stream");
        }
        final List<Filter> filters = new ArrayList<>();
        if (options.queryFrom().isPresent()) {
            final Expression fromExpr = callFn("parseTimestamp", Literal.of(options.queryFrom().get()));
            filters.add(buildTimeBoundFilter(tsField, fromExpr, true));
        }
        if (options.queryTo().isPresent()) {
            final Expression toExpr = callFn("parseTimestamp", Literal.of(options.queryTo().get()));
            filters.add(buildTimeBoundFilter(tsField, toExpr, false));
        }
        final Filter combined = filters.size() == 1 ? filters.get(0) : Filter.and(filters);
        return state.withTable(WhereTable.of(state.tableSpec(), combined));
    }

    private Filter buildTimeBoundFilter(FieldBinding tsField, Expression boundInstantExpr, boolean isLowerBound) {
        if (tsField.type().equals(INSTANT_TYPE)) {
            return isLowerBound
                    ? FilterComparison.geq(tsField.physicalName(), boundInstantExpr)
                    : FilterComparison.leq(tsField.physicalName(), boundInstantExpr);
        }
        return Filter.isTrue(callFn(isLowerBound ? "gte" : "lte", tsField.physicalName(), boundInstantExpr));
    }

    // ======================== Pipe Operators ========================

    private StreamState compilePipeOp(StreamState state, PipeOp op) {
        if (op instanceof WhereOp whereOp) {
            return compileWhere(state, whereOp);
        }
        if (op instanceof TopOp topOp) {
            return compileTop(state, topOp);
        }
        if (op instanceof SortOp sortOp) {
            return compileSort(state, sortOp);
        }
        if (op instanceof DedupOp dedupOp) {
            return compileDedup(state, dedupOp);
        }
        if (op instanceof SelectOp selectOp) {
            return compileSelect(state, selectOp);
        }
        if (op instanceof ExtendOp extendOp) {
            return compileExtend(state, extendOp);
        }
        if (op instanceof CountOp) {
            return compileCount(state);
        }
        if (op instanceof SummarizeOp summarizeOp) {
            return compileSummarize(state, summarizeOp);
        }
        throw new UnsupportedLqlOperationException("Unsupported pipe operator: " + op);
    }

    private StreamState compileWhere(StreamState state, WhereOp op) {
        final Filter filter = compileFilter(state, op.condition());
        return state.withTable(WhereTable.of(state.tableSpec(), filter));
    }

    private StreamState compileTop(StreamState state, TopOp op) {
        if (op.wildcard()) {
            TableSpec current = state.tableSpec();
            if (!state.fields().isEmpty()) {
                final SortTable.Builder sort = SortTable.builder().parent(current);
                for (FieldBinding field : state.fields()) {
                    sort.addColumns(SortColumn.desc(field.physicalName()));
                }
                current = sort.build();
            }
            return state.withTable(current.head(op.limit()));
        }

        final CompiledExpr byCompiled = compileExpr(state, op.byExpr());
        if (byCompiled.isDirectColumn()) {
            final TableSpec sorted = SortTable.builder()
                    .parent(state.tableSpec())
                    .addColumns(SortColumn.desc((ColumnName) byCompiled.expr()))
                    .build();
            return state.withTable(sorted.head(op.limit()));
        }

        final ColumnName tmpCol = nextTempColumn(state, "top");
        final TableSpec withTmp = UpdateViewTable.builder()
                .parent(state.tableSpec())
                .addColumns(Selectable.of(tmpCol, byCompiled.expr()))
                .build();
        final TableSpec sorted = SortTable.builder()
                .parent(withTmp)
                .addColumns(SortColumn.desc(tmpCol))
                .build();
        final TableSpec limited = sorted.head(op.limit());
        final TableSpec dropped = DropColumnsTable.builder()
                .parent(limited)
                .addDropColumns(tmpCol)
                .build();
        return state.withTable(dropped);
    }

    private StreamState compileSort(StreamState state, SortOp op) {
        final List<Selectable> tempSelectables = new ArrayList<>();
        final List<ColumnName> tempCols = new ArrayList<>();
        final List<SortColumn> sortColumns = new ArrayList<>(op.items().size());

        for (SortItem item : op.items()) {
            final CompiledExpr compiled = compileExpr(state, item.expr());
            final ColumnName sortCol;
            if (compiled.isDirectColumn()) {
                sortCol = (ColumnName) compiled.expr();
            } else {
                sortCol = nextTempColumn(state, "sort");
                tempCols.add(sortCol);
                tempSelectables.add(Selectable.of(sortCol, compiled.expr()));
            }
            sortColumns.add(item.descending() ? SortColumn.desc(sortCol) : SortColumn.asc(sortCol));
        }

        TableSpec current = state.tableSpec();
        if (!tempSelectables.isEmpty()) {
            current = UpdateViewTable.builder().parent(current).addAllColumns(tempSelectables).build();
        }
        current = SortTable.builder().parent(current).addAllColumns(sortColumns).build();
        if (!tempCols.isEmpty()) {
            current = DropColumnsTable.builder().parent(current).addAllDropColumns(tempCols).build();
        }
        return state.withTable(current);
    }

    private StreamState compileDedup(StreamState state, DedupOp op) {
        final List<Selectable> tempSelectables = new ArrayList<>();
        final List<ColumnName> keyCols = new ArrayList<>(op.expressions().size());
        final Set<ColumnName> seenKeys = new LinkedHashSet<>();

        for (Expr expr : op.expressions()) {
            final CompiledExpr compiled = compileExpr(state, expr);
            final ColumnName keyCol;
            if (compiled.isDirectColumn()) {
                keyCol = (ColumnName) compiled.expr();
            } else {
                keyCol = nextTempColumn(state, "dedup");
                tempSelectables.add(Selectable.of(keyCol, compiled.expr()));
            }
            if (seenKeys.add(keyCol)) {
                keyCols.add(keyCol);
            }
        }

        TableSpec current = state.tableSpec();
        if (!tempSelectables.isEmpty()) {
            current = UpdateViewTable.builder().parent(current).addAllColumns(tempSelectables).build();
        }

        // If deduplicating across all columns of the stream without temp expressions, SelectDistinct suffices
        if (tempSelectables.isEmpty() && keyCols.size() == state.fields().size()) {
            final Set<ColumnName> allCols = new LinkedHashSet<>();
            for (FieldBinding fb : state.fields()) {
                allCols.add(fb.physicalName());
            }
            if (allCols.equals(seenKeys)) {
                final TableSpec distinct = SelectDistinctTable.builder()
                        .parent(current)
                        .addAllColumns(allCols)
                        .build();
                return state.withTable(distinct);
            }
        }

        // Keep the first row for each distinct key tuple (matching OCI Logging dedup semantics)
        TableSpec deduped = AggregateAllTable.builder()
                .parent(current)
                .spec(AggSpec.first())
                .addAllGroupByColumns(keyCols)
                .build();

        // Restore original column order and strip any temporary dedup key columns
        final ViewTable.Builder restore = ViewTable.builder().parent(deduped);
        for (FieldBinding fb : state.fields()) {
            restore.addColumns(fb.physicalName());
        }
        return state.withTable(restore.build());
    }

    private StreamState compileSelect(StreamState state, SelectOp op) {
        final ViewTable.Builder view = ViewTable.builder().parent(state.tableSpec());
        final List<FieldBinding> newFields = new ArrayList<>();
        final Set<String> takenPhysical = new LinkedHashSet<>();
        int exprIndex = 0;

        for (SelectItem item : op.items()) {
            if (item instanceof WildcardItem) {
                for (FieldBinding fb : state.fields()) {
                    if (takenPhysical.add(fb.physicalName().name())) {
                        view.addColumns(fb.physicalName());
                        newFields.add(fb);
                    }
                }
            } else if (item instanceof ExprItem exprItem) {
                final CompiledExpr compiled = compileExpr(state, exprItem.expr());
                final String logicalName = exprItem.alias() != null
                        ? exprItem.alias()
                        : inferOutputName(exprItem.expr(), "col_" + exprIndex);
                final ColumnName physOut = legalizeName(logicalName, takenPhysical);
                takenPhysical.add(physOut.name());

                if (compiled.isDirectColumn() && compiled.expr().equals(physOut)) {
                    view.addColumns(physOut);
                } else {
                    view.addColumns(Selectable.of(physOut, compiled.expr()));
                }
                newFields.add(new FieldBinding(logicalName, physOut, compiled.type()));
                exprIndex++;
            }
        }
        return new StreamState(view.build(), newFields);
    }

    private StreamState compileExtend(StreamState state, ExtendOp op) {
        final List<FieldBinding> updatedFields = new ArrayList<>(state.fields());
        final Set<String> takenPhysical = new LinkedHashSet<>();
        for (FieldBinding fb : updatedFields) {
            takenPhysical.add(fb.physicalName().name());
        }

        final UpdateViewTable.Builder update = UpdateViewTable.builder().parent(state.tableSpec());
        int idx = 0;
        for (ExtendItem item : op.items()) {
            final CompiledExpr compiled = compileExpr(state, item.expr());
            final String logicalName = item.alias() != null
                    ? item.alias()
                    : inferOutputName(item.expr(), "ext_" + idx);

            final int existingIdx = findFieldIndex(updatedFields, logicalName);
            final ColumnName physOut;
            if (existingIdx >= 0) {
                physOut = updatedFields.get(existingIdx).physicalName();
                updatedFields.set(existingIdx, new FieldBinding(logicalName, physOut, compiled.type()));
            } else {
                physOut = legalizeName(logicalName, takenPhysical);
                takenPhysical.add(physOut.name());
                updatedFields.add(new FieldBinding(logicalName, physOut, compiled.type()));
            }
            update.addColumns(Selectable.of(physOut, compiled.expr()));
            idx++;
        }
        return new StreamState(update.build(), updatedFields);
    }

    private StreamState compileCount(StreamState state) {
        final ColumnName countCol = ColumnName.of("count");
        final TableSpec agg = AggregateTable.builder()
                .parent(state.tableSpec())
                .addAggregations(Count.of(countCol))
                .build();
        return new StreamState(agg, List.of(new FieldBinding("count", countCol, LONG_TYPE)));
    }

    private StreamState compileSummarize(StreamState state, SummarizeOp op) {
        final List<Selectable> preSelectables = new ArrayList<>();
        final Set<String> finalTakenPhysical = new LinkedHashSet<>();

        // 1. Plan grouping columns
        final List<ColumnName> aggGroupCols = new ArrayList<>(op.groupBy().size());
        final List<FieldBinding> finalGroupFields = new ArrayList<>(op.groupBy().size());
        final Map<ColumnName, ColumnName> postGroupRenames = new LinkedHashMap<>();
        boolean needsPostView = false;

        int grpIdx = 0;
        for (GroupItem grp : op.groupBy()) {
            final CompiledExpr compiled = compileExpr(state, grp.expr());
            final String logicalName = grp.alias() != null
                    ? grp.alias()
                    : inferOutputName(grp.expr(), "group_" + grpIdx);
            final ColumnName finalPhys = legalizeName(logicalName, finalTakenPhysical);
            finalTakenPhysical.add(finalPhys.name());

            final ColumnName aggGroupCol;
            if (compiled.isDirectColumn() && compiled.expr().equals(finalPhys)) {
                aggGroupCol = finalPhys;
            } else {
                // Always isolate computed/aliased group expressions in a temp column to prevent colliding with
                // input columns referenced by aggregate expressions (e.g., `by rounddown(datetime, '1m') as
                // timestamp`).
                aggGroupCol = nextTempColumn(state, "grp");
                preSelectables.add(Selectable.of(aggGroupCol, compiled.expr()));
                needsPostView = true;
            }
            aggGroupCols.add(aggGroupCol);
            postGroupRenames.put(finalPhys, aggGroupCol);
            finalGroupFields.add(new FieldBinding(logicalName, finalPhys, compiled.type()));
            grpIdx++;
        }

        // 2. Plan aggregate calls
        final List<Aggregation> aggregations = new ArrayList<>(op.aggregations().size());
        final List<FieldBinding> finalAggFields = new ArrayList<>(op.aggregations().size());
        int aggIdx = 0;
        for (SummarizeAgg agg : op.aggregations()) {
            final String fn = agg.functionName().toLowerCase(Locale.ROOT);
            final String logicalName = agg.alias() != null
                    ? agg.alias()
                    : defaultAggName(fn, agg.argument(), aggIdx);
            final ColumnName outCol = legalizeName(logicalName, finalTakenPhysical);
            finalTakenPhysical.add(outCol.name());

            if ("count".equals(fn)) {
                if (agg.argument() == null) {
                    aggregations.add(Count.of(outCol));
                } else {
                    final CompiledExpr argCompiled = compileExpr(state, agg.argument());
                    final ColumnName inCol = materializeIfNeeded(state, argCompiled, preSelectables, "agg");
                    aggregations.add(CountWhere.of(outCol, Filter.isNotNull(inCol)));
                }
                finalAggFields.add(new FieldBinding(logicalName, outCol, LONG_TYPE));
            } else {
                if (agg.argument() == null) {
                    throw new LqlParseException("Aggregate function '" + fn + "' requires an argument");
                }
                final CompiledExpr argCompiled = compileExpr(state, agg.argument());
                final ColumnName inCol = materializeIfNeeded(state, argCompiled, preSelectables, "agg");
                final AggSpec spec = switch (fn) {
                    case "sum" -> AggSpec.sum();
                    case "avg" -> AggSpec.avg();
                    case "min" -> AggSpec.min();
                    case "max" -> AggSpec.max();
                    case "first" -> AggSpec.first();
                    case "last" -> AggSpec.last();
                    default -> throw new UnsupportedLqlOperationException("Unsupported aggregate function: " + fn);
                };
                aggregations.add(spec.aggregation(Pair.of(inCol, outCol)));
                final Type<?> outType = "avg".equals(fn) ? DOUBLE_TYPE : argCompiled.type();
                finalAggFields.add(new FieldBinding(logicalName, outCol, outType));
            }
            aggIdx++;
        }

        TableSpec current = state.tableSpec();
        if (!preSelectables.isEmpty()) {
            current = UpdateViewTable.builder().parent(current).addAllColumns(preSelectables).build();
        }

        current = AggregateTable.builder()
                .parent(current)
                .addAllGroupByColumns(aggGroupCols)
                .addAllAggregations(aggregations)
                .build();

        if (needsPostView) {
            final ViewTable.Builder view = ViewTable.builder().parent(current);
            for (Map.Entry<ColumnName, ColumnName> e : postGroupRenames.entrySet()) {
                if (e.getKey().equals(e.getValue())) {
                    view.addColumns(e.getKey());
                } else {
                    view.addColumns(Selectable.of(e.getKey(), e.getValue()));
                }
            }
            for (FieldBinding fb : finalAggFields) {
                view.addColumns(fb.physicalName());
            }
            current = view.build();
        }

        final List<FieldBinding> outFields = new ArrayList<>(finalGroupFields.size() + finalAggFields.size());
        outFields.addAll(finalGroupFields);
        outFields.addAll(finalAggFields);
        return new StreamState(current, outFields);
    }

    private ColumnName materializeIfNeeded(
            StreamState state,
            CompiledExpr compiled,
            List<Selectable> preSelectables,
            String hint) {
        if (compiled.isDirectColumn()) {
            return (ColumnName) compiled.expr();
        }
        final ColumnName tmp = nextTempColumn(state, hint);
        preSelectables.add(Selectable.of(tmp, compiled.expr()));
        return tmp;
    }

    private static String defaultAggName(String fn, Expr arg, int idx) {
        if (arg == null) {
            return fn;
        }
        if (arg instanceof FieldRef ref) {
            return fn + "_" + String.join("_", ref.segments());
        }
        return fn + "_" + idx;
    }

    // ======================== Filter Compilation ========================

    private Filter compileFilter(StreamState state, Expr expr) {
        if (expr instanceof BooleanLiteral bl) {
            return bl.value() ? Filter.ofTrue() : Filter.ofFalse();
        }
        if (expr instanceof UnaryOp uo && uo.op() == UnaryOperator.NOT) {
            return Filter.not(compileFilter(state, uo.operand()));
        }
        if (expr instanceof BinaryOp bo) {
            return switch (bo.op()) {
                case AND -> Filter.and(compileFilter(state, bo.left()), compileFilter(state, bo.right()));
                case OR -> Filter.or(compileFilter(state, bo.left()), compileFilter(state, bo.right()));
                case EQ, NEQ, LT, LTE, GT, GTE -> compileComparisonFilter(state, bo);
                default -> throw new LqlParseException("Expected boolean expression in filter, got " + bo.op());
            };
        }
        if (expr instanceof FunctionCall fc) {
            final String name = fc.name().toLowerCase(Locale.ROOT);
            if ("not".equals(name)) {
                requireArgCount(fc, 1);
                return Filter.not(compileFilter(state, fc.arguments().get(0)));
            }
            if ("isnull".equals(name)) {
                requireArgCount(fc, 1);
                final CompiledExpr arg = compileExpr(state, fc.arguments().get(0));
                if (arg.isDirectColumn()) {
                    return Filter.isNull(arg.expr());
                }
                return Filter.isTrue(callFn("isNull", arg.expr()));
            }
            if ("isnotnull".equals(name)) {
                requireArgCount(fc, 1);
                final CompiledExpr arg = compileExpr(state, fc.arguments().get(0));
                if (arg.isDirectColumn()) {
                    return Filter.isNotNull(arg.expr());
                }
                return Filter.isTrue(callFn("isNotNull", arg.expr()));
            }
            final CompiledExpr compiled = compileFunctionCall(state, fc);
            return toTruthFilter(compiled);
        }

        // Bare boolean field reference (e.g. `| data.isPar`) or parameter
        final CompiledExpr compiled = compileExpr(state, expr);
        return toTruthFilter(compiled);
    }

    private Filter toTruthFilter(CompiledExpr compiled) {
        if (compiled.type().equals(BOOLEAN_TYPE)) {
            if (compiled.expr() instanceof Filter f) {
                return f;
            }
            return Filter.isTrue(compiled.expr());
        }
        return Filter.isTrue(callFn("isTrue", compiled.expr()));
    }

    private Filter compileComparisonFilter(StreamState state, BinaryOp bo) {
        final BinaryOperator op = bo.op();
        final Expr leftAst = bo.left();
        final Expr rightAst = bo.right();

        // 1. Handle equality / inequality against explicit null literal
        if (op == BinaryOperator.EQ || op == BinaryOperator.NEQ) {
            if (rightAst instanceof NullLiteral) {
                final CompiledExpr lhs = compileExpr(state, leftAst);
                return op == BinaryOperator.EQ ? nullFilter(lhs) : notNullFilter(lhs);
            }
            if (leftAst instanceof NullLiteral) {
                final CompiledExpr rhs = compileExpr(state, rightAst);
                return op == BinaryOperator.EQ ? nullFilter(rhs) : notNullFilter(rhs);
            }
        }

        // 2. Check for double-quoted wildcard literal (e.g. host = "acc-*") per OCI Literals spec
        final String rhsWildcardLiteral = tryExtractDoubleQuotedWildcard(state, rightAst);
        final String lhsWildcardLiteral = tryExtractDoubleQuotedWildcard(state, leftAst);

        // 3. Handle synthetic `logContent` full-text search
        if ((op == BinaryOperator.EQ || op == BinaryOperator.NEQ) && isSyntheticLogContent(state, leftAst)) {
            final String pattern = extractStringOrWildcard(rightAst, rhsWildcardLiteral);
            if (pattern != null) {
                return buildSyntheticLogContentFilter(state, pattern, op == BinaryOperator.NEQ);
            }
        }
        if ((op == BinaryOperator.EQ || op == BinaryOperator.NEQ) && isSyntheticLogContent(state, rightAst)) {
            final String pattern = extractStringOrWildcard(leftAst, lhsWildcardLiteral);
            if (pattern != null) {
                return buildSyntheticLogContentFilter(state, pattern, op == BinaryOperator.NEQ);
            }
        }

        // 4. Handle wildcard pattern match on '=' / '!='
        if (op == BinaryOperator.EQ || op == BinaryOperator.NEQ) {
            final String rightPattern = extractWildcardPattern(rightAst, rhsWildcardLiteral);
            if (rightPattern != null) {
                final CompiledExpr lhs = compileExpr(state, leftAst);
                return buildWildcardFilter(lhs, rightPattern, op == BinaryOperator.NEQ);
            }
            final String leftPattern = extractWildcardPattern(leftAst, lhsWildcardLiteral);
            if (leftPattern != null) {
                final CompiledExpr rhs = compileExpr(state, rightAst);
                return buildWildcardFilter(rhs, leftPattern, op == BinaryOperator.NEQ);
            }
        }

        // 5. Compile both sides normally
        final CompiledExpr lhs = compileExpr(state, leftAst);
        final CompiledExpr rhs = compileExpr(state, rightAst);

        // If either side is dynamic (Object from JSON extraction) or Instant vs String, delegate to LqlFunctions
        if (needsDynamicComparison(lhs.type(), rhs.type())) {
            final String fn = switch (op) {
                case EQ -> "eq";
                case NEQ -> "neq";
                case LT -> "lt";
                case LTE -> "lte";
                case GT -> "gt";
                case GTE -> "gte";
                default -> throw new IllegalStateException("Unexpected op: " + op);
            };
            return Filter.isTrue(callFn(fn, lhs.expr(), rhs.expr()));
        }

        // Native Deephaven typed comparison
        return switch (op) {
            case EQ -> FilterComparison.eq(lhs.expr(), rhs.expr());
            case NEQ -> FilterComparison.neq(lhs.expr(), rhs.expr());
            case LT -> FilterComparison.lt(lhs.expr(), rhs.expr());
            case LTE -> FilterComparison.leq(lhs.expr(), rhs.expr());
            case GT -> FilterComparison.gt(lhs.expr(), rhs.expr());
            case GTE -> FilterComparison.geq(lhs.expr(), rhs.expr());
            default -> throw new IllegalStateException("Unexpected op: " + op);
        };
    }

    private Filter nullFilter(CompiledExpr compiled) {
        return compiled.isDirectColumn()
                ? Filter.isNull(compiled.expr())
                : Filter.isTrue(callFn("isNull", compiled.expr()));
    }

    private Filter notNullFilter(CompiledExpr compiled) {
        return compiled.isDirectColumn()
                ? Filter.isNotNull(compiled.expr())
                : Filter.isTrue(callFn("isNotNull", compiled.expr()));
    }

    private Filter buildWildcardFilter(CompiledExpr target, String wildcardPattern, boolean negate) {
        if (target.isDirectColumn() && target.type().equals(STRING_TYPE)) {
            final Pattern regex = LqlFunctions.compileWildcardPattern(wildcardPattern);
            return FilterPattern.of(target.expr(), regex, FilterPattern.Mode.MATCHES, negate);
        }
        final Filter match = Filter.isTrue(callFn("wildcardMatch", target.expr(), Literal.of(wildcardPattern)));
        return negate ? Filter.not(match) : match;
    }

    private Filter buildSyntheticLogContentFilter(StreamState state, String pattern, boolean negate) {
        final boolean hasWildcard = pattern.indexOf('*') >= 0;
        final List<Expression> args = new ArrayList<>(state.fields().size() + 2);
        args.add(Literal.of(pattern));
        args.add(Literal.of(hasWildcard));
        for (FieldBinding fb : state.fields()) {
            args.add(fb.physicalName());
        }
        final Filter match = Filter.isTrue(callFn("matchesAny", args));
        return negate ? Filter.not(match) : match;
    }

    private boolean isSyntheticLogContent(StreamState state, Expr expr) {
        return expr instanceof FieldRef ref
                && ref.segments().size() == 1
                && "logContent".equals(ref.segments().get(0))
                && state.findField("logContent") == null;
    }

    private String tryExtractDoubleQuotedWildcard(StreamState state, Expr expr) {
        if (expr instanceof FieldRef ref && ref.singleDoubleQuoted()) {
            final String text = ref.segments().get(0);
            if (state.findField(text) == null && text.indexOf('*') >= 0) {
                return text;
            }
        }
        return null;
    }

    private String extractStringOrWildcard(Expr expr, String doubleQuotedWildcard) {
        if (doubleQuotedWildcard != null) {
            return doubleQuotedWildcard;
        }
        if (expr instanceof StringLiteral sl) {
            return sl.value();
        }
        if (expr instanceof ParamRef pr) {
            final Object val = resolveParameterValue(pr.name());
            return val instanceof String s ? s : null;
        }
        return null;
    }

    private String extractWildcardPattern(Expr expr, String doubleQuotedWildcard) {
        if (doubleQuotedWildcard != null) {
            return doubleQuotedWildcard;
        }
        if (expr instanceof StringLiteral sl && sl.value().indexOf('*') >= 0) {
            return sl.value();
        }
        if (expr instanceof ParamRef pr) {
            final Object val = resolveParameterValue(pr.name());
            if (val instanceof String s && s.indexOf('*') >= 0) {
                return s;
            }
        }
        return null;
    }

    private static boolean needsDynamicComparison(Type<?> left, Type<?> right) {
        if (isDynamicType(left) || isDynamicType(right)) {
            return true;
        }
        if ((left.equals(INSTANT_TYPE) && right.equals(STRING_TYPE))
                || (right.equals(INSTANT_TYPE) && left.equals(STRING_TYPE))) {
            return true;
        }
        return false;
    }

    // ======================== Scalar Expression Compilation ========================

    private CompiledExpr compileExpr(StreamState state, Expr expr) {
        if (expr instanceof StringLiteral sl) {
            return CompiledExpr.of(Literal.of(sl.value()), STRING_TYPE);
        }
        if (expr instanceof LongLiteral ll) {
            return CompiledExpr.of(Literal.of(ll.value()), LONG_TYPE);
        }
        if (expr instanceof DoubleLiteral dl) {
            return CompiledExpr.of(Literal.of(dl.value()), DOUBLE_TYPE);
        }
        if (expr instanceof BooleanLiteral bl) {
            return CompiledExpr.of(Literal.of(bl.value()), BOOLEAN_TYPE);
        }
        if (expr instanceof NullLiteral) {
            return CompiledExpr.of(RawString.of("null"), DYNAMIC_TYPE);
        }
        if (expr instanceof IntervalLiteral il) {
            return CompiledExpr.of(
                    Literal.of(LqlFunctions.intervalNanos(il.amount(), il.unit())),
                    LONG_TYPE);
        }
        if (expr instanceof ArrayLiteral al) {
            final List<Expression> elemExprs = new ArrayList<>(al.elements().size());
            for (Expr e : al.elements()) {
                elemExprs.add(compileExpr(state, e).expr());
            }
            return CompiledExpr.of(callFn("array", elemExprs), DYNAMIC_TYPE);
        }
        if (expr instanceof ParamRef pr) {
            return compileParameter(pr.name());
        }
        if (expr instanceof FieldRef ref) {
            return compileFieldRef(state, ref);
        }
        if (expr instanceof UnaryOp uo) {
            return compileUnary(state, uo);
        }
        if (expr instanceof BinaryOp bo) {
            return compileBinaryExpr(state, bo);
        }
        if (expr instanceof FunctionCall fc) {
            return compileFunctionCall(state, fc);
        }
        throw new UnsupportedLqlOperationException("Unsupported expression: " + expr);
    }

    private CompiledExpr compileFieldRef(StreamState state, FieldRef ref) {
        final List<String> segs = ref.segments();

        // 1. Single segment
        if (segs.size() == 1) {
            final String name = segs.get(0);
            final FieldBinding binding = state.findField(name);
            if (binding != null) {
                return CompiledExpr.column(binding.physicalName(), binding.type());
            }
            if ("logContent".equals(name)) {
                final List<Expression> allCols = new ArrayList<>(state.fields().size());
                for (FieldBinding fb : state.fields()) {
                    allCols.add(fb.physicalName());
                }
                return CompiledExpr.of(callFn("formatLogContent", allCols), STRING_TYPE);
            }
            throw new LqlParseException("Unknown field '" + name + "'");
        }

        // 2. System parameters (query.from / query.to) if not shadowed by a table column
        if (segs.size() == 2 && "query".equals(segs.get(0))
                && ("from".equals(segs.get(1)) || "to".equals(segs.get(1)))
                && state.findField("query") == null
                && state.findField(ref.dottedName()) == null) {
            return compileParameter(ref.dottedName());
        }

        // 3. Exact logical field match (e.g., previously aliased dotted name)
        final String dotted = ref.dottedName();
        final FieldBinding exact = state.findField(dotted);
        if (exact != null) {
            return CompiledExpr.column(exact.physicalName(), exact.type());
        }

        // 4. Nested JSON / Map extraction via longest matching prefix column
        for (int prefixLen = segs.size() - 1; prefixLen >= 1; prefixLen--) {
            final String prefixName = String.join(".", segs.subList(0, prefixLen));
            final FieldBinding parent = state.findField(prefixName);
            if (parent != null) {
                final List<Expression> args = new ArrayList<>(segs.size() - prefixLen + 1);
                args.add(parent.physicalName());
                for (int i = prefixLen; i < segs.size(); i++) {
                    args.add(Literal.of(segs.get(i)));
                }
                return CompiledExpr.of(callFn("extractField", args), DYNAMIC_TYPE);
            }
        }

        // 5. Fallback for underscore-flattened column names (e.g., data_message for data.message)
        final String flattened = String.join("_", segs);
        final FieldBinding flatBinding = state.findField(flattened);
        if (flatBinding != null) {
            return CompiledExpr.column(flatBinding.physicalName(), flatBinding.type());
        }

        throw new LqlParseException("Unknown field '" + dotted + "'");
    }

    private Object resolveParameterValue(String name) {
        if (!options.hasParameter(name)) {
            throw new LqlParseException("Unbound parameter '" + name + "'");
        }
        return options.resolveParameter(name).orElse(null);
    }

    private CompiledExpr compileParameter(String name) {
        final Object value = resolveParameterValue(name);
        if (value == null) {
            return CompiledExpr.of(RawString.of("null"), DYNAMIC_TYPE);
        }
        if (LqlOptions.PARAM_QUERY_FROM.equals(name) || LqlOptions.PARAM_QUERY_TO.equals(name)) {
            return CompiledExpr.of(callFn("parseTimestamp", Literal.of(value.toString())), INSTANT_TYPE);
        }
        if (value instanceof String s) {
            return CompiledExpr.of(Literal.of(s), STRING_TYPE);
        }
        if (value instanceof Long l) {
            return CompiledExpr.of(Literal.of(l), LONG_TYPE);
        }
        if (value instanceof Integer i) {
            return CompiledExpr.of(Literal.of(i.longValue()), LONG_TYPE);
        }
        if (value instanceof Double d) {
            return CompiledExpr.of(Literal.of(d), DOUBLE_TYPE);
        }
        if (value instanceof Float f) {
            return CompiledExpr.of(Literal.of(f.doubleValue()), DOUBLE_TYPE);
        }
        if (value instanceof Boolean b) {
            return CompiledExpr.of(Literal.of(b), BOOLEAN_TYPE);
        }
        if (value instanceof Instant inst) {
            return CompiledExpr.of(callFn("parseTimestamp", Literal.of(inst.toString())), INSTANT_TYPE);
        }
        return CompiledExpr.of(Literal.of(value.toString()), STRING_TYPE);
    }

    private CompiledExpr compileUnary(StreamState state, UnaryOp uo) {
        if (uo.op() == UnaryOperator.NOT) {
            return CompiledExpr.of(Filter.not(compileFilter(state, uo.operand())), BOOLEAN_TYPE);
        }
        final CompiledExpr inner = compileExpr(state, uo.operand());
        if (uo.op() == UnaryOperator.PLUS) {
            return inner;
        }
        // Unary NEGATE: null-safe negation
        if (isDynamicType(inner.type())) {
            return CompiledExpr.of(callFn("negate", inner.expr()), DOUBLE_TYPE);
        }
        final Expression zero = isFloatingType(inner.type()) ? Literal.of(0.0) : Literal.of(0L);
        return CompiledExpr.of(
                Function.builder().name("minus").addArguments(zero, inner.expr()).build(),
                inner.type());
    }

    private CompiledExpr compileBinaryExpr(StreamState state, BinaryOp bo) {
        return switch (bo.op()) {
            case OR, AND, EQ, NEQ, LT, LTE, GT, GTE ->
                CompiledExpr.of(compileFilter(state, bo), BOOLEAN_TYPE);
            case ADD, SUB, MUL, DIV -> compileArithmetic(state, bo);
        };
    }

    private CompiledExpr compileArithmetic(StreamState state, BinaryOp bo) {
        final CompiledExpr left = compileExpr(state, bo.left());
        final CompiledExpr right = compileExpr(state, bo.right());

        if (isDynamicType(left.type()) || isDynamicType(right.type())) {
            final String fn = switch (bo.op()) {
                case ADD -> "add";
                case SUB -> "sub";
                case MUL -> "mul";
                case DIV -> "div";
                default -> throw new IllegalStateException("Unexpected arithmetic op: " + bo.op());
            };
            return CompiledExpr.of(callFn(fn, left.expr(), right.expr()), DOUBLE_TYPE);
        }

        final String builtin = switch (bo.op()) {
            case ADD -> "plus";
            case SUB -> "minus";
            case MUL -> "multiply";
            case DIV -> "divide";
            default -> throw new IllegalStateException("Unexpected arithmetic op: " + bo.op());
        };
        final Type<?> resultType = (isFloatingType(left.type()) || isFloatingType(right.type()))
                ? DOUBLE_TYPE
                : LONG_TYPE;
        final Expression expr = Function.builder().name(builtin).addArguments(left.expr(), right.expr()).build();
        return CompiledExpr.of(expr, resultType);
    }

    private CompiledExpr compileFunctionCall(StreamState state, FunctionCall fc) {
        final String name = fc.name().toLowerCase(Locale.ROOT);
        return switch (name) {
            case "not" -> {
                requireArgCount(fc, 1);
                yield CompiledExpr.of(Filter.not(compileFilter(state, fc.arguments().get(0))), BOOLEAN_TYPE);
            }
            case "contains_ci" -> compileContains(state, fc, "containsCi");
            case "contains_cs" -> compileContains(state, fc, "containsCs");
            case "rounddown" -> compileRounddown(state, fc);
            case "time_format" -> compileTimeFormat(state, fc);
            case "concat" -> compileConcat(state, fc);
            case "upper" -> {
                requireArgCount(fc, 1);
                final CompiledExpr arg = compileExpr(state, fc.arguments().get(0));
                yield CompiledExpr.of(callFn("upper", arg.expr()), STRING_TYPE);
            }
            case "lower" -> {
                requireArgCount(fc, 1);
                final CompiledExpr arg = compileExpr(state, fc.arguments().get(0));
                yield CompiledExpr.of(callFn("lower", arg.expr()), STRING_TYPE);
            }
            case "substr" -> compileSubstr(state, fc);
            case "isnull" -> {
                requireArgCount(fc, 1);
                final CompiledExpr arg = compileExpr(state, fc.arguments().get(0));
                yield CompiledExpr.of(callFn("isNull", arg.expr()), BOOLEAN_TYPE);
            }
            case "isnotnull" -> {
                requireArgCount(fc, 1);
                final CompiledExpr arg = compileExpr(state, fc.arguments().get(0));
                yield CompiledExpr.of(callFn("isNotNull", arg.expr()), BOOLEAN_TYPE);
            }
            default -> throw new UnsupportedLqlOperationException("Unsupported scalar function: '" + fc.name() + "'");
        };
    }

    private CompiledExpr compileContains(StreamState state, FunctionCall fc, String helperMethod) {
        final int n = fc.arguments().size();
        if (n != 2 && n != 3) {
            throw new LqlParseException(
                    "Function '" + fc.name() + "' expects 2 or 3 arguments, got " + n);
        }
        final CompiledExpr haystack = compileExpr(state, fc.arguments().get(0));
        final CompiledExpr needle = compileExpr(state, fc.arguments().get(1));
        if (n == 2) {
            return CompiledExpr.of(callFn(helperMethod, haystack.expr(), needle.expr()), BOOLEAN_TYPE);
        }
        final CompiledExpr caseSensitive = compileExpr(state, fc.arguments().get(2));
        return CompiledExpr.of(
                callFn(helperMethod, haystack.expr(), needle.expr(), caseSensitive.expr()),
                BOOLEAN_TYPE);
    }

    private CompiledExpr compileRounddown(StreamState state, FunctionCall fc) {
        requireArgCount(fc, 2);
        final CompiledExpr ts = compileExpr(state, fc.arguments().get(0));
        final Expr intervalArg = fc.arguments().get(1);
        final String intervalStr;
        if (intervalArg instanceof StringLiteral sl) {
            intervalStr = sl.value();
        } else if (intervalArg instanceof IntervalLiteral il) {
            intervalStr = il.raw();
        } else {
            throw new LqlParseException(
                    "Second argument to 'rounddown' must be an interval literal or string like '1m'");
        }
        try {
            LqlFunctions.parseIntervalSeconds(intervalStr);
        } catch (IllegalArgumentException e) {
            throw new LqlParseException(e.getMessage(), e);
        }
        if (ts.type().equals(LONG_TYPE)) {
            return CompiledExpr.of(callFn("rounddownEpochMillis", ts.expr(), Literal.of(intervalStr)), LONG_TYPE);
        }
        return CompiledExpr.of(callFn("rounddown", ts.expr(), Literal.of(intervalStr)), INSTANT_TYPE);
    }

    private CompiledExpr compileTimeFormat(StreamState state, FunctionCall fc) {
        requireArgCount(fc, 2);
        final CompiledExpr ts = compileExpr(state, fc.arguments().get(0));
        final CompiledExpr fmt = compileExpr(state, fc.arguments().get(1));
        return CompiledExpr.of(callFn("timeFormat", ts.expr(), fmt.expr()), STRING_TYPE);
    }

    private CompiledExpr compileConcat(StreamState state, FunctionCall fc) {
        if (fc.arguments().isEmpty()) {
            throw new LqlParseException("Function 'concat' requires at least 1 argument");
        }
        final List<Expression> args = new ArrayList<>(fc.arguments().size());
        for (Expr a : fc.arguments()) {
            args.add(compileExpr(state, a).expr());
        }
        return CompiledExpr.of(callFn("concat", args), STRING_TYPE);
    }

    private CompiledExpr compileSubstr(StreamState state, FunctionCall fc) {
        final int n = fc.arguments().size();
        if (n != 2 && n != 3) {
            throw new LqlParseException("Function 'substr' expects 2 or 3 arguments, got " + n);
        }
        final CompiledExpr target = compileExpr(state, fc.arguments().get(0));
        final CompiledExpr start = compileExpr(state, fc.arguments().get(1));
        if (n == 2) {
            return CompiledExpr.of(callFn("substr", target.expr(), start.expr()), STRING_TYPE);
        }
        final CompiledExpr len = compileExpr(state, fc.arguments().get(2));
        return CompiledExpr.of(callFn("substr", target.expr(), start.expr(), len.expr()), STRING_TYPE);
    }

    // ======================== Utilities ========================

    private static void requireArgCount(FunctionCall fc, int expected) {
        if (fc.arguments().size() != expected) {
            throw new LqlParseException(String.format(
                    "Function '%s' expects %d argument(s), got %d",
                    fc.name(), expected, fc.arguments().size()));
        }
    }

    private static Expression callFn(String method, Expression... args) {
        return Function.builder().name(FN_PREFIX + method).addArguments(args).build();
    }

    private static Expression callFn(String method, List<Expression> args) {
        return Function.builder().name(FN_PREFIX + method).addAllArguments(args).build();
    }

    private static boolean isDynamicType(Type<?> type) {
        return type.clazz() == Object.class;
    }

    private static boolean isFloatingType(Type<?> type) {
        final Class<?> c = type.clazz();
        return c == double.class || c == Double.class || c == float.class || c == Float.class;
    }

    private static Expression typedNullExpression(Type<?> type) {
        final Class<?> c = type.clazz();
        if (c == int.class) {
            return RawString.of("io.deephaven.util.QueryConstants.NULL_INT");
        }
        if (c == long.class) {
            return RawString.of("io.deephaven.util.QueryConstants.NULL_LONG");
        }
        if (c == double.class) {
            return RawString.of("io.deephaven.util.QueryConstants.NULL_DOUBLE");
        }
        if (c == float.class) {
            return RawString.of("io.deephaven.util.QueryConstants.NULL_FLOAT");
        }
        if (c == short.class) {
            return RawString.of("io.deephaven.util.QueryConstants.NULL_SHORT");
        }
        if (c == byte.class) {
            return RawString.of("io.deephaven.util.QueryConstants.NULL_BYTE");
        }
        if (c == char.class) {
            return RawString.of("io.deephaven.util.QueryConstants.NULL_CHAR");
        }
        if (c == boolean.class || c == Boolean.class) {
            return RawString.of("io.deephaven.util.QueryConstants.NULL_BOOLEAN");
        }
        return RawString.of("(" + c.getCanonicalName() + ") null");
    }

    private ColumnName nextTempColumn(StreamState state, String hint) {
        final Set<String> taken = new LinkedHashSet<>();
        for (FieldBinding fb : state.fields()) {
            taken.add(fb.physicalName().name());
        }
        while (true) {
            final String candidate = "__lql_" + hint + "_" + (tempCounter++);
            if (!taken.contains(candidate)) {
                return ColumnName.of(candidate);
            }
        }
    }

    private static ColumnName legalizeName(String logicalName, Set<String> takenPhysical) {
        if (NameValidator.isValidColumnName(logicalName) && !takenPhysical.contains(logicalName)) {
            return ColumnName.of(logicalName);
        }
        final String legalized = NameValidator.legalizeColumnName(
                logicalName,
                s -> s.replaceAll("[^A-Za-z0-9_$]", "_"),
                takenPhysical);
        return ColumnName.of(legalized);
    }

    private static String inferOutputName(Expr expr, String fallback) {
        if (expr instanceof FieldRef ref) {
            return ref.dottedName();
        }
        return fallback;
    }

    private static int findFieldIndex(List<FieldBinding> fields, String logicalName) {
        for (int i = 0; i < fields.size(); i++) {
            final FieldBinding fb = fields.get(i);
            if (fb.logicalName().equals(logicalName) || fb.physicalName().name().equals(logicalName)) {
                return i;
            }
        }
        return -1;
    }

    private record FieldBinding(String logicalName, ColumnName physicalName, Type<?> type) {
    }

    private record CompiledExpr(Expression expr, Type<?> type, boolean isDirectColumn) {
        static CompiledExpr of(Expression expr, Type<?> type) {
            return new CompiledExpr(expr, type, false);
        }

        static CompiledExpr column(ColumnName col, Type<?> type) {
            return new CompiledExpr(col, type, true);
        }
    }

    private static final class StreamState {
        private final TableSpec tableSpec;
        private final List<FieldBinding> fields;

        StreamState(TableSpec tableSpec, List<FieldBinding> fields) {
            this.tableSpec = Objects.requireNonNull(tableSpec, "tableSpec");
            this.fields = Collections.unmodifiableList(new ArrayList<>(fields));
        }

        static StreamState fromHeader(TableSpec spec, TableHeader header) {
            final List<FieldBinding> bindings = new ArrayList<>(header.numColumns());
            for (ColumnHeader<?> ch : header) {
                bindings.add(new FieldBinding(ch.name(), ColumnName.of(ch.name()), ch.componentType()));
            }
            return new StreamState(spec, bindings);
        }

        TableSpec tableSpec() {
            return tableSpec;
        }

        List<FieldBinding> fields() {
            return fields;
        }

        StreamState withTable(TableSpec nextSpec) {
            return new StreamState(nextSpec, fields);
        }

        FieldBinding findField(String name) {
            for (FieldBinding fb : fields) {
                if (fb.logicalName().equals(name)) {
                    return fb;
                }
            }
            for (FieldBinding fb : fields) {
                if (fb.physicalName().name().equals(name)) {
                    return fb;
                }
            }
            return null;
        }
    }
}
