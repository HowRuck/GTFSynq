package org.example.gtfsynq.store.adapter.outbound.database;

import static org.assertj.core.api.Assertions.*;

import java.sql.BatchUpdateException;
import java.sql.SQLException;
import org.junit.jupiter.api.Test;

class SqlLogSanitizerTest {

    private static final String TAIL = " was aborted: ERROR: boom. Detail: Key (id)=(1) is not present. Hint: none.";

    @Test
    void leavesShortMessagesUntouched() {
        var exception = new BatchUpdateException("Batch entry 0 short", "23503", new int[] {1});

        assertThat((Object) SqlLogSanitizer.sanitize(exception)).isSameAs(exception);
    }

    @Test
    void elidesTheMiddleOfAnOversizedBatchMessage() {
        var sql = "INSERT INTO rt_stop_time_updates_hot VALUES " + "('value'), ".repeat(20_000);
        var exception = new BatchUpdateException("Batch entry 0 " + sql + TAIL, "23503", new int[] {1, 2});

        var sanitized = SqlLogSanitizer.sanitize(exception);

        assertThat((Object) sanitized).isInstanceOf(BatchUpdateException.class);
        assertThat(sanitized.getMessage().length() < 2 * SqlLogSanitizer.SNIPPET + 300)
                .isTrue();
        assertThat(sanitized.getMessage().startsWith("Batch entry 0 ")).isTrue();
        assertThat(sanitized.getMessage().endsWith(TAIL)).isTrue();
        assertThat(sanitized.getMessage().contains("chars of rewritten batch SQL elided"))
                .isTrue();
        assertThat(sanitized.getSQLState()).isEqualTo("23503");
        assertThat(((BatchUpdateException) sanitized).getUpdateCounts()).containsExactly(new int[] {1, 2});
    }

    @Test
    void keepsShortCauseInstancesAndTruncatesOversizedOnes() {
        var shortCause = new SQLException("duplicate key value violates unique constraint");
        var withShortCause =
                new BatchUpdateException("Batch entry 0 " + "x".repeat(5_000) + TAIL, "23505", null, shortCause);

        assertThat(SqlLogSanitizer.sanitize(withShortCause).getCause()).isSameAs(shortCause);

        var longCause = new SQLException("Caused by rewritten SQL " + "y".repeat(5_000) + TAIL);
        var withLongCause =
                new BatchUpdateException("Batch entry 0 " + "x".repeat(5_000) + TAIL, "23505", null, longCause);

        var sanitized = SqlLogSanitizer.sanitize(withLongCause);
        assertThat(sanitized.getCause() != longCause).isTrue();
        assertThat(sanitized.getCause().getMessage().contains("chars of rewritten batch SQL elided"))
                .isTrue();
        assertThat(sanitized.getCause().getMessage().endsWith(TAIL)).isTrue();
    }

    @Test
    void preservesTheNextExceptionChainWithoutDuplicatingACause() {
        var next = new SQLException("next " + "z".repeat(5_000) + TAIL);
        var exception = new BatchUpdateException("Batch entry 0 short", "23503", null);
        exception.setNextException(next);

        var sanitized = SqlLogSanitizer.sanitize(exception);
        assertThat(sanitized.getNextException().getMessage().contains("chars of rewritten batch SQL elided"))
                .isTrue();

        var shared = new SQLException("shared " + "z".repeat(5_000) + TAIL);
        var both = new SQLException("short", "23503", shared);
        both.setNextException(shared);

        var deduplicated = SqlLogSanitizer.sanitize(both);
        assertThat((Object) deduplicated.getNextException())
                .as("the shared cause must not be repeated as next")
                .isNull();
        assertThat(deduplicated.getCause()).isNotSameAs(shared);
    }
}
