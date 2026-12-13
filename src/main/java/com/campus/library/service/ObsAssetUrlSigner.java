package com.campus.library.service;

import com.campus.library.entity.Asset;
import com.campus.library.mapper.AssetMapper;
import java.util.Optional;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

@Component
@ConditionalOnProperty(name = "app.cloud.obs.enabled", havingValue = "true")
public class ObsAssetUrlSigner implements AssetUrlSigner {

    private final AssetMapper assets;
    private final ObsObjectStorage storage;

    public ObsAssetUrlSigner(AssetMapper assets, ObsObjectStorage storage) {
        this.assets = assets;
        this.storage = storage;
    }

    @Override
    public Optional<SignedAssetUrl> sign(Long assetId) {
        Asset asset = assets.selectById(assetId);
        if (asset == null || !Asset.KIND_COVER.equals(asset.getKind())
                || !BookAssetService.isBookObject(asset, asset.getBookId())) {
            return Optional.empty();
        }
        // 签发只需要对象键，图片加载失败时由浏览器保留占位图。
        return Optional.of(storage.sign(asset.getObjectKey()));
    }
}
