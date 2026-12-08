package com.smartticket.kb.dto;

import com.smartticket.kb.rag.KbSearchResult;

import java.util.List;

/** 搜尋回應（architecture.md 9.2）：依 score 由高到低排列。 */
public record KbSearchResponse(List<KbSearchResult> results) {
}
