package com.campus.library.controller;

import com.campus.library.dto.BookRegisterRequest;
import com.campus.library.security.AuthInterceptor;
import com.campus.library.security.RequireAction;
import com.campus.library.service.AuthService;
import com.campus.library.service.CatalogService;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import java.util.Map;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/**
 * DU-02 馆藏查询与新书登记 REST 接口（INT-02 query_catalog / register_book）。
 *
 * GET  /api/books   学生、图书馆管理员均可查询
 * POST /api/books   仅图书馆管理员可登记，返回 book_id / available_count / version
 */
@RestController
@RequestMapping("/api/books")
public class CatalogController {

    private final CatalogService catalogService;

    public CatalogController(CatalogService catalogService) {
        this.catalogService = catalogService;
    }

    @GetMapping
    @RequireAction(AuthService.Action.CATALOG_QUERY)
    public Map<String, Object> queryCatalog(
            @RequestParam(required = false) String keyword,
            @RequestParam(required = false) String category,
            @RequestParam(required = false) Integer page,
            @RequestParam(name = "size", required = false) Integer size,
            @RequestParam(name = "page_size", required = false) Integer pageSize
    ) {
        // 前端历史写法使用 size；详细设计使用 page_size，两者都接受，size 优先。
        Integer effectiveSize = size != null ? size : pageSize;
        return catalogService.queryCatalog(keyword, category, page, effectiveSize);
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    @RequireAction(AuthService.Action.BOOK_REGISTER)
    public Map<String, Object> registerBook(
            @Valid @RequestBody BookRegisterRequest req,
            HttpServletRequest request
    ) {
        return catalogService.registerBook(AuthInterceptor.currentContext(request), req);
    }
}
