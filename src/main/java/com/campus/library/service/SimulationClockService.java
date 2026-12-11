package com.campus.library.service;

import com.campus.library.entity.ClockSetting;
import com.campus.library.mapper.ClockSettingMapper;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDate;

@Service
public class SimulationClockService {

    private final ClockSettingMapper clockSettingMapper;

    public SimulationClockService(ClockSettingMapper clockSettingMapper) {
        this.clockSettingMapper = clockSettingMapper;
    }

    // 查询当前模拟日期
    public ClockSetting getCurrentClock() {
        return clockSettingMapper.selectById((short) 1);
    }

    @Transactional
    public ClockSetting getClockForUpdate() {
        return clockSettingMapper.selectCurrentForUpdate();
    }

    // 修改模拟日期
    @Transactional
    public ClockSetting setClock(LocalDate simDate) {
        ClockSetting clock = clockSettingMapper.selectCurrentForUpdate();

        if (clock == null) {
            throw new IllegalStateException("模拟时钟尚未初始化");
        }

        clock.setSimDate(simDate);
        clock.setClockVersion(clock.getClockVersion() + 1);

        clockSettingMapper.updateById(clock);

        return clock;
    }
}