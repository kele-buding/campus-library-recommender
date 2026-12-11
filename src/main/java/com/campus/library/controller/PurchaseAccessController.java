package com.campus.library.controller;

import com.campus.library.security.RequireAction;
import com.campus.library.service.AuthService;
import com.campus.library.service.PurchaseSuggestionService;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/purchase")
public class PurchaseAccessController {

    private final PurchaseSuggestionService purchaseSuggestions;

    public PurchaseAccessController(PurchaseSuggestionService purchaseSuggestions) {
        this.purchaseSuggestions = purchaseSuggestions;
    }

    @GetMapping("/suggestions")
    @RequireAction(AuthService.Action.VIEW_PURCHASE)
    public PurchaseSuggestionService.SuggestionList listPurchaseSuggestions() {
        return purchaseSuggestions.listSuggestions();
    }
}
