package com.campus.library.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.campus.library.dto.BookBorrowStat;
import com.campus.library.dto.BorrowPair;
import com.campus.library.entity.Loan;
import java.time.LocalDate;
import java.util.List;
import org.apache.ibatis.annotations.Options;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

public interface LoanMapper extends BaseMapper<Loan> {

    /**
     * DU-05 借阅榜：每条成功建立的 loan 计 1 次（归还不减），
     * 按借阅次数降序、book_id 升序取前 10 条。
     */
    @Select("SELECT b.book_id AS book_id, b.title AS title, b.available_count AS available_count, "
            + "COUNT(l.loan_id) AS borrow_count "
            + "FROM book b JOIN loan l ON l.book_id = b.book_id "
            + "GROUP BY b.book_id, b.title, b.available_count "
            + "HAVING COUNT(l.loan_id) > 0 "
            + "ORDER BY COUNT(l.loan_id) DESC, b.book_id ASC "
            + "LIMIT #{limit}")
    List<BookBorrowStat> selectBorrowRanking(@Param("limit") int limit);

    /**
     * DU-05 专业推荐：统计同专业学生（含本人）的累计成功借阅次数，
     * 只保留正次数书目，并排除本人当前在借（returned_on 为空）的书目。
     *
     * 允许候选可借数量为 0：库存过滤只由 DU-08 相似推荐执行（详设 7.7）。
     */
    @Select("SELECT b.book_id AS book_id, b.title AS title, b.available_count AS available_count, "
            + "COUNT(l.loan_id) AS borrow_count "
            + "FROM book b "
            + "JOIN loan l ON l.book_id = b.book_id "
            + "JOIN account a ON a.user_id = l.student_id "
            + "WHERE a.major_id = #{majorId} "
            + "AND NOT EXISTS ("
            + "  SELECT 1 FROM loan active "
            + "  WHERE active.book_id = b.book_id "
            + "    AND active.student_id = #{studentId} "
            + "    AND active.returned_on IS NULL"
            + ") "
            + "GROUP BY b.book_id, b.title, b.available_count "
            + "HAVING COUNT(l.loan_id) > 0 "
            + "ORDER BY COUNT(l.loan_id) DESC, b.book_id ASC")
    List<BookBorrowStat> selectMajorRecommendations(
            @Param("majorId") Long majorId,
            @Param("studentId") Long studentId
    );

    /**
     * DU-08 相似推荐：一次性取出去重后的全部「学生—书目」借阅关系，
     * 历史包含已归还与在借记录；同一学生重复借同一本只返回一行。
     */
    @Select("SELECT DISTINCT student_id, book_id FROM loan")
    List<BorrowPair> selectDistinctBorrowPairs();

    /**
     * 按 loan_id 加排他行锁并强制刷新一级缓存，确保读取到并发事务已提交的最新归还状态。
     */
    @Select("SELECT * FROM loan WHERE loan_id = #{loanId} FOR UPDATE")
    @Options(flushCache = Options.FlushCachePolicy.TRUE)
    Loan selectByIdForUpdate(@Param("loanId") Long loanId);

    @Select("SELECT loan_id, due_on FROM loan WHERE returned_on IS NULL ORDER BY loan_id")
    List<Loan> selectReminderCandidates();

    @Select("""
            <script>
            SELECT loan_id, due_on, returned_on FROM loan WHERE loan_id IN
            <foreach collection="loanIds" item="loanId" open="(" separator="," close=")">
                #{loanId}
            </foreach>
            ORDER BY loan_id FOR UPDATE
            </script>
            """)
    List<Loan> selectReminderLoansForUpdate(@Param("loanIds") List<Long> loanIds);

    /**
     * 原子条件归还：仅当 returned_on IS NULL 时更新，从数据库层彻底防止并发重复归还。
     */
    @Update("UPDATE loan SET returned_on = #{returnedOn} WHERE loan_id = #{loanId} AND returned_on IS NULL")
    int markReturnedIfActive(@Param("loanId") Long loanId, @Param("returnedOn") LocalDate returnedOn);
}
