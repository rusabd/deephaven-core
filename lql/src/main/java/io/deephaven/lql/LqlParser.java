//
// Copyright (c) 2016-2026 Deephaven Data Labs and Patent Pending
//
package io.deephaven.lql;

import io.deephaven.lql.LqlAst.*;
import io.deephaven.lql.antlr.LqlGrammarBaseVisitor;
import io.deephaven.lql.antlr.LqlGrammarLexer;
import io.deephaven.lql.antlr.LqlGrammarParser;
import org.antlr.v4.runtime.BaseErrorListener;
import org.antlr.v4.runtime.CharStreams;
import org.antlr.v4.runtime.CommonTokenStream;
import org.antlr.v4.runtime.RecognitionException;
import org.antlr.v4.runtime.Recognizer;
import org.antlr.v4.runtime.Token;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * ANTLR 4-backed parser converting OCI Logging Query Language text into {@link LqlAst.LqlQuery}.
 */
final class LqlParser {
    private LqlParser() {}

    static LqlQuery parse(String query) {
        if (query == null) {
            throw new LqlParseException("Query must not be null");
        }
        final LqlGrammarParser parser = createParser(query);
        final LqlGrammarParser.QueryContext tree = parser.query();
        return new AstBuilder().visitQuery(tree);
    }

    static LqlScript parseScript(String script) {
        if (script == null) {
            throw new LqlParseException("Script must not be null");
        }
        final LqlGrammarParser parser = createParser(script);
        final LqlGrammarParser.ScriptContext tree = parser.script();
        return new AstBuilder().visitScript(tree);
    }

    private static LqlGrammarParser createParser(String input) {
        final ThrowingErrorListener errorListener = new ThrowingErrorListener();

        final LqlGrammarLexer lexer = new LqlGrammarLexer(CharStreams.fromString(input));
        lexer.removeErrorListeners();
        lexer.addErrorListener(errorListener);

        final CommonTokenStream tokens = new CommonTokenStream(lexer);
        final LqlGrammarParser parser = new LqlGrammarParser(tokens);
        parser.removeErrorListeners();
        parser.addErrorListener(errorListener);
        return parser;
    }

    private static final class ThrowingErrorListener extends BaseErrorListener {
        @Override
        public void syntaxError(
                Recognizer<?, ?> recognizer,
                Object offendingSymbol,
                int line,
                int charPositionInLine,
                String msg,
                RecognitionException e) {
            throw new LqlParseException(msg, line, charPositionInLine + 1);
        }
    }

    private static final class AstBuilder extends LqlGrammarBaseVisitor<Object> {

        @Override
        public LqlQuery visitQuery(LqlGrammarParser.QueryContext ctx) {
            return visitQueryExpr(ctx.queryExpr());
        }

        @Override
        public LqlScript visitScript(LqlGrammarParser.ScriptContext ctx) {
            final List<LqlStatement> stmts = new ArrayList<>(ctx.statement().size());
            for (LqlGrammarParser.StatementContext stmtCtx : ctx.statement()) {
                stmts.add((LqlStatement) visit(stmtCtx));
            }
            return new LqlScript(stmts);
        }

        @Override
        public LqlQuery visitQueryExpr(LqlGrammarParser.QueryExprContext ctx) {
            final SearchOp search = visitSearchOp(ctx.searchOp());
            final List<PipeOp> ops = new ArrayList<>(ctx.pipeOp().size());
            for (LqlGrammarParser.PipeOpContext pipeCtx : ctx.pipeOp()) {
                ops.add((PipeOp) visit(pipeCtx));
            }
            return new LqlQuery(search, ops);
        }

        @Override
        public LqlStatement visitParamAssignStmt(LqlGrammarParser.ParamAssignStmtContext ctx) {
            final StringBuilder name = new StringBuilder(ctx.PARAM().getText().substring(1));
            for (LqlGrammarParser.FieldSegmentContext segCtx : ctx.fieldSegment()) {
                name.append('.').append(extractSegment(segCtx));
            }
            return new ParamAssignStatement(name.toString(), visitExpr(ctx.expr()));
        }

        @Override
        public LqlStatement visitTableAssignStmt(LqlGrammarParser.TableAssignStmtContext ctx) {
            return new TableAssignStatement(ctx.unquotedIdent().getText(), visitQueryExpr(ctx.queryExpr()));
        }

        @Override
        public LqlStatement visitSysParamAssignStmt(LqlGrammarParser.SysParamAssignStmtContext ctx) {
            final List<String> segments = new ArrayList<>();
            for (LqlGrammarParser.FieldSegmentContext segCtx : ctx.fieldPath().fieldSegment()) {
                segments.add(extractSegment(segCtx));
            }
            final String dotted = String.join(".", segments);
            if (!dotted.startsWith("query.")) {
                throw error(
                        "Only 'query.*' system parameters or '$param' variables can be assigned scalar values; "
                                + "table assignments must have a 'search ...' query on the right-hand side",
                        ctx.start);
            }
            return new ParamAssignStatement(dotted, visitExpr(ctx.expr()));
        }

        @Override
        public LqlStatement visitQueryStmt(LqlGrammarParser.QueryStmtContext ctx) {
            return new QueryStatement(visitQueryExpr(ctx.queryExpr()));
        }

        @Override
        public SearchOp visitSearchOp(LqlGrammarParser.SearchOpContext ctx) {
            final List<String> streams = new ArrayList<>(ctx.streamRef().size());
            for (LqlGrammarParser.StreamRefContext refCtx : ctx.streamRef()) {
                final String name;
                final Token tok;
                if (refCtx.QUOTED_IDENT() != null) {
                    tok = refCtx.QUOTED_IDENT().getSymbol();
                    name = unescapeDoubleQuoted(tok.getText());
                } else {
                    tok = refCtx.STRING().getSymbol();
                    name = unescapeSingleQuoted(tok.getText());
                }
                if (name.isEmpty()) {
                    throw error("Log stream name must not be empty", tok);
                }
                streams.add(name);
            }
            return new SearchOp(streams);
        }

        @Override
        public WhereOp visitWherePipeOp(LqlGrammarParser.WherePipeOpContext ctx) {
            return new WhereOp(visitExpr(ctx.expr()));
        }

        @Override
        public WhereOp visitImplicitWherePipeOp(LqlGrammarParser.ImplicitWherePipeOpContext ctx) {
            return new WhereOp(visitExpr(ctx.expr()));
        }

        @Override
        public TopOp visitTopPipeOp(LqlGrammarParser.TopPipeOpContext ctx) {
            final Token countTok = ctx.INTEGER().getSymbol();
            final long limit;
            try {
                limit = Long.parseLong(countTok.getText());
            } catch (NumberFormatException e) {
                throw error("Invalid integer row count for 'top': " + countTok.getText(), countTok);
            }
            if (limit <= 0) {
                throw error("'top' row count must be a positive integer, got " + limit, countTok);
            }
            if (ctx.STAR() != null) {
                return new TopOp(limit, null, true);
            }
            return new TopOp(limit, visitExpr(ctx.expr()), false);
        }

        @Override
        public SortOp visitSortPipeOp(LqlGrammarParser.SortPipeOpContext ctx) {
            final List<SortItem> items = new ArrayList<>(ctx.sortItem().size());
            for (LqlGrammarParser.SortItemContext itemCtx : ctx.sortItem()) {
                final Expr expr = visitExpr(itemCtx.expr());
                final boolean desc = itemCtx.DESC() != null;
                items.add(new SortItem(expr, desc));
            }
            return new SortOp(items);
        }

        @Override
        public DedupOp visitDedupPipeOp(LqlGrammarParser.DedupPipeOpContext ctx) {
            final List<Expr> exprs = new ArrayList<>(ctx.expr().size());
            for (LqlGrammarParser.ExprContext exprCtx : ctx.expr()) {
                exprs.add(visitExpr(exprCtx));
            }
            return new DedupOp(exprs);
        }

        @Override
        public SelectOp visitSelectPipeOp(LqlGrammarParser.SelectPipeOpContext ctx) {
            final List<SelectItem> items = new ArrayList<>(ctx.selectItem().size());
            for (LqlGrammarParser.SelectItemContext itemCtx : ctx.selectItem()) {
                items.add((SelectItem) visit(itemCtx));
            }
            return new SelectOp(items);
        }

        @Override
        public SelectItem visitSelectWildcardItem(LqlGrammarParser.SelectWildcardItemContext ctx) {
            return new WildcardItem();
        }

        @Override
        public SelectItem visitSelectExprItem(LqlGrammarParser.SelectExprItemContext ctx) {
            final Expr expr = visitExpr(ctx.expr());
            final String alias = ctx.aliasName() == null ? null : extractAlias(ctx.aliasName());
            return new ExprItem(expr, alias);
        }

        @Override
        public ExtendOp visitExtendPipeOp(LqlGrammarParser.ExtendPipeOpContext ctx) {
            final List<ExtendItem> items = new ArrayList<>(ctx.extendItem().size());
            for (LqlGrammarParser.ExtendItemContext itemCtx : ctx.extendItem()) {
                final Expr expr = visitExpr(itemCtx.expr());
                final String alias = itemCtx.aliasName() == null ? null : extractAlias(itemCtx.aliasName());
                items.add(new ExtendItem(expr, alias));
            }
            return new ExtendOp(items);
        }

        @Override
        public CountOp visitCountPipeOp(LqlGrammarParser.CountPipeOpContext ctx) {
            return new CountOp();
        }

        @Override
        public SummarizeOp visitSummarizePipeOp(LqlGrammarParser.SummarizePipeOpContext ctx) {
            final List<SummarizeAgg> aggs = new ArrayList<>(ctx.aggItem().size());
            for (LqlGrammarParser.AggItemContext aggCtx : ctx.aggItem()) {
                final String fnName = aggCtx.unquotedIdent().getText().toLowerCase(Locale.ROOT);
                final Expr arg = aggCtx.expr() == null ? null : visitExpr(aggCtx.expr());
                final String alias = aggCtx.aliasName() == null ? null : extractAlias(aggCtx.aliasName());
                aggs.add(new SummarizeAgg(fnName, arg, alias));
            }
            final List<GroupItem> groups = new ArrayList<>(ctx.groupItem().size());
            for (LqlGrammarParser.GroupItemContext grpCtx : ctx.groupItem()) {
                final Expr expr = visitExpr(grpCtx.expr());
                final String alias = grpCtx.aliasName() == null ? null : extractAlias(grpCtx.aliasName());
                groups.add(new GroupItem(expr, alias));
            }
            return new SummarizeOp(aggs, groups);
        }

        private Expr visitExpr(LqlGrammarParser.ExprContext ctx) {
            return (Expr) visit(ctx);
        }

        @Override
        public Expr visitPrimaryExpr(LqlGrammarParser.PrimaryExprContext ctx) {
            return (Expr) visit(ctx.primary());
        }

        @Override
        public Expr visitUnarySignExpr(LqlGrammarParser.UnarySignExprContext ctx) {
            final Expr operand = visitExpr(ctx.expr());
            if (ctx.op.getType() == LqlGrammarLexer.MINUS) {
                if (operand instanceof LongLiteral ll) {
                    return new LongLiteral(-ll.value());
                }
                if (operand instanceof DoubleLiteral dl) {
                    return new DoubleLiteral(-dl.value());
                }
                return new UnaryOp(UnaryOperator.NEGATE, operand);
            }
            if (operand instanceof LongLiteral || operand instanceof DoubleLiteral) {
                return operand;
            }
            return new UnaryOp(UnaryOperator.PLUS, operand);
        }

        @Override
        public Expr visitMulDivExpr(LqlGrammarParser.MulDivExprContext ctx) {
            final BinaryOperator op = ctx.op.getType() == LqlGrammarLexer.STAR
                    ? BinaryOperator.MUL
                    : BinaryOperator.DIV;
            return new BinaryOp(op, visitExpr(ctx.expr(0)), visitExpr(ctx.expr(1)));
        }

        @Override
        public Expr visitAddSubExpr(LqlGrammarParser.AddSubExprContext ctx) {
            final BinaryOperator op = ctx.op.getType() == LqlGrammarLexer.PLUS
                    ? BinaryOperator.ADD
                    : BinaryOperator.SUB;
            return new BinaryOp(op, visitExpr(ctx.expr(0)), visitExpr(ctx.expr(1)));
        }

        @Override
        public Expr visitComparisonExpr(LqlGrammarParser.ComparisonExprContext ctx) {
            final BinaryOperator op = switch (ctx.op.getType()) {
                case LqlGrammarLexer.EQ -> BinaryOperator.EQ;
                case LqlGrammarLexer.NEQ -> BinaryOperator.NEQ;
                case LqlGrammarLexer.LT -> BinaryOperator.LT;
                case LqlGrammarLexer.LTE -> BinaryOperator.LTE;
                case LqlGrammarLexer.GT -> BinaryOperator.GT;
                case LqlGrammarLexer.GTE -> BinaryOperator.GTE;
                default -> throw error("Unknown comparison operator: " + ctx.op.getText(), ctx.op);
            };
            return new BinaryOp(op, visitExpr(ctx.expr(0)), visitExpr(ctx.expr(1)));
        }

        @Override
        public Expr visitNotExpr(LqlGrammarParser.NotExprContext ctx) {
            return new UnaryOp(UnaryOperator.NOT, visitExpr(ctx.expr()));
        }

        @Override
        public Expr visitAndExpr(LqlGrammarParser.AndExprContext ctx) {
            return new BinaryOp(BinaryOperator.AND, visitExpr(ctx.expr(0)), visitExpr(ctx.expr(1)));
        }

        @Override
        public Expr visitOrExpr(LqlGrammarParser.OrExprContext ctx) {
            return new BinaryOp(BinaryOperator.OR, visitExpr(ctx.expr(0)), visitExpr(ctx.expr(1)));
        }

        @Override
        public Expr visitStringLiteralExpr(LqlGrammarParser.StringLiteralExprContext ctx) {
            return new StringLiteral(unescapeSingleQuoted(ctx.STRING().getText()));
        }

        @Override
        public Expr visitIntegerLiteralExpr(LqlGrammarParser.IntegerLiteralExprContext ctx) {
            final Token tok = ctx.INTEGER().getSymbol();
            try {
                return new LongLiteral(Long.parseLong(tok.getText()));
            } catch (NumberFormatException e) {
                throw error("Invalid integer literal: " + tok.getText(), tok);
            }
        }

        @Override
        public Expr visitFloatLiteralExpr(LqlGrammarParser.FloatLiteralExprContext ctx) {
            final Token tok = ctx.FLOAT().getSymbol();
            try {
                return new DoubleLiteral(Double.parseDouble(tok.getText()));
            } catch (NumberFormatException e) {
                throw error("Invalid float literal: " + tok.getText(), tok);
            }
        }

        @Override
        public Expr visitIntervalLiteralExpr(LqlGrammarParser.IntervalLiteralExprContext ctx) {
            final Token tok = ctx.INTERVAL().getSymbol();
            final String raw = tok.getText();
            final char unit = Character.toLowerCase(raw.charAt(raw.length() - 1));
            try {
                final long amount = Long.parseLong(raw.substring(0, raw.length() - 1));
                return new IntervalLiteral(amount, unit, raw);
            } catch (NumberFormatException e) {
                throw error("Invalid interval literal: " + raw, tok);
            }
        }

        @Override
        public Expr visitBooleanLiteralExpr(LqlGrammarParser.BooleanLiteralExprContext ctx) {
            return new BooleanLiteral(ctx.TRUE() != null);
        }

        @Override
        public Expr visitNullLiteralExpr(LqlGrammarParser.NullLiteralExprContext ctx) {
            return new NullLiteral();
        }

        @Override
        public Expr visitParenExpr(LqlGrammarParser.ParenExprContext ctx) {
            return visitExpr(ctx.expr());
        }

        @Override
        public Expr visitArrayLiteralExpr(LqlGrammarParser.ArrayLiteralExprContext ctx) {
            final List<Expr> elements = new ArrayList<>(ctx.expr().size());
            for (LqlGrammarParser.ExprContext elemCtx : ctx.expr()) {
                elements.add(visitExpr(elemCtx));
            }
            return new ArrayLiteral(elements);
        }

        @Override
        public Expr visitParamRefExpr(LqlGrammarParser.ParamRefExprContext ctx) {
            // Strip leading '$'
            final StringBuilder name = new StringBuilder(ctx.PARAM().getText().substring(1));
            for (LqlGrammarParser.FieldSegmentContext segCtx : ctx.fieldSegment()) {
                name.append('.').append(extractSegment(segCtx));
            }
            return new ParamRef(name.toString());
        }

        @Override
        public Expr visitFunctionCallExpr(LqlGrammarParser.FunctionCallExprContext ctx) {
            final String fnName = ctx.unquotedIdent().getText();
            final List<Expr> args = new ArrayList<>(ctx.expr().size());
            for (LqlGrammarParser.ExprContext argCtx : ctx.expr()) {
                args.add(visitExpr(argCtx));
            }
            return new FunctionCall(fnName, args);
        }

        @Override
        public Expr visitFieldRefExpr(LqlGrammarParser.FieldRefExprContext ctx) {
            final List<LqlGrammarParser.FieldSegmentContext> segCtxs = ctx.fieldPath().fieldSegment();
            final List<String> segments = new ArrayList<>(segCtxs.size());
            for (LqlGrammarParser.FieldSegmentContext segCtx : segCtxs) {
                segments.add(extractSegment(segCtx));
            }
            final boolean singleDoubleQuoted = segCtxs.size() == 1 && segCtxs.get(0).QUOTED_IDENT() != null;
            return new FieldRef(segments, singleDoubleQuoted);
        }

        private static String extractAlias(LqlGrammarParser.AliasNameContext ctx) {
            if (ctx.QUOTED_IDENT() != null) {
                return unescapeDoubleQuoted(ctx.QUOTED_IDENT().getText());
            }
            return ctx.unquotedIdent().getText();
        }

        private static String extractSegment(LqlGrammarParser.FieldSegmentContext ctx) {
            if (ctx.QUOTED_IDENT() != null) {
                return unescapeDoubleQuoted(ctx.QUOTED_IDENT().getText());
            }
            return ctx.unquotedIdent().getText();
        }

        private static String unescapeDoubleQuoted(String raw) {
            final String inner = raw.substring(1, raw.length() - 1);
            return inner.replace("\"\"", "\"");
        }

        private static String unescapeSingleQuoted(String raw) {
            final String inner = raw.substring(1, raw.length() - 1);
            final StringBuilder sb = new StringBuilder(inner.length());
            for (int i = 0; i < inner.length(); i++) {
                final char c = inner.charAt(i);
                if (c == '\\' && i + 1 < inner.length()) {
                    final char next = inner.charAt(++i);
                    switch (next) {
                        case '\'' -> sb.append('\'');
                        case '"' -> sb.append('"');
                        case '\\' -> sb.append('\\');
                        case 'n' -> sb.append('\n');
                        case 'r' -> sb.append('\r');
                        case 't' -> sb.append('\t');
                        default -> sb.append(next);
                    }
                } else if (c == '\'' && i + 1 < inner.length() && inner.charAt(i + 1) == '\'') {
                    sb.append('\'');
                    i++;
                } else {
                    sb.append(c);
                }
            }
            return sb.toString();
        }

        private static LqlParseException error(String message, Token tok) {
            return new LqlParseException(message, tok.getLine(), tok.getCharPositionInLine() + 1);
        }
    }
}
