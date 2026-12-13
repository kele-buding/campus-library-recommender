package com.campus.library.service;

import com.campus.library.config.AppProperties;
import com.campus.library.entity.ClockSetting;
import com.campus.library.mapper.ClockSettingMapper;
import com.fasterxml.jackson.annotation.JsonProperty;
import java.time.LocalDate;
import java.time.ZoneId;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** DU-07 统一业务日期和对应的时钟版本。 */
@Service
public class ClockService {

    private static final short SINGLETON_ID = 1;
    private static final long INITIAL_VERSION = 1L;
    private static final ZoneId SHANGHAI = ZoneId.of("Asia/Shanghai");

    private final ClockSettingMapper clockSettingMapper;
    private final AppProperties appProperties;
    private final AuthService authService;

    public ClockService(ClockSettingMapper clockSettingMapper, AppProperties appProperties, AuthService authService) {
        this.clockSettingMapper = clockSettingMapper;
        this.appProperties = appProperties;
        this.authService = authService;
    }

    public ClockSnapshot readClock() {
        return snapshotOf(clockSettingMapper.selectById(SINGLETON_ID));
    }

    /** 在回写事务结束前阻止模拟日期切换。 */
    ClockSnapshot lockClock() {
        clockSettingMapper.ensureSingleton();
        return snapshotOf(clockSettingMapper.selectSingletonForUpdate());
    }

    private ClockSnapshot snapshotOf(ClockSetting setting) {
        LocalDate simDate = setting == null ? null : setting.getSimDate();
        LocalDate today = appProperties.isExperimentalClockEnabled() && simDate != null
                ? simDate : LocalDate.now(SHANGHAI);
        long version = setting == null ? INITIAL_VERSION : setting.getClockVersion();
        return new ClockSnapshot(today, version);
    }

    @Transactional
    public ClockSnapshot setClock(AuthService.AuthContext actor, LocalDate simDate) {
        clockSettingMapper.ensureSingleton();
        clockSettingMapper.changeDate(simDate);
        authService.recordAudit(actor.actorId(), "set_clock", "clock", "success");
        return readClock();
    }

    public record ClockSnapshot(LocalDate today, @JsonProperty("clock_version") long clockVersion) {
    }
}
