package com.campus.library.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.campus.library.entity.ClockSetting;
import org.apache.ibatis.annotations.Options;
import org.apache.ibatis.annotations.Select;

public interface ClockSettingMapper extends BaseMapper<ClockSetting> {

    @Select("SELECT * FROM clock_setting WHERE singleton_id = 1 FOR UPDATE")
    @Options(flushCache = Options.FlushCachePolicy.TRUE)
    ClockSetting selectCurrentForUpdate();
}