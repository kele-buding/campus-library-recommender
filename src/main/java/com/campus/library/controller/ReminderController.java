package com.campus.library.controller;

import com.campus.library.security.RequireAction;
import com.campus.library.security.ServiceCallback;
import com.campus.library.service.AuthService;
import com.campus.library.service.ReminderService;
import com.campus.library.service.ReminderService.Candidates;
import com.campus.library.service.ReminderService.Marks;
import com.campus.library.service.ReminderService.Result;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
public class ReminderController {

    private final ReminderService reminders;

    public ReminderController(ReminderService reminders) {
        this.reminders = reminders;
    }

    @PostMapping("/api/admin/reminders/trigger")
    @RequireAction(AuthService.Action.MANAGE_CLOCK)
    public Result trigger() {
        return reminders.triggerManual();
    }

    @GetMapping("/api/internal/reminders/candidates")
    @ServiceCallback
    public Candidates getCandidates(@RequestParam(defaultValue = "timer") String source) {
        return reminders.callbackCandidates(source);
    }

    @PostMapping("/api/internal/reminders/marks")
    @ServiceCallback
    public Result applyMarks(@RequestBody Marks marks) {
        return reminders.applyMarks(marks);
    }
}
