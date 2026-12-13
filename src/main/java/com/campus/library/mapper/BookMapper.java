package com.campus.library.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.campus.library.entity.Book;
import java.util.List;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

public interface BookMapper extends BaseMapper<Book> {

    /**
     * DU-02 馆藏检索：按分类精确过滤、按书名关键词包含匹配，最后按 book_id 升序分页。
     *
     * 关键词使用 POSITION(LOWER(:kw) IN LOWER(title))，避免 LIKE 的 % / _ 通配符转义问题；
     * LIMIT / OFFSET 在 PostgreSQL 与 H2 中语义一致。
     */
    @Select("<script>"
            + "SELECT * FROM book"
            + "<where>"
            + "  <if test='keyword != null'> AND POSITION(LOWER(#{keyword}) IN LOWER(title)) &gt; 0</if>"
            + "  <if test='category != null'> AND LOWER(category) = LOWER(#{category})</if>"
            + "</where>"
            + " ORDER BY book_id ASC LIMIT #{limit} OFFSET #{offset}"
            + "</script>")
    List<Book> searchCatalog(
            @Param("keyword") String keyword,
            @Param("category") String category,
            @Param("limit") int limit,
            @Param("offset") long offset
    );

    /**
     * DU-02 馆藏检索总数，与 {@link #searchCatalog} 使用完全相同的过滤条件。
     */
    @Select("<script>"
            + "SELECT COUNT(*) FROM book"
            + "<where>"
            + "  <if test='keyword != null'> AND POSITION(LOWER(#{keyword}) IN LOWER(title)) &gt; 0</if>"
            + "  <if test='category != null'> AND LOWER(category) = LOWER(#{category})</if>"
            + "</where>"
            + "</script>")
    long countCatalog(@Param("keyword") String keyword, @Param("category") String category);

    /**
     * 按 book_id 加排他行锁（PostgreSQL 与 H2 均原生支持），用于借还与预约事务串行化。
     */
    @Select("SELECT * FROM book WHERE book_id = #{bookId} FOR UPDATE")
    Book selectByIdForUpdate(@Param("bookId") Long bookId);

    @Update("UPDATE book SET cover_asset_id = #{assetId} WHERE book_id = #{bookId}")
    void updateCover(@Param("bookId") Long bookId, @Param("assetId") Long assetId);

    /**
     * 条件扣减可借库存并递增书目版本，数据库层二次防止库存为负。
     */
    @Update("UPDATE book SET available_count = available_count - 1, version = version + 1 "
            + "WHERE book_id = #{bookId} AND available_count > 0")
    int decrementAvailableAndBumpVersion(@Param("bookId") Long bookId);

    /**
     * 归还恢复可借库存并递增书目版本，确保不超过馆藏总数。
     */
    @Update("UPDATE book SET available_count = available_count + 1, version = version + 1 "
            + "WHERE book_id = #{bookId} AND available_count < total_count")
    int incrementAvailableAndBumpVersion(@Param("bookId") Long bookId);

    /**
     * 仅递增书目版本（用于有效预约新增/取消，库存保持不变）。
     */
    @Update("UPDATE book SET version = version + 1 WHERE book_id = #{bookId}")
    int bumpVersionOnly(@Param("bookId") Long bookId);
}
