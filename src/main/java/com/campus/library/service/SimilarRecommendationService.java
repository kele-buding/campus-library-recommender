package com.campus.library.service;

import com.campus.library.dto.BorrowPair;
import com.campus.library.entity.Account;
import com.campus.library.entity.Book;
import com.campus.library.entity.RecommendationSnapshot;
import com.campus.library.exception.ApiException;
import com.campus.library.mapper.AccountMapper;
import com.campus.library.mapper.BookMapper;
import com.campus.library.mapper.LoanMapper;
import com.campus.library.mapper.RecommendationSnapshotMapper;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.charset.StandardCharsets;
import java.time.InstantSource;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.ConnectionCallback;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * DU-08 相似借阅推荐与依据导出（MOD-06 / INT-03 similar_recommend、export_basis）。
 *
 * 算法严格按详细设计 10.6：
 * 1. H(s) 为学生在 loan 中成功借过的书目去重集合，包含已归还与在借；
 * 2. 对每个其他学生 p，C = H(s) ∩ H(p)，C 非空才形成证据；
 * 3. 对 H(p) 中本人从未借过且当前可借数 > 0 的书，关联 p 与 C；
 * 4. 书目按支持人数降序、最大共同书数降序、book_id 升序；
 *    证据按试验代号升序，共同书按 book_id 升序；
 * 5. 每次查询固化一份绑定本人、10 分钟有效的 UUID 快照，导出只读该快照。
 */
@Service
public class SimilarRecommendationService {

    private static final int SNAPSHOT_TTL_MINUTES = 10;
    private static final ZoneOffset SHANGHAI_OFFSET = ZoneOffset.ofHours(8);
    private static final String OPERATION_SIMILAR = "similar_recommend";
    private static final String OPERATION_EXPORT = "export_basis";

    private final LoanMapper loanMapper;
    private final BookMapper bookMapper;
    private final AccountMapper accountMapper;
    private final RecommendationSnapshotMapper snapshotMapper;
    private final JdbcTemplate jdbcTemplate;
    private final ObjectMapper objectMapper;
    private final AuthService authService;
    private final InstantSource timeSource;

    private volatile Boolean postgres;

    public SimilarRecommendationService(
            LoanMapper loanMapper,
            BookMapper bookMapper,
            AccountMapper accountMapper,
            RecommendationSnapshotMapper snapshotMapper,
            JdbcTemplate jdbcTemplate,
            ObjectMapper objectMapper,
            AuthService authService,
            Optional<InstantSource> timeSource
    ) {
        this.loanMapper = loanMapper;
        this.bookMapper = bookMapper;
        this.accountMapper = accountMapper;
        this.snapshotMapper = snapshotMapper;
        this.jdbcTemplate = jdbcTemplate;
        this.objectMapper = objectMapper;
        this.authService = authService;
        this.timeSource = timeSource.orElseGet(InstantSource::system);
    }

    /**
     * 查询本人相似推荐，并生成同次查询使用的推荐快照。
     */
    @Transactional
    public Map<String, Object> similarRecommendation(AuthService.AuthContext actor) {
        Long studentId = actor.actorId();
        OffsetDateTime now = timeSource.instant().atOffset(SHANGHAI_OFFSET);
        // 到期即清理；导出仍会独立复核有效期，防止清理前读到过期快照。
        jdbcTemplate.update("DELETE FROM recommendation_snapshot WHERE expires_at <= ?", now);

        List<Map<String, Object>> items = computeItems(studentId);

        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("items", items);
        String payloadJson = serializePayload(payload);

        UUID snapshotId = UUID.randomUUID();
        OffsetDateTime expiresAt = now.plusMinutes(SNAPSHOT_TTL_MINUTES);
        insertSnapshot(snapshotId, studentId, payloadJson, now, expiresAt);
        authService.recordAudit(studentId, OPERATION_SIMILAR, "snapshot:" + snapshotId, "success");

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("snapshot_id", snapshotId.toString());
        result.put("expires_at", expiresAt.toString());
        result.put("items", items);
        return result;
    }

    /**
     * 按快照导出 UTF-8 CSV：复核归属与有效期，行顺序、库存口径与页面完全一致。
     */
    public CsvFile exportBasis(Long studentId, UUID snapshotId) {
        RecommendationSnapshot snapshot = snapshotMapper.selectBySnapshotId(snapshotId);
        if (snapshot == null) {
            authService.recordAudit(studentId, OPERATION_EXPORT, "snapshot:" + snapshotId, "not_found");
            throw new ApiException(
                    HttpStatus.NOT_FOUND, "SNAPSHOT_NOT_FOUND", "推荐查询不存在或已失效，请重新查询");
        }
        if (!studentId.equals(snapshot.getStudentId())) {
            authService.recordAudit(studentId, OPERATION_EXPORT, "snapshot:" + snapshotId, "ownership_denied");
            throw new ApiException(
                    HttpStatus.FORBIDDEN, "SNAPSHOT_FORBIDDEN", "无权导出他人的推荐查询，请重新查询");
        }
        OffsetDateTime now = timeSource.instant().atOffset(SHANGHAI_OFFSET);
        if (snapshot.getExpiresAt() == null || !now.isBefore(snapshot.getExpiresAt())) {
            authService.recordAudit(studentId, OPERATION_EXPORT, "snapshot:" + snapshotId, "expired");
            throw new ApiException(
                    HttpStatus.GONE, "SNAPSHOT_EXPIRED", "推荐查询已过期，请重新查询");
        }

        byte[] csv = buildCsv(snapshot);
        authService.recordAudit(studentId, OPERATION_EXPORT, "snapshot:" + snapshotId, "success");
        return new CsvFile(csv, "similar-recommendation-" + snapshotId + ".csv");
    }

    private List<Map<String, Object>> computeItems(Long studentId) {
        Map<Long, Set<Long>> histories = new HashMap<>();
        for (BorrowPair pair : loanMapper.selectDistinctBorrowPairs()) {
            histories.computeIfAbsent(pair.getStudentId(), key -> new HashSet<>()).add(pair.getBookId());
        }
        Set<Long> mine = histories.getOrDefault(studentId, Set.of());

        Map<Long, Book> books = new HashMap<>();
        for (Book book : bookMapper.selectList(null)) {
            books.put(book.getBookId(), book);
        }
        Map<Long, Account> accounts = new HashMap<>();
        for (Account account : accountMapper.selectList(null)) {
            accounts.put(account.getUserId(), account);
        }

        // book_id -> 每条证据对应一个参照学生 p 及其共同书目 C
        Map<Long, List<Evidence>> evidenceByBook = new HashMap<>();
        for (Map.Entry<Long, Set<Long>> entry : histories.entrySet()) {
            Long otherStudentId = entry.getKey();
            if (otherStudentId.equals(studentId)) {
                continue;
            }
            Set<Long> common = new HashSet<>(entry.getValue());
            common.retainAll(mine);
            if (common.isEmpty()) {
                continue;
            }
            String displayCode = displayCodeOf(otherStudentId, accounts);
            for (Long bookId : entry.getValue()) {
                if (mine.contains(bookId)) {
                    continue;
                }
                Book book = books.get(bookId);
                if (book == null || book.getAvailableCount() == null || book.getAvailableCount() <= 0) {
                    continue;
                }
                evidenceByBook.computeIfAbsent(bookId, key -> new ArrayList<>())
                        .add(new Evidence(otherStudentId, displayCode, common));
            }
        }

        List<Candidate> candidates = new ArrayList<>(evidenceByBook.size());
        for (Map.Entry<Long, List<Evidence>> entry : evidenceByBook.entrySet()) {
            Book book = books.get(entry.getKey());
            if (book == null) {
                continue;
            }
            List<Evidence> evidences = entry.getValue();
            evidences.sort(Comparator
                    .comparing(Evidence::displayCode)
                    .thenComparingLong(Evidence::studentId));
            int maxOverlap = evidences.stream()
                    .mapToInt(evidence -> evidence.commonBookIds().size())
                    .max()
                    .orElse(0);
            candidates.add(new Candidate(book, evidences, maxOverlap));
        }

        candidates.sort((left, right) -> {
            int compared = Integer.compare(right.evidences().size(), left.evidences().size());
            if (compared != 0) {
                return compared;
            }
            compared = Integer.compare(right.maxOverlap(), left.maxOverlap());
            if (compared != 0) {
                return compared;
            }
            return Long.compare(left.book().getBookId(), right.book().getBookId());
        });

        List<Map<String, Object>> items = new ArrayList<>(candidates.size());
        for (Candidate candidate : candidates) {
            items.add(toItem(candidate, books));
        }
        return items;
    }

    private Map<String, Object> toItem(Candidate candidate, Map<Long, Book> books) {
        Book book = candidate.book();
        Map<String, Object> item = new LinkedHashMap<>();
        item.put("book_id", book.getBookId());
        item.put("title", book.getTitle());
        item.put("available_count", book.getAvailableCount());
        item.put("support_count", candidate.evidences().size());
        item.put("max_overlap", candidate.maxOverlap());

        List<Map<String, Object>> evidenceViews = new ArrayList<>(candidate.evidences().size());
        for (Evidence evidence : candidate.evidences()) {
            Map<String, Object> evidenceView = new LinkedHashMap<>();
            evidenceView.put("display_code", evidence.displayCode());
            List<Long> commonBookIds = new ArrayList<>(evidence.commonBookIds());
            commonBookIds.sort(Long::compareTo);
            List<Map<String, Object>> commonBooks = new ArrayList<>(commonBookIds.size());
            for (Long commonBookId : commonBookIds) {
                Map<String, Object> commonBook = new LinkedHashMap<>();
                commonBook.put("book_id", commonBookId);
                commonBook.put("title", titleOf(commonBookId, books));
                commonBooks.add(commonBook);
            }
            evidenceView.put("common_books", commonBooks);
            evidenceViews.add(evidenceView);
        }
        item.put("evidence", evidenceViews);
        return item;
    }

    private byte[] buildCsv(RecommendationSnapshot snapshot) {
        JsonNode items;
        try {
            items = objectMapper.readTree(snapshot.getPayload()).path("items");
        } catch (Exception ex) {
            throw new IllegalStateException("推荐快照内容无法解析", ex);
        }

        StringBuilder csv = new StringBuilder();
        csv.append('\uFEFF');
        csv.append("book_id,title,available_count,support_count,max_overlap,reference_students,evidence\r\n");
        for (JsonNode item : items) {
            StringBuilder referenceStudents = new StringBuilder();
            StringBuilder evidenceText = new StringBuilder();
            for (JsonNode evidence : item.path("evidence")) {
                String code = evidence.path("display_code").asText("");
                if (referenceStudents.length() > 0) {
                    referenceStudents.append(';');
                }
                referenceStudents.append(code);
                if (evidenceText.length() > 0) {
                    evidenceText.append("; ");
                }
                evidenceText.append(code).append('〔');
                JsonNode commonBooks = evidence.path("common_books");
                for (int i = 0; i < commonBooks.size(); i++) {
                    if (i > 0) {
                        evidenceText.append('、');
                    }
                    evidenceText.append(commonBooks.get(i).path("title").asText(""));
                }
                evidenceText.append('〕');
            }

            csv.append(item.path("book_id").asLong()).append(',')
                    .append(csvCell(item.path("title").asText(""))).append(',')
                    .append(item.path("available_count").asInt()).append(',')
                    .append(item.path("support_count").asInt()).append(',')
                    .append(item.path("max_overlap").asInt()).append(',')
                    .append(csvCell(referenceStudents.toString())).append(',')
                    .append(csvCell(evidenceText.toString())).append("\r\n");
        }
        return csv.toString().getBytes(StandardCharsets.UTF_8);
    }

    /**
     * CSV 单元格转义：双引号/逗号/换行按 RFC 4180 处理，并给公式起始字符加单引号前缀。
     */
    private String csvCell(String raw) {
        String value = raw == null ? "" : raw;
        if (!value.isEmpty()) {
            char first = value.charAt(0);
            if (first == '=' || first == '+' || first == '-' || first == '@' || first == '\t' || first == '\r') {
                value = "'" + value;
            }
        }
        if (value.indexOf('"') >= 0 || value.indexOf(',') >= 0
                || value.indexOf('\n') >= 0 || value.indexOf('\r') >= 0) {
            value = "\"" + value.replace("\"", "\"\"") + "\"";
        }
        return value;
    }

    private String serializePayload(Map<String, Object> payload) {
        try {
            return objectMapper.writeValueAsString(payload);
        } catch (Exception ex) {
            throw new IllegalStateException("推荐快照序列化失败", ex);
        }
    }

    /**
     * PostgreSQL 的 payload 为 JSONB，需显式 CAST；H2 为 CLOB，直接写入字符串。
     */
    private void insertSnapshot(
            UUID snapshotId,
            Long studentId,
            String payloadJson,
            OffsetDateTime createdAt,
            OffsetDateTime expiresAt
    ) {
        if (isPostgres()) {
            jdbcTemplate.update(
                    "INSERT INTO recommendation_snapshot "
                            + "(snapshot_id, student_id, payload, created_at, expires_at) "
                            + "VALUES (?, ?, CAST(? AS jsonb), ?, ?)",
                    snapshotId, studentId, payloadJson, createdAt, expiresAt
            );
        } else {
            jdbcTemplate.update(
                    "INSERT INTO recommendation_snapshot "
                            + "(snapshot_id, student_id, payload, created_at, expires_at) "
                            + "VALUES (?, ?, ?, ?, ?)",
                    snapshotId, studentId, payloadJson, createdAt, expiresAt
            );
        }
    }

    private boolean isPostgres() {
        Boolean cached = this.postgres;
        if (cached != null) {
            return cached;
        }
        Boolean detected = jdbcTemplate.execute((ConnectionCallback<Boolean>) connection ->
                connection.getMetaData().getDatabaseProductName().toLowerCase().contains("postgresql"));
        boolean value = Boolean.TRUE.equals(detected);
        this.postgres = value;
        return value;
    }

    private String displayCodeOf(Long studentId, Map<Long, Account> accounts) {
        Account account = accounts.get(studentId);
        if (account != null && account.getDisplayCode() != null && !account.getDisplayCode().isBlank()) {
            return account.getDisplayCode();
        }
        return "U" + studentId;
    }

    private String titleOf(Long bookId, Map<Long, Book> books) {
        Book book = books.get(bookId);
        return book != null ? book.getTitle() : ("#" + bookId);
    }

    private record Evidence(Long studentId, String displayCode, Set<Long> commonBookIds) {
    }

    private record Candidate(Book book, List<Evidence> evidences, int maxOverlap) {
    }

    public record CsvFile(byte[] content, String filename) {
    }
}
