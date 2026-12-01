# Deephaven OCI Logging Query Language (LQL) frontend

This module implements a query frontend for Deephaven Community based on the [Oracle Cloud Infrastructure (OCI) Logging Query Language Specification](https://docs.oracle.com/en-us/iaas/Content/Logging/Reference/query_language_specification.htm). An ANTLR 4 parser parses LQL queries into an AST, `:lql` compiles them to Deephaven Query Syntax Tree (QST) `TableSpec` graphs, `:engine-lql` executes them over the Deephaven table engine, and `:server` exposes LQL as a first-class Web IDE console language.

## Architecture

| Module | Package | Responsibility |
| --- | --- | --- |
| `:lql` (`lql/`) | `io.deephaven.lql` | ANTLR 4 grammar (`LqlGrammar.g4`), AST, QST compiler (`LqlAdapter`, `LqlCompiler`), pluggable stream `Scope`, `LqlOptions`, and runtime helpers (`LqlFunctions`). |
| `:engine-lql` (`engine/lql/`) | `io.deephaven.engine.lql` | Engine execution wrapper (`Lql`) and `ScriptSession` implementation (`LqlDeephavenSession`). |
| `:server` (`server/`) | `io.deephaven.server.console.lql`, `io.deephaven.server.console.completer` | Dagger wiring (`LqlConsoleSessionModule`) and Web IDE autocomplete (`LqlAutoCompleteObserver`). |

## Prerequisites

- **Java 21 JDK** (required by Gradle toolchain configuration in `gradle/gradle-daemon-jvm.properties` and `buildSrc`).
- Standard Deephaven Community Core Gradle wrapper (`./gradlew`).

## Building and testing

Run these commands from the repository root:

```bash
# Build and run unit tests for the ANTLR 4 parser, runtime functions, and QST compiler
./gradlew :lql:check

# Build and run end-to-end Deephaven engine tests and LqlDeephavenSession tests
./gradlew :engine-lql:check

# Run the server gRPC ConsoleService integration test for LQL
./gradlew :server:test --tests "io.deephaven.server.runner.LqlConsoleServiceTest"

# Build the runnable Jetty server distribution (includes the LQL console and Web IDE)
./gradlew :server-jetty-app:installDist

# Check code formatting with Spotless
./gradlew :lql:spotlessCheck :engine-lql:spotlessCheck :server:spotlessCheck
```

The Gradle `antlr` plugin generates the lexer, parser, and visitor classes from `lql/src/main/antlr/io/deephaven/lql/antlr/LqlGrammar.g4` during `generateGrammarSource`. Only `antlr4-runtime` is included on the runtime classpath; the ANTLR generator tool stays isolated to build time.

## Using LQL in the Web IDE

### Start the server in LQL mode

Use the `-Plql` Gradle property to start the Jetty (or Netty) server with `-Ddeephaven.console.type=lql`. Add `-PlqlSampleData` to pre-populate the sample `"application"` log stream from the OCI specification:

```bash
# Run the Jetty server in LQL mode with the sample "application" table
./gradlew server-jetty-app:run -Plql -PlqlSampleData

# Or run the Netty server in LQL mode
./gradlew server-netty-app:run -Plql -PlqlSampleData
```

If you built the distribution with `./gradlew :server-jetty-app:installDist`, start it directly with JVM options:

```bash
START_OPTS="-Ddeephaven.console.type=lql -Ddeephaven.lql.sampleData=true" \
  ./server/jetty-app/build/install/server-jetty/bin/start
```

Open `http://localhost:10000/ide` (or `https://localhost:10000/ide` when TLS is configured) and sign in with the pre-shared key printed in the server log (or pass `-Dauthentication.psk=<key>`).

### Console and notebook statements

The LQL `ScriptSession` supports interactive single queries and multi-statement scripts (separated by newlines or semicolons):

- **Bare query** — evaluates the query and binds the resulting table to `result` so it appears in the IDE Panels list:

  ```sql
  search "application"
    | where level = 'ERROR'
    | sort by impact desc
  ```

- **Named table assignment** — evaluates the query and binds the resulting table to the given name in `QueryScope`, making it searchable by subsequent queries:

  ```sql
  errors = search "application" | where level = 'ERROR'
  by_host = search "errors" | summarize count(impact) as impact by host
  ```

- **Parameters and system time window** — persist across commands in the session or can be declared before a query in the same script:

  ```sql
  $level = 'ERROR'
  query.from = '2019-01-03T00:05:00Z'
  query.to = '2019-01-03T00:07:00Z'

  recent_errors = search "application"
    | where level = $level and datetime >= query.from and datetime <= query.to
  ```

  Setting `query.timestampColumn = 'datetime'` automatically filters every query's `search` result to `[query.from, query.to]` on that column.

The Web IDE editor provides LQL autocomplete (`LqlAutoCompleteObserver`) for keywords, scalar and aggregate functions, `logContent`, `query.from`/`query.to`, and all table and column names currently in `QueryScope`.

## Using LQL from Java

### Execute against Deephaven tables (`:engine-lql`)

```java
import io.deephaven.engine.lql.Lql;
import io.deephaven.engine.table.Table;
import io.deephaven.lql.LqlOptions;
import io.deephaven.qst.table.TableSpec;

import java.util.Map;

Map<String, Table> streams = Map.of(
        "comp1/group1/app", appTable,
        "comp1/group1/audit", auditTable);

LqlOptions options = LqlOptions.builder()
        .putParameter("$level", "ERROR")
        .queryFrom("2019-01-03T00:00:00Z")
        .queryTo("2019-01-03T01:00:00Z")
        .build();

// Execute directly to a Deephaven Table
Table result = Lql.evaluate("""
        search "comp1/group1"
          | where level = $level and datetime >= query.from
          | summarize count(impact) as impact by level, rounddown(datetime, '1m') as timestamp
          | sort by timestamp desc
        """, streams, options);

// Or compile to a QST TableSpec without executing
TableSpec spec = Lql.dryRun("search \"comp1/group1\" | count", streams, options);
```

Inside a Deephaven script session, `Lql.evaluate(query)` and `Lql.dryRun(query)` resolve tables automatically from the active `QueryScope`.

### Compile to QST directly (`:lql`)

```java
import io.deephaven.lql.LqlAdapter;
import io.deephaven.lql.LqlOptions;
import io.deephaven.lql.ScopeStaticImpl;
import io.deephaven.qst.table.TableHeader;
import io.deephaven.qst.table.TableSpec;

ScopeStaticImpl scope = ScopeStaticImpl.builder()
        .addTable("application", header, sourceTableSpec)
        .build();

TableSpec compiled = LqlAdapter.parseLql(
        "search \"application\" | where level = 'ERROR' | top 5 by impact",
        scope,
        LqlOptions.empty());
```

Custom stream discovery can implement the functional interface `io.deephaven.lql.Scope`.

## Supported language reference

### Log stream resolution

- `search "<stream>"` resolves an exact table name first, then matches hierarchical prefixes (`"compartment"` matches `"compartment/group/log"`, and `"compartment/group"` matches `"compartment/group/log"`).
- Multiple streams (`search "a", "b"` or `search "a" "b"`) merge via `MergeTable`. When merged streams have different columns, missing columns are padded with typed nulls before merging.

### Tabular operators

- `search <stream> (,? <stream>)*`
- `where <bool_expr>` (the `where` keyword is optional after `|`, e.g., `| level = 'ERROR'` or `| data.isPar`)
- `top <N> by <expr | *>` (descending by expression, returning the top `N` rows)
- `sort by <expr> [asc | desc] (, <expr> [asc | desc])*` (defaults to `asc`)
- `dedup <expr> (, <expr>)*` (retains the first row per unique key tuple, preserving column order)
- `select (* | <expr> [as <ident>]) (, ...)*`
- `extend <expr> [as <ident>] (, ...)*`

### Aggregate operators

- `count` (returns a single-row table with column `count`)
- `summarize <agg> [as <ident>] (, ...)* [by <expr> [as <ident>] (, ...)*]`
  - Aggregate functions: `sum(expr)`, `avg(expr)`, `min(expr)`, `max(expr)`, `count()`, `count(expr)` (counts non-null values via `CountWhere`), `first(expr)`, `last(expr)`.

### Scalar operators and functions

- Arithmetic: `+`, `-`, `*`, `/`, unary `-` and `+`
- Logical: `and`, `or`, `not`
- Comparisons: `=`, `!=`, `<`, `<=`, `>`, `>=` (with wildcard matching on `=`/`!=` for patterns containing `*`, such as `'*ERROR*'` or `"acc-*"`)
- Functions: `not(expr)`, `contains_ci(s, sub [, caseSensitive])`, `contains_cs(s, sub [, caseSensitive])`, `rounddown(ts, '[0-9]+(d|h|m|s)')`, `time_format(ts, format)`, `concat(e1, ...)`, `upper(s)`, `lower(s)`, `substr(s, start [, length])`, `isnull(expr)`, `isnotnull(expr)`

### Fields, nested JSON, `logContent`, and comments

- Field names are case-sensitive. Special characters use double quotes with `""` escaping (for example, `"opc-request-id"`, `data."first name"`, `data."an example of escaped ("") double quotes"`).
- Dotted field paths (such as `data.request.URL`) resolve in order:
  1. Exact column name match in the current stream schema.
  2. JSON string or `Map` extraction from the longest matching parent column (for example, `data`).
  3. Underscore-flattened column fallback (for example, `data_request_URL`).
- `logContent` queries the `logContent` column when present; otherwise, `logContent = 'ERROR'` and `logContent = '*ERROR*'` search across all columns of each row.
- Single-line (`-- ...`) and multi-line (`/* ... */`) comments are supported.
