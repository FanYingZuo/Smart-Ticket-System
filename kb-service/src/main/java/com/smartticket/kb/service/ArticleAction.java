package com.smartticket.kb.service;

/** 文章操作的權限類別（architecture.md 4.1「角色與權限對照」）。 */
public enum ArticleAction {
    READ,
    WRITE,
    DELETE,
    /** 向量索引補建（architecture.md 5.1），限 ADMIN */
    REINDEX
}
