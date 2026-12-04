package com.campus.library.dto;

/**
 * 去重后的「学生—书目」借阅关系投影（DU-08 相似推荐使用）。
 *
 * 同一学生对同一书目的多次借阅在 SQL 层已 DISTINCT，避免影响历史交集大小。
 */
public class BorrowPair {

    private Long studentId;
    private Long bookId;

    public Long getStudentId() {
        return studentId;
    }

    public void setStudentId(Long studentId) {
        this.studentId = studentId;
    }

    public Long getBookId() {
        return bookId;
    }

    public void setBookId(Long bookId) {
        this.bookId = bookId;
    }
}
