package com.campus.library.service;

import com.campus.library.dto.BookRegisterRequest;
import com.campus.library.entity.Account;
import com.campus.library.entity.Book;
import com.campus.library.exception.ApiException;
import com.campus.library.mapper.BookMapper;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * DU-02 馆藏查询与新书登记（MOD-02 / INT-02）。
 *
 * 设计要点：
 * 1. 查询先校验页码与页大小，再按关键词/分类过滤并按 book_id 升序稳定分页；
 *    默认每页 20 条，请求超过 50 条时按上限 50 截断。
 * 2. 登记只接收馆藏总册数，初始 available_count = total_count、version = 1；
 *    不提供任何手改已登记书目可借量的入口。
 * 3. 封面访问通过 {@link AssetUrlSigner} 扩展点接入 DU-09：无实现、无封面或签发失败
 *    都只返回占位标识，绝不让单张封面异常阻塞整个馆藏列表（C-W2-2）。
 */
@Service
public class CatalogService {

    private static final Logger log = LoggerFactory.getLogger(CatalogService.class);
    private static final int DEFAULT_PAGE_SIZE = 20;
    private static final int MAX_PAGE_SIZE = 50;
    private static final int MAX_KEYWORD_LENGTH = 100;
    private static final String OPERATION_REGISTER_BOOK = "register_book";

    private final BookMapper bookMapper;
    private final IdempotencyService idempotencyService;
    private final AuthService authService;
    private final ObjectProvider<AssetUrlSigner> assetUrlSigners;

    public CatalogService(
            BookMapper bookMapper,
            IdempotencyService idempotencyService,
            AuthService authService,
            ObjectProvider<AssetUrlSigner> assetUrlSigners
    ) {
        this.bookMapper = bookMapper;
        this.idempotencyService = idempotencyService;
        this.authService = authService;
        this.assetUrlSigners = assetUrlSigners;
    }

    /**
     * 馆藏检索：keyword / category 均可选，page 从 1 开始，size 缺省 20、上限 50。
     */
    public Map<String, Object> queryCatalog(String keyword, String category, Integer page, Integer size) {
        int safePage = page == null ? 1 : page;
        if (safePage < 1) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "INVALID_ARGUMENT", "page 须为正整数");
        }
        int safeSize = size == null ? DEFAULT_PAGE_SIZE : size;
        if (safeSize < 1) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "INVALID_ARGUMENT", "size 须为正整数");
        }
        if (safeSize > MAX_PAGE_SIZE) {
            safeSize = MAX_PAGE_SIZE;
        }

        String normalizedKeyword = trimToNull(keyword);
        if (normalizedKeyword != null && normalizedKeyword.length() > MAX_KEYWORD_LENGTH) {
            throw new ApiException(
                    HttpStatus.BAD_REQUEST,
                    "INVALID_ARGUMENT",
                    "keyword 长度不能超过 " + MAX_KEYWORD_LENGTH
            );
        }
        String normalizedCategory = trimToNull(category);
        if (normalizedCategory != null && normalizedCategory.length() > 64) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "INVALID_ARGUMENT", "category 长度不能超过 64");
        }

        long total = bookMapper.countCatalog(normalizedKeyword, normalizedCategory);
        long offset = (long) (safePage - 1) * safeSize;
        List<Book> books = total == 0 || offset >= total
                ? List.of()
                : bookMapper.searchCatalog(normalizedKeyword, normalizedCategory, safeSize, offset);

        AssetUrlSigner signer = assetUrlSigners.getIfAvailable();
        List<Map<String, Object>> items = new ArrayList<>(books.size());
        for (Book book : books) {
            items.add(toBookView(book, signer));
        }

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("items", items);
        result.put("page", safePage);
        result.put("page_size", safeSize);
        result.put("total", total);
        result.put("total_pages", total == 0 ? 0 : (total + safeSize - 1) / safeSize);
        return result;
    }

    /**
     * 新书登记：仅图书馆管理员；初始库存一次性赋值，不接收可借量入参。
     */
    @Transactional
    public Map<String, Object> registerBook(AuthService.AuthContext actor, BookRegisterRequest req) {
        if (!Account.ROLE_LIBRARIAN.equals(actor.role())) {
            throw new ApiException(HttpStatus.FORBIDDEN, "FORBIDDEN", "仅图书馆管理员可登记新书");
        }

        String title = req.title().trim();
        String category = req.category().trim();
        int totalCount = req.totalCount();
        if (title.isEmpty() || category.isEmpty()) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "INVALID_ARGUMENT", "书名与分类不能为空");
        }
        if (totalCount < 0) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "INVALID_ARGUMENT", "馆藏总册数须为非负整数");
        }

        UUID requestId = req.requestId();
        String payloadHash = null;
        if (requestId != null) {
            payloadHash = idempotencyService.hashPayload(
                    OPERATION_REGISTER_BOOK + ":" + title + ":" + category + ":" + totalCount);
            Optional<Map<String, Object>> cached = idempotencyService.findExistingResponse(
                    actor.actorId(), OPERATION_REGISTER_BOOK, requestId, payloadHash);
            if (cached.isPresent()) {
                return cached.get();
            }
        }

        Book book = new Book();
        book.setTitle(title);
        book.setCategory(category);
        book.setTotalCount(totalCount);
        book.setAvailableCount(totalCount);
        book.setVersion(1L);
        bookMapper.insert(book);

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("book_id", book.getBookId());
        result.put("title", book.getTitle());
        result.put("category", book.getCategory());
        result.put("total_count", book.getTotalCount());
        result.put("available_count", book.getAvailableCount());
        result.put("version", book.getVersion());

        if (requestId != null) {
            idempotencyService.saveReceipt(
                    actor.actorId(), OPERATION_REGISTER_BOOK, requestId, payloadHash, result);
        }
        authService.recordAudit(actor.actorId(), OPERATION_REGISTER_BOOK, "book:" + book.getBookId(), "success");
        return result;
    }

    private Map<String, Object> toBookView(Book book, AssetUrlSigner signer) {
        Map<String, Object> item = new LinkedHashMap<>();
        item.put("book_id", book.getBookId());
        item.put("title", book.getTitle());
        item.put("category", book.getCategory());
        item.put("total_count", book.getTotalCount());
        item.put("available_count", book.getAvailableCount());
        item.put("version", book.getVersion());
        item.put("cover_asset_id", book.getCoverAssetId());

        CoverState cover = resolveCover(book.getCoverAssetId(), signer);
        item.put("cover_url", cover.url());
        item.put("cover_expires_at", cover.expiresAt());
        item.put("cover_placeholder", cover.placeholder());
        item.put("cover_status", cover.status());
        return item;
    }

    /**
     * 封面降级：无封面、无签发实现、签发返回空或抛异常时都返回占位标识。
     */
    private CoverState resolveCover(Long coverAssetId, AssetUrlSigner signer) {
        if (coverAssetId == null) {
            return new CoverState(null, null, true, "no_cover");
        }
        if (signer == null) {
            return new CoverState(null, null, true, "sign_unavailable");
        }
        try {
            Optional<AssetUrlSigner.SignedAssetUrl> signed = signer.sign(coverAssetId);
            if (signed.isEmpty()) {
                return new CoverState(null, null, true, "sign_unavailable");
            }
            AssetUrlSigner.SignedAssetUrl url = signed.get();
            return new CoverState(
                    url.url(),
                    url.expiresAt() != null ? url.expiresAt().toString() : null,
                    false,
                    "signed"
            );
        } catch (RuntimeException ex) {
            log.warn("封面临时链接签发失败，已降级为占位标识：assetId={}", coverAssetId, ex);
            return new CoverState(null, null, true, "sign_failed");
        }
    }

    private String trimToNull(String value) {
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }

    private record CoverState(String url, String expiresAt, boolean placeholder, String status) {
    }
}
