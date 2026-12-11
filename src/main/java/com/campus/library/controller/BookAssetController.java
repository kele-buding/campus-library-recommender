package com.campus.library.controller;

import com.campus.library.security.AuthInterceptor;
import com.campus.library.security.RequireAction;
import com.campus.library.service.AuthService;
import com.campus.library.service.BookAssetService;
import jakarta.servlet.http.HttpServletRequest;
import java.util.List;
import java.util.Map;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

@RestController
@RequestMapping("/api/books/{bookId}/assets")
public class BookAssetController {

    private final BookAssetService assets;

    public BookAssetController(BookAssetService assets) {
        this.assets = assets;
    }

    @PostMapping(consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    @ResponseStatus(HttpStatus.CREATED)
    @RequireAction(AuthService.Action.MANAGE_BOOK_ASSETS)
    public BookAssetService.AssetView upload(
            @PathVariable long bookId, @RequestParam String kind, @RequestParam MultipartFile file,
            HttpServletRequest request
    ) {
        return assets.upload(bookId, kind, file, AuthInterceptor.currentContext(request));
    }

    @GetMapping
    @RequireAction(AuthService.Action.CATALOG_QUERY)
    public Map<String, List<BookAssetService.AssetView>> list(@PathVariable long bookId) {
        return Map.of("items", assets.list(bookId));
    }

    @GetMapping("/{assetId}/access")
    @RequireAction(AuthService.Action.CATALOG_QUERY)
    public BookAssetService.AssetAccess access(@PathVariable long bookId, @PathVariable long assetId) {
        return assets.access(bookId, assetId);
    }

    @DeleteMapping("/{assetId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @RequireAction(AuthService.Action.MANAGE_BOOK_ASSETS)
    public void delete(@PathVariable long bookId, @PathVariable long assetId, HttpServletRequest request) {
        assets.delete(bookId, assetId, AuthInterceptor.currentContext(request));
    }
}
