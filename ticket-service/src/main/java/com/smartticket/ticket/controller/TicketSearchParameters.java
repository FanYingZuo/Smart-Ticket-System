package com.smartticket.ticket.controller;

import com.smartticket.ticket.entity.Priority;
import com.smartticket.ticket.entity.TicketStatus;
import com.smartticket.ticket.exception.BusinessException;
import com.smartticket.ticket.exception.ErrorCode;
import com.smartticket.ticket.service.TicketSearchCriteria;
import com.smartticket.ticket.service.TicketSortField;
import org.springframework.data.domain.Sort;
import org.springframework.util.MultiValueMap;

import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * 解析工單清單的查詢參數（architecture.md 9.1），做法同 {@link WorkClosureSearchParameters}：
 * 不合法的參數一次全部回報（400 VALIDATION_FAILED），訊息不含輸入值；同一參數重複出現視為不合法；
 * 未列出的參數忽略。權限檢查須在呼叫 {@link #parse} 之前完成。
 */
final class TicketSearchParameters {

    private static final int DEFAULT_SIZE = 20;
    private static final int MAX_SIZE = 100;

    private static final String SORT_MESSAGE = "格式須為 欄位[,asc|desc]，欄位限 "
            + Arrays.stream(TicketSortField.values())
                    .map(TicketSortField::property)
                    .collect(Collectors.joining("、"));

    private TicketSearchParameters() {
    }

    /** sort 參數指定的欄位名稱，供權限檢查使用；不驗證是否合法。 */
    static List<String> sortFields(MultiValueMap<String, String> parameters) {
        return parameters.getOrDefault("sort", List.of()).stream()
                .map(value -> value.split(",", -1)[0])
                .toList();
    }

    static TicketSearchCriteria parse(MultiValueMap<String, String> parameters) {
        Map<String, String> errors = new LinkedHashMap<>();
        TicketStatus status = parseValue(parameters, "status", errors,
                text -> parseEnum(TicketStatus.values(), text), "須為 " + names(TicketStatus.values()));
        Priority priority = parseValue(parameters, "priority", errors,
                text -> parseEnum(Priority.values(), text), "須為 " + names(Priority.values()));
        String assignedTeam = parseValue(parameters, "assignedTeam", errors,
                text -> Optional.of(text).filter(value -> !value.isBlank()), "不可為空白");
        Long assigneeId = parseValue(parameters, "assigneeId", errors,
                TicketSearchParameters::parsePositiveLong, "須為正整數");
        Boolean needsEscalation = parseBoolean(parameters, "needsEscalation", errors);
        Boolean securityIncident = parseBoolean(parameters, "securityIncident", errors);
        Integer requestedSize = parseValue(parameters, "size", errors,
                text -> parseInt(text, 1, MAX_SIZE), "須為 1 到 " + MAX_SIZE + " 的整數");
        int size = requestedSize == null ? DEFAULT_SIZE : requestedSize;
        // 資料庫查詢的起始位置（page * size）是 int，頁碼上限依每頁筆數而定
        Integer page = parseValue(parameters, "page", errors,
                text -> parseInt(text, 0, Integer.MAX_VALUE / size), "須為從 0 起算且未超出範圍的整數");

        // 未帶 sort 時依建單時間由新到舊
        SortOrder defaultOrder = new SortOrder(TicketSortField.CREATED_AT, Sort.Direction.DESC);
        SortOrder order = parseValue(parameters, "sort", errors, TicketSearchParameters::parseSort, SORT_MESSAGE);
        if (order == null) {
            order = defaultOrder;
        }

        if (!errors.isEmpty()) {
            throw new BusinessException(ErrorCode.VALIDATION_FAILED, "查詢參數驗證失敗", errors);
        }
        return new TicketSearchCriteria(status, priority, assignedTeam, assigneeId, needsEscalation,
                securityIncident, order.field(), order.direction(), page == null ? 0 : page, size);
    }

    private record SortOrder(TicketSortField field, Sort.Direction direction) {
    }

    /** 參數未提供時回傳 null；重複提供或不合法時記錄錯誤並回傳 null，讓其餘參數能繼續檢查。 */
    private static <T> T parseValue(MultiValueMap<String, String> parameters, String name,
                                    Map<String, String> errors, Function<String, Optional<T>> parser,
                                    String message) {
        List<String> values = parameters.get(name);
        if (values == null || values.isEmpty()) {
            return null;
        }
        if (values.size() > 1) {
            errors.put(name, "只能提供一次");
            return null;
        }
        Optional<T> value = parser.apply(values.get(0));
        if (value.isEmpty()) {
            errors.put(name, message);
        }
        return value.orElse(null);
    }

    private static Boolean parseBoolean(MultiValueMap<String, String> parameters, String name,
                                        Map<String, String> errors) {
        return parseValue(parameters, name, errors,
                text -> text.equals("true") || text.equals("false")
                        ? Optional.of(Boolean.valueOf(text))
                        : Optional.empty(),
                "須為 true 或 false");
    }

    private static <E extends Enum<E>> Optional<E> parseEnum(E[] values, String text) {
        return Arrays.stream(values).filter(value -> value.name().equals(text)).findFirst();
    }

    private static String names(Enum<?>[] values) {
        return Arrays.stream(values).map(Enum::name).collect(Collectors.joining("、"));
    }

    private static Optional<Integer> parseInt(String text, int min, int max) {
        try {
            int value = Integer.parseInt(text);
            return value >= min && value <= max ? Optional.of(value) : Optional.empty();
        } catch (NumberFormatException e) {
            return Optional.empty();
        }
    }

    private static Optional<Long> parsePositiveLong(String text) {
        try {
            long value = Long.parseLong(text);
            return value > 0 ? Optional.of(value) : Optional.empty();
        } catch (NumberFormatException e) {
            return Optional.empty();
        }
    }

    /** 只指定欄位時為遞增。 */
    private static Optional<SortOrder> parseSort(String text) {
        String[] parts = text.split(",", -1);
        if (parts.length > 2) {
            return Optional.empty();
        }
        Optional<Sort.Direction> direction = parts.length == 1
                ? Optional.of(Sort.Direction.ASC)
                : Sort.Direction.fromOptionalString(parts[1]);
        return TicketSortField.fromProperty(parts[0])
                .flatMap(field -> direction.map(value -> new SortOrder(field, value)));
    }
}
