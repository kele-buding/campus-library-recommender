package com.campus.library.controller;

import com.campus.library.dto.ClockChangeRequest;
import com.campus.library.security.AuthInterceptor;
import com.campus.library.security.RequireAction;
import com.campus.library.service.AuthService;
import com.campus.library.service.ClockService;
import com.campus.library.service.ClockService.ClockSnapshot;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/admin/clock")
@RequireAction(AuthService.Action.MANAGE_CLOCK)
public class ClockController {

    private final ClockService clockService;

    public ClockController(ClockService clockService) {
        this.clockService = clockService;
    }

    @GetMapping
    public ClockSnapshot readClock() {
        return clockService.readClock();
    }

    @PutMapping
    public ClockSnapshot setClock(@RequestBody ClockChangeRequest change, HttpServletRequest request) {
        return clockService.setClock(AuthInterceptor.currentContext(request), change.parseDate());
    }
}
