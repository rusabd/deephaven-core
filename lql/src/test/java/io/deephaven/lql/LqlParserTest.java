//
// Copyright (c) 2016-2026 Deephaven Data Labs and Patent Pending
//
package io.deephaven.lql;

import io.deephaven.lql.LqlAst.*;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class LqlParserTest {

    @Test
    void parsesSearchStreamsWithAndWithoutCommas() {
        LqlQuery q1 = LqlAdapter.parseAst("search \"comp/group/log\"");
        assertThat(q1.search().streams()).containsExactly("comp/group/log");
        assertThat(q1.operations()).isEmpty();

        LqlQuery q2 = LqlAdapter.parseAst(
                "search \"comp1/grp1/log1\", \"comp2/grp2\", \"comp3\"");
        assertThat(q2.search().streams())
                .containsExactly("comp1/grp1/log1", "comp2/grp2", "comp3");

        LqlQuery q3 = LqlAdapter.parseAst(
                "search \"comp/grp1/log1\" \"comp/grp2/log2\" \"comp/grp3/log3\"");
        assertThat(q3.search().streams())
                .containsExactly("comp/grp1/log1", "comp/grp2/log2", "comp/grp3/log3");
    }

    @Test
    void parsesCommentsAndWhitespace() {
        String query = """
                /* multi-line
                   header comment */
                search "application" -- inline comment
                  | where level = 'ERROR' -- filter errors
                  | count /* trailing comment */
                """;
        LqlQuery parsed = LqlAdapter.parseAst(query);
        assertThat(parsed.search().streams()).containsExactly("application");
        assertThat(parsed.operations()).hasSize(2);
        assertThat(parsed.operations().get(0)).isInstanceOf(WhereOp.class);
        assertThat(parsed.operations().get(1)).isInstanceOf(CountOp.class);
    }

    @Test
    void parsesFieldsQuotedAndEscapedDoubleQuotes() {
        LqlQuery q = LqlAdapter.parseAst("""
                search "app"
                  | select type,
                           data.message,
                           data.request.URL,
                           "type",
                           "data"."message",
                           "data.message",
                           data."$event",
                           data."first name",
                           data."an example of escaped ("") double quotes",
                           "opc-request-id",
                           "-level"
                """);
        SelectOp select = (SelectOp) q.operations().get(0);
        List<FieldRef> refs = select.items().stream()
                .map(i -> (FieldRef) ((ExprItem) i).expr())
                .toList();

        assertThat(refs.get(0).segments()).containsExactly("type");
        assertThat(refs.get(1).segments()).containsExactly("data", "message");
        assertThat(refs.get(2).segments()).containsExactly("data", "request", "URL");
        assertThat(refs.get(3).segments()).containsExactly("type");
        assertThat(refs.get(4).segments()).containsExactly("data", "message");
        // "data.message" is a single segment, distinct from "data"."message"
        assertThat(refs.get(5).segments()).containsExactly("data.message");
        assertThat(refs.get(6).segments()).containsExactly("data", "$event");
        assertThat(refs.get(7).segments()).containsExactly("data", "first name");
        assertThat(refs.get(8).segments()).containsExactly("data", "an example of escaped (\") double quotes");
        assertThat(refs.get(9).segments()).containsExactly("opc-request-id");
        assertThat(refs.get(10).segments()).containsExactly("-level");
    }

    @Test
    void parsesLiteralsAndParameters() {
        LqlQuery q = LqlAdapter.parseAst(
                """
                        search "app"
                          | select 'hello', 'world\\'!', -1, 0, +200, 1.2, 0.0001, 1.2e10, [1, 2, 3, 4], [], 3h, 2m, true, false, null, $level, $query.from
                        """);
        SelectOp select = (SelectOp) q.operations().get(0);
        List<Expr> exprs = select.items().stream()
                .map(i -> ((ExprItem) i).expr())
                .toList();

        assertThat(exprs.get(0)).isEqualTo(new StringLiteral("hello"));
        assertThat(exprs.get(1)).isEqualTo(new StringLiteral("world'!"));
        assertThat(exprs.get(2)).isEqualTo(new LongLiteral(-1L));
        assertThat(exprs.get(3)).isEqualTo(new LongLiteral(0L));
        assertThat(exprs.get(4)).isEqualTo(new LongLiteral(200L));
        assertThat(exprs.get(5)).isEqualTo(new DoubleLiteral(1.2));
        assertThat(exprs.get(6)).isEqualTo(new DoubleLiteral(0.0001));
        assertThat(exprs.get(7)).isEqualTo(new DoubleLiteral(1.2e10));
        assertThat(exprs.get(8)).isEqualTo(new ArrayLiteral(List.of(
                new LongLiteral(1), new LongLiteral(2), new LongLiteral(3), new LongLiteral(4))));
        assertThat(exprs.get(9)).isEqualTo(new ArrayLiteral(List.of()));
        assertThat(exprs.get(10)).isEqualTo(new IntervalLiteral(3, 'h', "3h"));
        assertThat(exprs.get(11)).isEqualTo(new IntervalLiteral(2, 'm', "2m"));
        assertThat(exprs.get(12)).isEqualTo(new BooleanLiteral(true));
        assertThat(exprs.get(13)).isEqualTo(new BooleanLiteral(false));
        assertThat(exprs.get(14)).isEqualTo(new NullLiteral());
        assertThat(exprs.get(15)).isEqualTo(new ParamRef("level"));
        assertThat(exprs.get(16)).isEqualTo(new ParamRef("query.from"));
    }

    @Test
    void parsesImplicitWhereAndAllOperators() {
        LqlQuery q = LqlAdapter.parseAst(
                """
                        search "application"
                          | level = 'ERROR'
                          | data.statusCode = 200
                          | data.isPar
                          | extend concat(host, '.us.oracle.com') as fqn
                          | dedup host, impact
                          | sort by host desc, impact asc, timestamp
                          | top 3 by (impact + 1)
                          | top 5 by *
                          | select *, impact + 10 as boosted
                          | summarize count(impact) as impact, sum(impact) as total, count() as rows by level, rounddown(datetime, '1m') as timestamp
                          | count
                        """);

        assertThat(q.operations()).hasSize(11);
        assertThat(q.operations().get(0)).isInstanceOf(WhereOp.class);
        assertThat(q.operations().get(1)).isInstanceOf(WhereOp.class);
        assertThat(q.operations().get(2)).isInstanceOf(WhereOp.class);
        assertThat(q.operations().get(3)).isInstanceOf(ExtendOp.class);

        DedupOp dedup = (DedupOp) q.operations().get(4);
        assertThat(dedup.expressions()).hasSize(2);

        SortOp sort = (SortOp) q.operations().get(5);
        assertThat(sort.items()).hasSize(3);
        assertThat(sort.items().get(0).descending()).isTrue();
        assertThat(sort.items().get(1).descending()).isFalse();
        assertThat(sort.items().get(2).descending()).isFalse();

        TopOp topExpr = (TopOp) q.operations().get(6);
        assertThat(topExpr.limit()).isEqualTo(3);
        assertThat(topExpr.wildcard()).isFalse();

        TopOp topStar = (TopOp) q.operations().get(7);
        assertThat(topStar.limit()).isEqualTo(5);
        assertThat(topStar.wildcard()).isTrue();

        SelectOp select = (SelectOp) q.operations().get(8);
        assertThat(select.items().get(0)).isInstanceOf(WildcardItem.class);
        assertThat(((ExprItem) select.items().get(1)).alias()).isEqualTo("boosted");

        SummarizeOp sum = (SummarizeOp) q.operations().get(9);
        assertThat(sum.aggregations()).hasSize(3);
        assertThat(sum.aggregations().get(2).argument()).isNull();
        assertThat(sum.groupBy()).hasSize(2);
        assertThat(sum.groupBy().get(1).alias()).isEqualTo("timestamp");

        assertThat(q.operations().get(10)).isInstanceOf(CountOp.class);
    }

    @Test
    void distinguishesCountOperatorFromImplicitWhereOnCountColumn() {
        LqlQuery q = LqlAdapter.parseAst("search \"app\" | summarize count() as count by level | count > 5 | count");
        assertThat(q.operations().get(0)).isInstanceOf(SummarizeOp.class);
        assertThat(q.operations().get(1)).isInstanceOf(WhereOp.class);
        assertThat(q.operations().get(2)).isInstanceOf(CountOp.class);
    }

    @Test
    void enforcesOperatorPrecedence() {
        LqlQuery q = LqlAdapter.parseAst("search \"app\" | a + b * c = 10 and not (d = 1) or e > 2");
        WhereOp where = (WhereOp) q.operations().get(0);
        BinaryOp or = (BinaryOp) where.condition();
        assertThat(or.op()).isEqualTo(BinaryOperator.OR);

        BinaryOp and = (BinaryOp) or.left();
        assertThat(and.op()).isEqualTo(BinaryOperator.AND);

        BinaryOp eq = (BinaryOp) and.left();
        assertThat(eq.op()).isEqualTo(BinaryOperator.EQ);
        BinaryOp add = (BinaryOp) eq.left();
        assertThat(add.op()).isEqualTo(BinaryOperator.ADD);
        BinaryOp mul = (BinaryOp) add.right();
        assertThat(mul.op()).isEqualTo(BinaryOperator.MUL);

        UnaryOp not = (UnaryOp) and.right();
        assertThat(not.op()).isEqualTo(UnaryOperator.NOT);
    }

    @Test
    void rejectsInvalidSyntaxWithLineAndColumn() {
        assertThatThrownBy(() -> LqlAdapter.parseAst("where level = 'ERROR'"))
                .isInstanceOf(LqlParseException.class);
        assertThatThrownBy(() -> LqlAdapter.parseAst("search \"\""))
                .isInstanceOf(LqlParseException.class);
        assertThatThrownBy(() -> LqlAdapter.parseAst("search \"app\" | top 0 by impact"))
                .isInstanceOf(LqlParseException.class)
                .hasMessageContaining("positive integer");
        assertThatThrownBy(() -> LqlAdapter.parseAst("search \"app\" | where level = 'unterminated"))
                .isInstanceOf(LqlParseException.class);
        assertThatThrownBy(() -> LqlAdapter.parseAst("search \"app\" /* unterminated comment"))
                .isInstanceOf(LqlParseException.class);
    }

    @Test
    void parsesMultiStatementConsoleScripts() {
        LqlScript script = LqlAdapter.parseScript("""
                -- Define parameters and run multiple queries
                $level = 'ERROR'
                query.from = '2019-01-03T00:00:00Z';
                errors = search "application"
                  | where level = $level
                search "errors" | count
                """);
        assertThat(script.statements()).hasSize(4);
        assertThat(script.statements().get(0))
                .isEqualTo(new ParamAssignStatement("level", new StringLiteral("ERROR")));
        assertThat(script.statements().get(1))
                .isEqualTo(new ParamAssignStatement("query.from", new StringLiteral("2019-01-03T00:00:00Z")));
        assertThat(script.statements().get(2)).isInstanceOf(TableAssignStatement.class);
        assertThat(((TableAssignStatement) script.statements().get(2)).targetName()).isEqualTo("errors");
        assertThat(script.statements().get(3)).isInstanceOf(QueryStatement.class);

        // Comments-only / empty script is valid no-op
        assertThat(LqlAdapter.parseScript("-- only a comment\n; ;").statements()).isEmpty();
    }
}
