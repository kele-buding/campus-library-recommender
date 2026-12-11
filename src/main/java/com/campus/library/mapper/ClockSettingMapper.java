package com.campus.library.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.campus.library.entity.ClockSetting;
import java.time.LocalDate;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

public interface ClockSettingMapper extends BaseMapper<ClockSetting> {

    @Insert("INSERT INTO clock_setting (singleton_id) VALUES (1) ON CONFLICT DO NOTHING")
    void ensureSingleton();

    @Select("SELECT * FROM clock_setting WHERE singleton_id = 1 FOR UPDATE")
    ClockSetting selectSingletonForUpdate();

    @Update("UPDATE clock_setting SET sim_date = #{simDate,jdbcType=DATE}, "
            + "clock_version = clock_version + 1 WHERE singleton_id = 1")
    void changeDate(@Param("simDate") LocalDate simDate);
}
