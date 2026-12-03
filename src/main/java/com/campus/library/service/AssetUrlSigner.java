package com.campus.library.service;

import java.time.OffsetDateTime;
import java.util.Optional;

/**
 * 素材临时访问链接签发扩展点（C-W2-2 与 DU-09 / B-W2-3 的接口边界）。
 *
 * 馆藏列表只依赖本接口，不直接依赖华为云 OBS SDK：
 * - 角色 B 完成 DU-09 后，提供一个 Spring Bean 实现本接口即可接入真实 OBS 300 秒临签；
 * - 当前尚无实现时，{@code CatalogService} 通过 {@code ObjectProvider} 取不到 Bean，
 *   统一返回 {@code cover_placeholder=true} 占位标识，馆藏列表照常加载。
 *
 * 实现方约定：只允许为当前请求者有权访问的对象签发指定对象的 GET 链接；
 * 任何失败都应抛出异常由调用方降级为占位，而不是让整个馆藏查询失败。
 */
public interface AssetUrlSigner {

    /**
     * 为一个素材签发短时 GET 访问地址。
     *
     * @return 签发成功返回地址与过期时间；素材不存在或不可签发时返回空
     */
    Optional<SignedAssetUrl> sign(Long assetId);

    record SignedAssetUrl(String url, OffsetDateTime expiresAt) {
    }
}
