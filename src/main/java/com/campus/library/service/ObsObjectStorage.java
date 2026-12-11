package com.campus.library.service;

import com.campus.library.exception.ApiException;
import com.obs.services.ObsClient;
import com.obs.services.exception.ObsException;
import com.obs.services.model.HttpMethodEnum;
import com.obs.services.model.ObjectMetadata;
import com.obs.services.model.PutObjectRequest;
import com.obs.services.model.TemporarySignatureRequest;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.time.Instant;
import java.time.ZoneOffset;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.web.util.UriComponentsBuilder;

public class ObsObjectStorage implements AutoCloseable {

    private static final Logger log = LoggerFactory.getLogger(ObsObjectStorage.class);
    private static final long SIGNED_URL_SECONDS = 300;

    private final ObsClient client;
    private final String bucket;

    public ObsObjectStorage(ObsClient client, String bucket) {
        this.client = client;
        this.bucket = bucket;
    }

    public void put(String key, InputStream stream, long size, String contentType, String contentDisposition) {
        PutObjectRequest request = putRequest(key, stream, size, contentType, contentDisposition);
        try {
            client.putObject(request);
        } catch (ObsException ex) {
            throw storageError("PUT", ex);
        }
    }

    /**
     * 向未启用版本控制的普通桶上传演示对象，服务器拒绝覆盖同名对象。
     */
    public boolean createIfAbsent(String key, byte[] body, String contentType, String contentDisposition) {
        PutObjectRequest request = putRequest(key, new ByteArrayInputStream(body), body.length,
                contentType, contentDisposition);
        request.addUserHeaders("x-obs-forbid-overwrite", "true");
        try {
            client.putObject(request);
            return true;
        } catch (ObsException ex) {
            if (ex.getResponseCode() == 409 && "ObjectAlreadyExists".equals(ex.getErrorCode())) {
                return false;
            }
            throw storageError("PUT", ex);
        }
    }

    private PutObjectRequest putRequest(String key, InputStream stream, long size,
                                       String contentType, String contentDisposition) {
        ObjectMetadata metadata = new ObjectMetadata();
        metadata.setContentLength(size);
        metadata.setContentType(contentType);
        metadata.setContentDisposition(contentDisposition);
        metadata.setCacheControl("private, no-store");
        PutObjectRequest request = new PutObjectRequest(bucket, key, stream);
        request.setMetadata(metadata);
        return request;
    }

    public boolean exists(String key) {
        try {
            client.getObjectMetadata(bucket, key);
            return true;
        } catch (ObsException ex) {
            if (isMissingObject(ex)) {
                return false;
            }
            throw storageError("HEAD", ex);
        }
    }

    public AssetUrlSigner.SignedAssetUrl sign(String key) {
        TemporarySignatureRequest request = new TemporarySignatureRequest(
                HttpMethodEnum.GET, bucket, key, null, SIGNED_URL_SECONDS);
        try {
            String url = client.createTemporarySignature(request).getSignedUrl();
            String expires = UriComponentsBuilder.fromUri(URI.create(url)).build(true)
                    .getQueryParams().getFirst("Expires");
            return new AssetUrlSigner.SignedAssetUrl(url,
                    Instant.ofEpochSecond(Long.parseLong(expires)).atOffset(ZoneOffset.UTC));
        } catch (ObsException ex) {
            throw storageError("SIGN", ex);
        } catch (IllegalArgumentException ex) {
            log.warn("OBS 返回的临时签名地址无效");
            throw new ApiException(HttpStatus.BAD_GATEWAY, "OBS_REQUEST_FAILED", "对象存储签名地址无效");
        }
    }

    public void delete(String key) {
        try {
            client.deleteObject(bucket, key);
        } catch (ObsException ex) {
            if (!isMissingObject(ex)) {
                throw storageError("DELETE", ex);
            }
        }
    }

    @Override
    public void close() throws IOException {
        client.close();
    }

    private static boolean isMissingObject(ObsException ex) {
        return ex.getResponseCode() == 404 && !"NoSuchBucket".equals(ex.getErrorCode());
    }

    private static ApiException storageError(String operation, ObsException ex) {
        log.warn("OBS 请求失败 operation={} status={} requestId={}", operation,
                ex.getResponseCode(), ex.getErrorRequestId());
        return new ApiException(HttpStatus.BAD_GATEWAY, "OBS_REQUEST_FAILED", "对象存储请求失败，请稍后重试");
    }
}
