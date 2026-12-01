//
// Copyright (c) 2016-2026 Deephaven Data Labs and Patent Pending
//
package io.deephaven.lql;

import java.util.List;
import java.util.Objects;

/**
 * Abstract Syntax Tree (AST) nodes for the OCI Logging Query Language (LQL).
 */
public final class LqlAst {
    private LqlAst() {}

    public record LqlQuery(SearchOp search, List<PipeOp> operations) {
        public LqlQuery {
            Objects.requireNonNull(search, "search");
            operations = List.copyOf(Objects.requireNonNull(operations, "operations"));
        }
    }

    public record LqlScript(List<LqlStatement> statements) {
        public LqlScript {
            statements = List.copyOf(Objects.requireNonNull(statements, "statements"));
        }
    }

    public sealed interface LqlStatement permits ParamAssignStatement, TableAssignStatement, QueryStatement {
    }

    public record ParamAssignStatement(String name, Expr value) implements LqlStatement {
        public ParamAssignStatement {
            Objects.requireNonNull(name, "name");
            Objects.requireNonNull(value, "value");
        }
    }

    public record TableAssignStatement(String targetName, LqlQuery query) implements LqlStatement {
        public TableAssignStatement {
            Objects.requireNonNull(targetName, "targetName");
            Objects.requireNonNull(query, "query");
        }
    }

    public record QueryStatement(LqlQuery query) implements LqlStatement {
        public QueryStatement {
            Objects.requireNonNull(query, "query");
        }
    }

    public record SearchOp(List<String> streams) {
        public SearchOp {
            streams = List.copyOf(Objects.requireNonNull(streams, "streams"));
            if (streams.isEmpty()) {
                throw new IllegalArgumentException("search requires at least one log stream");
            }
        }
    }

    public sealed interface PipeOp
            permits WhereOp, TopOp, SortOp, DedupOp, SelectOp, ExtendOp, CountOp, SummarizeOp {
    }

    public record WhereOp(Expr condition) implements PipeOp {
        public WhereOp {
            Objects.requireNonNull(condition, "condition");
        }
    }

    public record TopOp(long limit, Expr byExpr, boolean wildcard) implements PipeOp {
        public TopOp {
            if (limit <= 0) {
                throw new IllegalArgumentException("top limit must be positive: " + limit);
            }
            if (!wildcard && byExpr == null) {
                throw new IllegalArgumentException("top requires either '*' or an expression");
            }
        }
    }

    public record SortItem(Expr expr, boolean descending) {
        public SortItem {
            Objects.requireNonNull(expr, "expr");
        }
    }

    public record SortOp(List<SortItem> items) implements PipeOp {
        public SortOp {
            items = List.copyOf(Objects.requireNonNull(items, "items"));
            if (items.isEmpty()) {
                throw new IllegalArgumentException("sort requires at least one sort expression");
            }
        }
    }

    public record DedupOp(List<Expr> expressions) implements PipeOp {
        public DedupOp {
            expressions = List.copyOf(Objects.requireNonNull(expressions, "expressions"));
            if (expressions.isEmpty()) {
                throw new IllegalArgumentException("dedup requires at least one expression");
            }
        }
    }

    public sealed interface SelectItem permits WildcardItem, ExprItem {
    }

    public record WildcardItem() implements SelectItem {
    }

    public record ExprItem(Expr expr, String alias) implements SelectItem {
        public ExprItem {
            Objects.requireNonNull(expr, "expr");
        }
    }

    public record SelectOp(List<SelectItem> items) implements PipeOp {
        public SelectOp {
            items = List.copyOf(Objects.requireNonNull(items, "items"));
            if (items.isEmpty()) {
                throw new IllegalArgumentException("select requires at least one expression");
            }
        }
    }

    public record ExtendItem(Expr expr, String alias) {
        public ExtendItem {
            Objects.requireNonNull(expr, "expr");
        }
    }

    public record ExtendOp(List<ExtendItem> items) implements PipeOp {
        public ExtendOp {
            items = List.copyOf(Objects.requireNonNull(items, "items"));
            if (items.isEmpty()) {
                throw new IllegalArgumentException("extend requires at least one expression");
            }
        }
    }

    public record CountOp() implements PipeOp {
    }

    public record SummarizeAgg(String functionName, Expr argument, String alias) {
        public SummarizeAgg {
            Objects.requireNonNull(functionName, "functionName");
        }
    }

    public record GroupItem(Expr expr, String alias) {
        public GroupItem {
            Objects.requireNonNull(expr, "expr");
        }
    }

    public record SummarizeOp(List<SummarizeAgg> aggregations, List<GroupItem> groupBy) implements PipeOp {
        public SummarizeOp {
            aggregations = List.copyOf(Objects.requireNonNull(aggregations, "aggregations"));
            groupBy = List.copyOf(Objects.requireNonNull(groupBy, "groupBy"));
            if (aggregations.isEmpty()) {
                throw new IllegalArgumentException("summarize requires at least one aggregation");
            }
        }
    }

    public sealed interface Expr
            permits FieldRef, ParamRef, StringLiteral, LongLiteral, DoubleLiteral, BooleanLiteral, NullLiteral,
            IntervalLiteral, ArrayLiteral, UnaryOp, BinaryOp, FunctionCall {
    }

    public record FieldRef(List<String> segments, boolean singleDoubleQuoted) implements Expr {
        public FieldRef {
            segments = List.copyOf(Objects.requireNonNull(segments, "segments"));
            if (segments.isEmpty()) {
                throw new IllegalArgumentException("FieldRef requires at least one segment");
            }
        }

        public String dottedName() {
            return String.join(".", segments);
        }
    }

    public record ParamRef(String name) implements Expr {
        public ParamRef {
            Objects.requireNonNull(name, "name");
        }
    }

    public record StringLiteral(String value) implements Expr {
        public StringLiteral {
            Objects.requireNonNull(value, "value");
        }
    }

    public record LongLiteral(long value) implements Expr {
    }

    public record DoubleLiteral(double value) implements Expr {
    }

    public record BooleanLiteral(boolean value) implements Expr {
    }

    public record NullLiteral() implements Expr {
    }

    public record IntervalLiteral(long amount, char unit, String raw) implements Expr {
        public IntervalLiteral {
            Objects.requireNonNull(raw, "raw");
        }
    }

    public record ArrayLiteral(List<Expr> elements) implements Expr {
        public ArrayLiteral {
            elements = List.copyOf(Objects.requireNonNull(elements, "elements"));
        }
    }

    public enum UnaryOperator {
        NEGATE, PLUS, NOT
    }

    public record UnaryOp(UnaryOperator op, Expr operand) implements Expr {
        public UnaryOp {
            Objects.requireNonNull(op, "op");
            Objects.requireNonNull(operand, "operand");
        }
    }

    public enum BinaryOperator {
        OR, AND, EQ, NEQ, LT, LTE, GT, GTE, ADD, SUB, MUL, DIV
    }

    public record BinaryOp(BinaryOperator op, Expr left, Expr right) implements Expr {
        public BinaryOp {
            Objects.requireNonNull(op, "op");
            Objects.requireNonNull(left, "left");
            Objects.requireNonNull(right, "right");
        }
    }

    public record FunctionCall(String name, List<Expr> arguments) implements Expr {
        public FunctionCall {
            Objects.requireNonNull(name, "name");
            arguments = List.copyOf(Objects.requireNonNull(arguments, "arguments"));
        }
    }
}
