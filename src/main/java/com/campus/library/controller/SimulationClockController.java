package com.campus.library.controller;

import com.campus.library.entity.ClockSetting;
import com.campus.library.security.RequireAction;
import com.campus.library.service.AuthService;
import com.campus.library.service.SimulationClockService;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.web.bind.annotation.*;

import java.time.LocalDate;

@RestController
@RequestMapping("/api/clock")
public class SimulationClockController {

    private final SimulationClockService simulationClockService;

    public SimulationClockController(SimulationClockService simulationClockService) {
        this.simulationClockService = simulationClockService;
    }

    // 查询当前模拟日期
    @GetMapping
    public ClockSetting getCurrentClock() {
        return simulationClockService.getCurrentClock();
    }

    // 修改模拟日期：仅图书馆管理员可以操作
    @PutMapping
    @RequireAction(AuthService.Action.MANAGE_CLOCK)
    public ClockSetting setClock(
            @RequestParam
            @DateTimeFormat(iso = DateTimeFormat.ISO.DATE)
            LocalDate simDate) {

        return simulationClockService.setClock(simDate);
    }
}