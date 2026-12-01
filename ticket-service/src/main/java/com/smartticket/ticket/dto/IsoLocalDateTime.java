package com.smartticket.ticket.dto;

import jakarta.validation.Constraint;
import jakarta.validation.Payload;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/** 字串須可由 {@link LocalDateTimeText} 解析；null 視為通過，必填另以 {@code @NotNull} 表示。 */
@Documented
@Constraint(validatedBy = IsoLocalDateTimeValidator.class)
@Target({ElementType.FIELD, ElementType.PARAMETER})
@Retention(RetentionPolicy.RUNTIME)
public @interface IsoLocalDateTime {

    String message() default LocalDateTimeText.FORMAT_MESSAGE;

    Class<?>[] groups() default {};

    Class<? extends Payload>[] payload() default {};
}
