package com.campus.library.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.campus.library.entity.PurchaseResult;
import java.time.OffsetDateTime;
import java.util.List;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

public interface PurchaseResultMapper extends BaseMapper<PurchaseResult> {

    String CURRENT_SUGGESTIONS = """
            SELECT b.book_id, b.title, b.version, b.available_count,
                   (SELECT COUNT(DISTINCT r.student_id) FROM reservation r
                      WHERE r.book_id = b.book_id AND r.cancelled_at IS NULL) AS reservation_count,
                   p.suggested_qty, p.computed_at
              FROM book b
              LEFT JOIN purchase_result p ON p.book_id = b.book_id AND p.version = b.version
                   AND p.mock_mode = #{mockMode}
            """;

    @Select(CURRENT_SUGGESTIONS + "ORDER BY b.book_id")
    List<CurrentSuggestion> listCurrentSuggestions(@Param("mockMode") boolean mockMode);

    @Select(CURRENT_SUGGESTIONS + "WHERE b.book_id = #{bookId}")
    CurrentSuggestion findCurrentSuggestion(@Param("bookId") long bookId, @Param("mockMode") boolean mockMode);

    record CurrentSuggestion(long bookId, String title, long version, int availableCount,
                             long reservationCount, Integer suggestedQty, OffsetDateTime computedAt) {}
}
