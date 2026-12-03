package com.campus.library.dto;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.util.UUID;

/**
 * DU-02 新书登记输入（INT-02 register_book）。
 *
 * 只接收馆藏总册数 total_count：初始可借数量由服务端一次性赋值为 total_count，
 * 页面或接口均不提供手改可借量的字段（详设 4.2、4.7）。
 * requestId 为可选幂等键；页面每次登记会生成新的 UUID，重复提交同一键时复用首次回执。
 */
public record BookRegisterRequest(
        @NotBlank(message = "title 不能为空")
        @Size(max = 200, message = "title 长度不能超过 200")
        String title,

        @NotBlank(message = "category 不能为空")
        @Size(max = 64, message = "category 长度不能超过 64")
        String category,

        @NotNull(message = "totalCount 不能为空")
        @Min(value = 0, message = "totalCount 须为非负整数")
        @Max(value = 100000, message = "totalCount 不能超过 100000")
        Integer totalCount,

        UUID requestId
) {
}
