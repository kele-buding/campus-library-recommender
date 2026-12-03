package com.campus.library.dto;

/**
 * DU-05 借阅统计投影：借阅榜与专业推荐共用的书目借阅次数视图。
 *
 * 字段由 {@code BookMapper} / {@code LoanMapper} 的聚合 SQL 直接映射，
 * 不使用任何可被手工修改的次数副本（详设 7.9）。
 */
public class BookBorrowStat {

    private Long bookId;
    private String title;
    private Integer availableCount;
    private Long borrowCount;

    public Long getBookId() {
        return bookId;
    }

    public void setBookId(Long bookId) {
        this.bookId = bookId;
    }

    public String getTitle() {
        return title;
    }

    public void setTitle(String title) {
        this.title = title;
    }

    public Integer getAvailableCount() {
        return availableCount;
    }

    public void setAvailableCount(Integer availableCount) {
        this.availableCount = availableCount;
    }

    public Long getBorrowCount() {
        return borrowCount;
    }

    public void setBorrowCount(Long borrowCount) {
        this.borrowCount = borrowCount;
    }
}
