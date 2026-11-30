package com.smartticket.ticket.exception;

import org.hibernate.JDBCException;
import org.hibernate.dialect.MySQLDialect;
import org.hibernate.exception.internal.SQLStateConversionDelegate;
import org.hibernate.exception.internal.StandardSQLExceptionConverter;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.dao.CannotAcquireLockException;
import org.springframework.dao.DataAccessException;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.dao.IncorrectResultSizeDataAccessException;
import org.springframework.dao.OptimisticLockingFailureException;
import org.springframework.dao.PessimisticLockingFailureException;
import org.springframework.orm.ObjectOptimisticLockingFailureException;
import org.springframework.orm.jpa.vendor.HibernateJpaDialect;
import org.springframework.web.method.annotation.ExceptionHandlerMethodResolver;

import java.sql.SQLException;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

/** 哪些例外會轉成 CONCURRENT_MODIFICATION（architecture.md 9.3）。 */
class ConcurrencyExceptionMappingTest {

    private final ExceptionHandlerMethodResolver resolver =
            new ExceptionHandlerMethodResolver(ApiExceptionHandler.class);

    static Stream<Throwable> concurrencyFailures() {
        return Stream.of(
                new OptimisticLockingFailureException("x"),
                new ObjectOptimisticLockingFailureException("Ticket", 1L),
                new PessimisticLockingFailureException("x"),
                new CannotAcquireLockException("x"));
    }

    @ParameterizedTest
    @MethodSource("concurrencyFailures")
    void concurrencyFailure_isMappedToConflict(Throwable failure) {
        assertThat(resolver.resolveMethodByThrowable(failure))
                .isNotNull()
                .extracting("name").isEqualTo("handleConcurrentModification");
    }

    static Stream<Throwable> otherFailures() {
        return Stream.of(
                new DataIntegrityViolationException("x"),
                new IncorrectResultSizeDataAccessException(1, 2),
                new IllegalStateException("x"),
                new DataAccessException("x") {
                });
    }

    @ParameterizedTest
    @MethodSource("otherFailures")
    void otherFailure_isNotHandled(Throwable failure) {
        assertThat(resolver.resolveMethodByThrowable(failure)).isNull();
    }

    /**
     * MySQL 的鎖錯誤經 Hibernate 的 MySQL dialect 與 Spring 的轉換後，落在會被處理的例外類型。
     * 錯誤碼：1213 deadlock、1205 鎖等待逾時、3572 NOWAIT 取鎖失敗。
     * SQLState 同時列出伺服器（HY000）與用戶端可能回報的寫法。
     * 此處只驗證例外轉換，不連線 MySQL。
     */
    @ParameterizedTest(name = "MySQL {0}（SQLState {1}）")
    @CsvSource({"1213, 40001", "1205, 40001", "1205, HY000", "1205, 41000", "3572, HY000"})
    void mysqlLockError_isTranslatedToHandledType(int errorCode, String sqlState) {
        DataAccessException translated = translateMySqlError(errorCode, sqlState);

        assertThat(translated).isInstanceOf(PessimisticLockingFailureException.class);
        assertThat(resolver.resolveMethodByThrowable(translated)).isNotNull();
    }

    /** 1062 重複鍵、1452 外鍵違反：約束違反不是併發衝突。 */
    @ParameterizedTest(name = "MySQL {0}")
    @ValueSource(ints = {1062, 1452})
    void mysqlConstraintViolation_isNotHandled(int errorCode) {
        DataAccessException translated = translateMySqlError(errorCode, "23000");

        assertThat(translated).isInstanceOf(DataIntegrityViolationException.class);
        assertThat(resolver.resolveMethodByThrowable(translated)).isNull();
    }

    private static DataAccessException translateMySqlError(int errorCode, String sqlState) {
        MySQLDialect dialect = new MySQLDialect();
        StandardSQLExceptionConverter converter = new StandardSQLExceptionConverter(
                dialect.buildSQLExceptionConversionDelegate(),
                new SQLStateConversionDelegate(dialect::getViolatedConstraintNameExtractor));
        JDBCException hibernateException =
                converter.convert(new SQLException("x", sqlState, errorCode), "x", "x");
        return new HibernateJpaDialect().translateExceptionIfPossible(hibernateException);
    }
}
