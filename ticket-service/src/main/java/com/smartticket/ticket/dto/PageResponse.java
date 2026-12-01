package com.smartticket.ticket.dto;

import org.springframework.data.domain.Page;

import java.util.List;
import java.util.function.Function;

/**
 * 清單端點的分頁回應。
 *
 * @param page          頁碼，從 0 起算
 * @param size          每頁筆數上限
 * @param totalElements 符合條件的總筆數
 * @param totalPages    總頁數
 */
public record PageResponse<T>(List<T> content, int page, int size, long totalElements, int totalPages) {

    public static <E, T> PageResponse<T> from(Page<E> page, Function<E, T> mapper) {
        return new PageResponse<>(
                page.getContent().stream().map(mapper).toList(),
                page.getNumber(),
                page.getSize(),
                page.getTotalElements(),
                page.getTotalPages());
    }
}
