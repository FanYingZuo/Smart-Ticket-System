package com.smartticket.ticket.dto;

import jakarta.validation.ConstraintValidator;
import jakarta.validation.ConstraintValidatorContext;

public class IsoLocalDateTimeValidator implements ConstraintValidator<IsoLocalDateTime, String> {

    @Override
    public boolean isValid(String value, ConstraintValidatorContext context) {
        return value == null || LocalDateTimeText.parse(value).isPresent();
    }
}
