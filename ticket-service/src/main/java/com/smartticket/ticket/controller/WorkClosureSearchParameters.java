package com.smartticket.ticket.controller;

import com.smartticket.ticket.dto.LocalDateTimeText;
import com.smartticket.ticket.exception.BusinessException;
import com.smartticket.ticket.exception.ErrorCode;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.util.MultiValueMap;

import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * 解析臨時停班清單的查詢參數。自行解析而不用框架的 Pageable 綁定：後者遇到不合法的值會默默改用預設值，
 * 未知的排序欄位則到查詢時才變成 500。不合法的參數一次全部回報（400 VALIDATION_FAILED），訊息不含輸入值。
 * 同一參數重複出現視為不合法；未列出的參數忽略。
 */
record WorkClosureSearchParameters(
        LocalDateTime from, LocalDateTime to, boolean includeCancelled, Pageable pageable) {

    private static final int DEFAULT_SIZE = 20;
    private static final int MAX_SIZE = 100;

    private static final Set<String> SORTABLE_FIELDS =
            Set.of("id", "startsAt", "endsAt", "createdAt", "cancelledAt");

    private static final String SORT_MESSAGE =
            "格式須為 欄位[,asc|desc]，欄位限 id、startsAt、endsAt、createdAt、cancelledAt";

    static WorkClosureSearchParameters parse(MultiValueMap<String, String> parameters) {
        Map<String, String> errors = new LinkedHashMap<>();
        LocalDateTime from = parseTime(parameters, "from", errors);
        LocalDateTime to = parseTime(parameters, "to", errors);
        boolean includeCancelled = parseBoolean(parameters, "includeCancelled", errors);
        int size = parseInt(parameters, "size", DEFAULT_SIZE, 1, MAX_SIZE,
                "須為 1 到 " + MAX_SIZE + " 的整數", errors);
        // 資料庫查詢的起始位置（page * size）是 int，頁碼上限依每頁筆數而定
        int page = parseInt(parameters, "page", 0, 0, Integer.MAX_VALUE / size,
                "須為從 0 起算且未超出範圍的整數", errors);
        Sort sort = parseSort(parameters, errors);
        if (!errors.isEmpty()) {
            throw new BusinessException(ErrorCode.VALIDATION_FAILED, "查詢參數驗證失敗", errors);
        }
        return new WorkClosureSearchParameters(from, to, includeCancelled, PageRequest.of(page, size, sort));
    }

    /** 參數未提供時回傳空值；重複提供時記錄錯誤並回傳空值。 */
    private static Optional<String> single(MultiValueMap<String, String> parameters, String name,
                                           Map<String, String> errors) {
        List<String> values = parameters.get(name);
        if (values == null || values.isEmpty()) {
            return Optional.empty();
        }
        if (values.size() > 1) {
            errors.put(name, "只能提供一次");
            return Optional.empty();
        }
        return Optional.of(values.get(0));
    }

    private static LocalDateTime parseTime(MultiValueMap<String, String> parameters, String name,
                                           Map<String, String> errors) {
        Optional<String> text = single(parameters, name, errors);
        if (text.isEmpty()) {
            return null;
        }
        Optional<LocalDateTime> time = LocalDateTimeText.parse(text.get());
        if (time.isEmpty()) {
            errors.put(name, LocalDateTimeText.FORMAT_MESSAGE);
        }
        return time.orElse(null);
    }

    private static boolean parseBoolean(MultiValueMap<String, String> parameters, String name,
                                        Map<String, String> errors) {
        Optional<String> text = single(parameters, name, errors);
        if (text.isPresent() && !text.get().equals("true") && !text.get().equals("false")) {
            errors.put(name, "須為 true 或 false");
        }
        return text.map("true"::equals).orElse(false);
    }

    /** 不合法時記錄錯誤並回傳預設值，讓其餘參數能繼續檢查。 */
    private static int parseInt(MultiValueMap<String, String> parameters, String name, int defaultValue,
                                int min, int max, String message, Map<String, String> errors) {
        Optional<String> text = single(parameters, name, errors);
        if (text.isEmpty()) {
            return defaultValue;
        }
        try {
            int value = Integer.parseInt(text.get());
            if (value >= min && value <= max) {
                return value;
            }
        } catch (NumberFormatException e) {
            // 與超出範圍回報相同的訊息
        }
        errors.put(name, message);
        return defaultValue;
    }

    /** 預設依 startsAt 由新到舊；只指定欄位時為遞增。以 id 遞減作為次要排序，分頁結果才穩定。 */
    private static Sort parseSort(MultiValueMap<String, String> parameters, Map<String, String> errors) {
        Sort.Order order = Sort.Order.desc("startsAt");
        Optional<String> text = single(parameters, "sort", errors);
        if (text.isPresent()) {
            String[] parts = text.get().split(",", -1);
            Optional<Sort.Direction> direction = parts.length == 1
                    ? Optional.of(Sort.Direction.ASC)
                    : Sort.Direction.fromOptionalString(parts[1]);
            if (parts.length > 2 || !SORTABLE_FIELDS.contains(parts[0]) || direction.isEmpty()) {
                errors.put("sort", SORT_MESSAGE);
            } else {
                order = new Sort.Order(direction.get(), parts[0]);
            }
        }
        Sort sort = Sort.by(order);
        return order.getProperty().equals("id") ? sort : sort.and(Sort.by(Sort.Order.desc("id")));
    }
}
