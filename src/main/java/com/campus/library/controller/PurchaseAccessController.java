package com.campus.library.controller;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.campus.library.entity.Book;
import com.campus.library.entity.PurchaseResult;
import com.campus.library.mapper.BookMapper;
import com.campus.library.mapper.PurchaseResultMapper;
import com.campus.library.security.RequireAction;
import com.campus.library.service.AuthService;
import com.campus.library.service.PurchaseSuggestionService;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/purchase")
public class PurchaseAccessController {

    private final BookMapper bookMapper;
    private final PurchaseResultMapper purchaseResultMapper;
    private final PurchaseSuggestionService purchaseSuggestionService;

    public PurchaseAccessController(
            BookMapper bookMapper,
            PurchaseResultMapper purchaseResultMapper,
            PurchaseSuggestionService purchaseSuggestionService) {
        this.bookMapper = bookMapper;
        this.purchaseResultMapper = purchaseResultMapper;
        this.purchaseSuggestionService = purchaseSuggestionService;
    }

    @GetMapping("/suggestions")
    @RequireAction(AuthService.Action.VIEW_PURCHASE)
    public Map<String, Object> listPurchaseSuggestions() {

        List<Book> books = bookMapper.selectList(null);
        List<Map<String, Object>> items = new ArrayList<>();

        boolean unavailable = false;
        boolean pendingSync = false;

        for (Book book : books) {

            String refreshStatus =
                    purchaseSuggestionService.refreshBookSuggestion(
                            book.getBookId());

            if ("unavailable".equals(refreshStatus)) {
                unavailable = true;
                continue;
            }

            if ("pending_sync".equals(refreshStatus)) {
                pendingSync = true;
                continue;
            }

            PurchaseResult result =
                    purchaseResultMapper.selectById(book.getBookId());

            if (result == null
                    || !Objects.equals(result.getVersion(), book.getVersion())) {
                pendingSync = true;
                continue;
            }

            Map<String, Object> item = new LinkedHashMap<>();
            item.put("bookId", book.getBookId());
            item.put("title", book.getTitle());
            item.put("version", result.getVersion());
            item.put("suggestedQty", result.getSuggestedQty());
            item.put("computedAt", result.getComputedAt());

            items.add(item);
        }

        String status = unavailable
                ? "unavailable"
                : pendingSync ? "pending_sync" : "available";

        Map<String, Object> response = new LinkedHashMap<>();
        response.put("status", status);
        response.put("items", items);

        return response;
    }
}