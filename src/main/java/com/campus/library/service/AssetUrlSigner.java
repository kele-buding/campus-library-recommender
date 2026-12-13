package com.campus.library.service;

import java.time.OffsetDateTime;
import java.util.Optional;

/**
 * 素材临时访问链接签发扩展点（C-W2-2 与 DU-09 / B-W2-3 的接口边界）。
 *
 * 馆藏查询在通过角色校验后为书目关联的封面签发链接。
 * OBS 未启用、缺少封面记录或签发失败时，馆藏列表返回占位标识。
 * 浏览器异步加载封面，在对象缺失或无法访问时保留占位图。
 */
public interface AssetUrlSigner {

    /**
     * 为一个素材签发短时 GET 访问地址。
     *
     * @return 签发成功返回地址与过期时间；素材记录不存在或不可签发时返回空
     */
    Optional<SignedAssetUrl> sign(Long assetId);

    record SignedAssetUrl(String url, OffsetDateTime expiresAt) {
    }
}
