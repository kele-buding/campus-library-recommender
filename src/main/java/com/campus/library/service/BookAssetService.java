package com.campus.library.service;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.campus.library.entity.Asset;
import com.campus.library.entity.Book;
import com.campus.library.exception.ApiException;
import com.campus.library.mapper.AssetMapper;
import com.campus.library.mapper.BookMapper;
import com.fasterxml.jackson.annotation.JsonProperty;
import java.io.BufferedInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.time.OffsetDateTime;
import java.util.HexFormat;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.util.unit.DataSize;
import org.springframework.web.multipart.MultipartFile;

@Service
public class BookAssetService {

    private static final Logger log = LoggerFactory.getLogger(BookAssetService.class);
    private static final HexFormat HEX = HexFormat.of();
    private static final int SIGNATURE_LENGTH = 8;
    private static final String OBJECT_PREFIX = "private/books/";

    private final BookMapper books;
    private final AssetMapper assets;
    private final AuthService auth;
    private final ObjectProvider<ObsObjectStorage> storageProvider;
    private final DataSize maxCoverSize;
    private final DataSize maxAttachmentSize;

    public BookAssetService(
            BookMapper books, AssetMapper assets, AuthService auth, ObjectProvider<ObsObjectStorage> storageProvider,
            @Value("${app.cloud.obs.max-cover-size}") DataSize maxCoverSize,
            @Value("${app.cloud.obs.max-attachment-size}") DataSize maxAttachmentSize
    ) {
        this.books = books;
        this.assets = assets;
        this.auth = auth;
        this.storageProvider = storageProvider;
        this.maxCoverSize = maxCoverSize;
        this.maxAttachmentSize = maxAttachmentSize;
    }

    @Transactional
    public AssetView upload(long bookId, String kind, MultipartFile file, AuthService.AuthContext actor) {
        ObsObjectStorage storage = storage();
        DataSize limit = switch (kind) {
            case Asset.KIND_COVER -> maxCoverSize;
            case Asset.KIND_ATTACHMENT -> maxAttachmentSize;
            default -> throw new ApiException(HttpStatus.BAD_REQUEST, "INVALID_ASSET_KIND",
                    "kind 须为 cover 或 attachment");
        };
        if (file.isEmpty()) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "EMPTY_ASSET", "请选择非空文件");
        }
        if (file.getSize() > limit.toBytes()) {
            throw new ApiException(HttpStatus.PAYLOAD_TOO_LARGE, "PAYLOAD_TOO_LARGE", "文件超过此类型的上传上限");
        }
        String originalName = originalName(file.getOriginalFilename());
        Asset asset = new Asset();
        asset.setBookId(bookId);
        asset.setKind(kind);
        asset.setOriginalName(originalName);

        Book book;
        try (BufferedInputStream body = new BufferedInputStream(file.getInputStream())) {
            body.mark(SIGNATURE_LENGTH);
            FileType type = detectType(kind, body);
            body.reset();
            asset.setObjectKey(OBJECT_PREFIX + bookId + "/" + UUID.randomUUID() + type.extension());
            asset.setContentType(type.contentType());

            book = requireBook(books.selectByIdForUpdate(bookId));
            cleanUpOnRollback(storage, asset.getObjectKey());
            String disposition = Asset.KIND_ATTACHMENT.equals(kind)
                    ? ContentDisposition.attachment().filename(originalName, StandardCharsets.UTF_8).build().toString()
                    : null;
            storage.put(asset.getObjectKey(), body, file.getSize(), type.contentType(), disposition);
        } catch (IOException e) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "UNREADABLE_ASSET", "无法读取上传的文件");
        }

        assets.insert(asset);
        Long currentCover = book.getCoverAssetId();
        if (Asset.KIND_COVER.equals(kind)) {
            currentCover = asset.getAssetId();
            books.updateCover(bookId, currentCover);
        }
        auth.recordAudit(actor.actorId(), "upload_book_asset", "asset:" + asset.getAssetId(), "success");
        return AssetView.from(asset, currentCover);
    }

    public List<AssetView> list(long bookId) {
        Book book = requireBook(books.selectById(bookId));
        return assets.selectList(Wrappers.<Asset>lambdaQuery()
                        .eq(Asset::getBookId, bookId).orderByAsc(Asset::getAssetId))
                .stream().map(asset -> AssetView.from(asset, book.getCoverAssetId())).toList();
    }

    public AssetAccess access(long bookId, long assetId) {
        Asset asset = requireAsset(bookId, assetId);
        ObsObjectStorage storage = storage();
        if (!storage.exists(asset.getObjectKey())) {
            throw assetNotFound();
        }
        var signed = storage.sign(asset.getObjectKey());
        return new AssetAccess(signed.url(), signed.expiresAt());
    }

    @Transactional
    public void delete(long bookId, long assetId, AuthService.AuthContext actor) {
        ObsObjectStorage storage = storage();
        Book book = requireBook(books.selectByIdForUpdate(bookId));
        Asset asset = requireAsset(bookId, assetId);
        if (Objects.equals(book.getCoverAssetId(), asset.getAssetId())) {
            books.updateCover(bookId, null);
        }
        assets.deleteById(assetId);
        auth.recordAudit(actor.actorId(), "delete_book_asset", "asset:" + assetId, "success");
        // OBS 失败则回滚元数据。OBS 已删除而数据库提交失败时可用相同编号重试。
        storage.delete(asset.getObjectKey());
    }

    private static Book requireBook(Book book) {
        if (book == null) {
            throw new ApiException(HttpStatus.NOT_FOUND, "BOOK_NOT_FOUND", "馆藏书目不存在");
        }
        return book;
    }

    private Asset requireAsset(long bookId, long assetId) {
        Asset asset = assets.selectById(assetId);
        if (asset == null || !isBookObject(asset, bookId)) {
            throw assetNotFound();
        }
        return asset;
    }

    static boolean isBookObject(Asset asset, long bookId) {
        String prefix = OBJECT_PREFIX + bookId + "/";
        String key = asset.getObjectKey();
        return Objects.equals(asset.getBookId(), bookId) && key != null && key.startsWith(prefix)
                && key.substring(prefix.length()).matches("[a-zA-Z0-9_-][a-zA-Z0-9._-]*");
    }

    private static ApiException assetNotFound() {
        return new ApiException(HttpStatus.NOT_FOUND, "ASSET_NOT_FOUND", "此书目的文件不存在");
    }

    private ObsObjectStorage storage() {
        ObsObjectStorage storage = storageProvider.getIfAvailable();
        if (storage == null) {
            throw new ApiException(HttpStatus.SERVICE_UNAVAILABLE, "OBS_DISABLED", "当前未启用 OBS 文件服务");
        }
        return storage;
    }

    private static String originalName(String originalName) {
        if (originalName == null) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "INVALID_ASSET_NAME", "文件名不能为空");
        }
        String path = originalName.replace('\\', '/');
        String name = path.substring(path.lastIndexOf('/') + 1).strip();
        if (name.isEmpty() || name.length() > 255 || name.equals(".") || name.equals("..")
                || name.codePoints().anyMatch(Character::isISOControl)) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "INVALID_ASSET_NAME", "文件名为空、过长或含无效字符");
        }
        return name;
    }

    private static FileType detectType(String kind, InputStream body) throws IOException {
        String signature = HEX.formatHex(body.readNBytes(SIGNATURE_LENGTH));
        if (Asset.KIND_COVER.equals(kind)) {
            if (signature.startsWith("89504e470d0a1a0a")) {
                return new FileType("image/png", ".png");
            }
            if (signature.startsWith("ffd8ff")) {
                return new FileType("image/jpeg", ".jpg");
            }
        } else if (signature.startsWith("255044462d")) {
            return new FileType("application/pdf", ".pdf");
        }
        throw new ApiException(HttpStatus.BAD_REQUEST, "INVALID_ASSET_TYPE",
                "封面仅支持 PNG 或 JPEG，附件仅支持 PDF");
    }

    private static void cleanUpOnRollback(ObsObjectStorage storage, String key) {
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCompletion(int status) {
                if (status == STATUS_ROLLED_BACK) {
                    try {
                        storage.delete(key);
                    } catch (RuntimeException cleanupError) {
                        log.warn("上传回滚后 OBS 对象清理失败 objectKey={}", key);
                    }
                }
            }
        });
    }

    public record AssetView(
            @JsonProperty("asset_id") Long assetId,
            @JsonProperty("book_id") Long bookId,
            String kind,
            @JsonProperty("original_name") String originalName,
            @JsonProperty("content_type") String contentType,
            @JsonProperty("current_cover") boolean currentCover
    ) {
        private static AssetView from(Asset asset, Long currentCoverId) {
            return new AssetView(asset.getAssetId(), asset.getBookId(), asset.getKind(), asset.getOriginalName(),
                    asset.getContentType(), Objects.equals(currentCoverId, asset.getAssetId()));
        }
    }

    public record AssetAccess(String url, @JsonProperty("expires_at") OffsetDateTime expiresAt) {}

    private record FileType(String contentType, String extension) {}
}
