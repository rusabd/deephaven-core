//
// Copyright (c) 2016-2026 Deephaven Data Labs and Patent Pending
//
package io.deephaven.lql;

import io.deephaven.util.QueryConstants;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class LqlFunctionsTest {

    @Test
    void extractsNestedJsonAndMapFields() {
        String json = """
                {
                  "message": "download failed",
                  "statusCode": 200,
                  "latency": 1.25,
                  "isPar": true,
                  "$event": "evt-1",
                  "first name": "Ada",
                  "an example of escaped (\\") double quotes": "ok",
                  "request": {"URL": "/api/v1/logs"}
                }
                """;
        assertThat(LqlFunctions.extractField(json, "message")).isEqualTo("download failed");
        assertThat(LqlFunctions.extractField(json, "statusCode")).isEqualTo(200L);
        assertThat(LqlFunctions.extractField(json, "latency")).isEqualTo(1.25);
        assertThat(LqlFunctions.extractField(json, "isPar")).isEqualTo(true);
        assertThat(LqlFunctions.extractField(json, "$event")).isEqualTo("evt-1");
        assertThat(LqlFunctions.extractField(json, "first name")).isEqualTo("Ada");
        assertThat(LqlFunctions.extractField(json, "an example of escaped (\") double quotes")).isEqualTo("ok");
        assertThat(LqlFunctions.extractField(json, "request", "URL")).isEqualTo("/api/v1/logs");
        assertThat(LqlFunctions.extractField(json, "missing")).isNull();
        assertThat(LqlFunctions.extractField("not json", "a")).isNull();
        assertThat(LqlFunctions.extractField(null, "a")).isNull();

        Map<String, Object> map = Map.of("nested", Map.of("count", 42));
        assertThat(LqlFunctions.extractField(map, "nested", "count")).isEqualTo(42L);
    }

    @Test
    void matchesWildcardsAndEscapesRegexMetacharacters() {
        assertThat(LqlFunctions.wildcardMatch("acc-1234", "acc-*")).isTrue();
        assertThat(LqlFunctions.wildcardMatch("ERROR: disk full", "*ERROR*")).isTrue();
        assertThat(LqlFunctions.wildcardMatch("line1\nERROR\nline2", "*ERROR*")).isTrue();
        assertThat(LqlFunctions.wildcardMatch("a.b+c[0]", "a.b+c[0]")).isTrue();
        assertThat(LqlFunctions.wildcardMatch("axb+c[0]", "a.b+c[0]")).isFalse();
        assertThat(LqlFunctions.wildcardMatch(null, "*")).isFalse();
    }

    @Test
    void evaluatesStringFunctions() {
        assertThat(LqlFunctions.concat("host1", ".", "us.oracle.com")).isEqualTo("host1.us.oracle.com");
        assertThat(LqlFunctions.concat("a", null, "b")).isEqualTo("ab");
        assertThat(LqlFunctions.upper("Error")).isEqualTo("ERROR");
        assertThat(LqlFunctions.lower("ERROR")).isEqualTo("error");
        assertThat(LqlFunctions.substr("abcdef", 2)).isEqualTo("cdef");
        assertThat(LqlFunctions.substr("abcdef", 2, 3)).isEqualTo("cde");
        assertThat(LqlFunctions.substr("abcdef", 10, 3)).isEqualTo("");
        assertThat(LqlFunctions.containsCi("Download Failed", "failed")).isTrue();
        assertThat(LqlFunctions.containsCi("Download Failed", "failed", true)).isFalse();
        assertThat(LqlFunctions.containsCs("Download Failed", "Failed")).isTrue();
        assertThat(LqlFunctions.containsCs("Download Failed", "failed")).isFalse();
        assertThat(LqlFunctions.containsCs("Download Failed", "failed", false)).isTrue();
    }

    @Test
    void evaluatesTimeFunctions() {
        Instant ts = Instant.parse("2019-01-03T00:06:39Z");
        assertThat(LqlFunctions.rounddown(ts, "1m")).isEqualTo(Instant.parse("2019-01-03T00:06:00Z"));
        assertThat(LqlFunctions.rounddown(ts, "5m")).isEqualTo(Instant.parse("2019-01-03T00:05:00Z"));
        assertThat(LqlFunctions.rounddown(ts, "1h")).isEqualTo(Instant.parse("2019-01-03T00:00:00Z"));
        assertThat(LqlFunctions.rounddown("2019-01-03T00:06:39", "1m"))
                .isEqualTo(Instant.parse("2019-01-03T00:06:00Z"));

        assertThat(LqlFunctions.timeFormat(ts, "yyyy-MM-dd HH:mm")).isEqualTo("2019-01-03 00:06");
        assertThat(LqlFunctions.timeFormat(ts, "%Y-%m-%d %H:%M:%S")).isEqualTo("2019-01-03 00:06:39");

        assertThat(LqlFunctions.parseTimestamp("2007-04-05T14:30")).isEqualTo(Instant.parse("2007-04-05T14:30:00Z"));
        assertThat(LqlFunctions.parseTimestamp("2007-04-05T14:30+05:00"))
                .isEqualTo(Instant.parse("2007-04-05T09:30:00Z"));

        assertThatThrownBy(() -> LqlFunctions.parseIntervalSeconds("5x"))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> LqlFunctions.parseIntervalSeconds("0m"))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void recognizesNullSentinels() {
        assertThat(LqlFunctions.isNull((Object) null)).isTrue();
        assertThat(LqlFunctions.isNull(QueryConstants.NULL_LONG)).isTrue();
        assertThat(LqlFunctions.isNull(QueryConstants.NULL_INT)).isTrue();
        assertThat(LqlFunctions.isNull(QueryConstants.NULL_DOUBLE)).isTrue();
        assertThat(LqlFunctions.isNull(QueryConstants.NULL_FLOAT)).isTrue();
        assertThat(LqlFunctions.isNull(0L)).isFalse();
        assertThat(LqlFunctions.isNotNull(42L)).isTrue();
        assertThat(LqlFunctions.isNotNull(QueryConstants.NULL_LONG)).isFalse();
    }
}
