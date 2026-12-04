package com.campus.library.dto;

import com.campus.library.exception.ApiException;
import com.fasterxml.jackson.annotation.JsonAlias;
import com.fasterxml.jackson.annotation.JsonProperty;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import org.springframework.http.HttpStatus;

public record ClockChangeRequest(
        @JsonProperty(value = "sim_date", required = true) @JsonAlias("simDate") String simDate
) {
    public LocalDate parseDate() {
        if (simDate == null) {
            return null;
        }
        if (simDate.matches("[0-9]{4}-[0-9]{2}-[0-9]{2}") && !simDate.startsWith("0000-")) {
            try {
                return LocalDate.parse(simDate);
            } catch (DateTimeParseException ignored) {
                // 日期格式正确但日历值非法时，返回与其他无效输入相同的错误。
            }
        }
        throw new ApiException(HttpStatus.BAD_REQUEST, "INVALID_ARGUMENT", "sim_date 必须是有效的 YYYY-MM-DD 日期或 null");
    }
}
