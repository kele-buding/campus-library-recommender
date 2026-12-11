package com.campus.library.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.campus.library.entity.Reminder;
import java.time.LocalDate;
import java.util.List;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Update;

public interface ReminderMapper extends BaseMapper<Reminder> {

    @Insert("""
            <script>
            INSERT INTO reminder (loan_id, marked_on, clock_version)
            SELECT loan.loan_id, #{today,jdbcType=DATE}, #{clockVersion,jdbcType=BIGINT}
            FROM loan
            WHERE loan.loan_id IN
            <foreach collection="loanIds" item="loanId" open="(" separator="," close=")">
                #{loanId}
            </foreach>
            AND NOT EXISTS (SELECT 1 FROM reminder WHERE reminder.loan_id = loan.loan_id)
            </script>
            """)
    void insertMissing(@Param("loanIds") List<Long> loanIds, @Param("today") LocalDate today,
                       @Param("clockVersion") long clockVersion);

    @Update("""
            <script>
            UPDATE reminder SET marked_on = #{today,jdbcType=DATE}, clock_version = #{clockVersion}
            WHERE loan_id IN
            <foreach collection="loanIds" item="loanId" open="(" separator="," close=")">
                #{loanId}
            </foreach>
            AND (marked_on != #{today,jdbcType=DATE} OR clock_version != #{clockVersion})
            </script>
            """)
    void updateChanged(@Param("loanIds") List<Long> loanIds, @Param("today") LocalDate today,
                       @Param("clockVersion") long clockVersion);
}
