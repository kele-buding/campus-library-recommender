package com.campus.library.service;

import java.util.concurrent.TimeoutException;

/** DU-06 在后台刷新已提交流通变更对应版本的采购建议。 */
public interface PurchaseSuggestionRefresher {

    /**
     * DU-06 实现负责读取已提交的快照、校验版本、限制云调用时间并回写结果。
     * 书目已是更新版本时跳过。云调用超时时抛出 TimeoutException，供调用方记录审计。
     */
    void refresh(long bookId, long bookVersion) throws TimeoutException;
}
