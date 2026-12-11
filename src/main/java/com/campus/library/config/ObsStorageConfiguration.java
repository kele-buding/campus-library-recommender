package com.campus.library.config;

import com.campus.library.service.ObsObjectStorage;
import com.obs.services.ObsClient;
import com.obs.services.ObsConfiguration;
import java.net.URI;
import java.net.URISyntaxException;
import java.util.Locale;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.util.StringUtils;
import shade.okhttp3.internal.tls.OkHostnameVerifier;

@Configuration(proxyBeanMethods = false)
@ConditionalOnProperty(prefix = "app.cloud.obs", name = "enabled", havingValue = "true")
public class ObsStorageConfiguration {

    @Bean(destroyMethod = "close")
    ObsObjectStorage obsObjectStorage(
            @Value("${app.cloud.obs.endpoint:}") String endpoint,
            @Value("${app.cloud.obs.bucket:}") String bucket,
            @Value("${app.cloud.obs.access-key:}") String accessKey,
            @Value("${app.cloud.obs.secret-key:}") String secretKey,
            @Value("${app.cloud.obs.security-token:}") String securityToken
    ) {
        URI endpointUri = parseEndpoint(endpoint);
        if (!bucket.matches("[a-z0-9][a-z0-9-]{1,61}[a-z0-9]")) {
            throw new IllegalStateException("OBS 已启用，请通过 HUAWEI_OBS_BUCKET 配置不含英文句点的桶名");
        }
        if (!StringUtils.hasText(accessKey) || !StringUtils.hasText(secretKey)) {
            throw new IllegalStateException("OBS 已启用，请设置 HUAWEI_CLOUD_AK 和 HUAWEI_CLOUD_SK");
        }

        ObsConfiguration configuration = new ObsConfiguration();
        configuration.setEndPoint(endpointUri.toString());
        configuration.setPathStyle(isLoopbackHost(endpointUri.getHost()));
        configuration.setAuthTypeNegotiation(false);
        configuration.setValidateCertificate(true);
        configuration.setIsStrictHostnameVerification(true);
        // SDK 的默认回调传入区域域名。按实际请求域名校验 bucket.endpoint。
        configuration.setHostnameVerifier(OkHostnameVerifier.INSTANCE);
        configuration.setConnectionTimeout(3_000);
        configuration.setSocketTimeout(15_000);
        configuration.setMaxErrorRetry(1);
        ObsClient client = StringUtils.hasText(securityToken)
                ? new ObsClient(accessKey, secretKey, securityToken, configuration)
                : new ObsClient(accessKey, secretKey, configuration);
        return new ObsObjectStorage(client, bucket);
    }

    private static URI parseEndpoint(String endpoint) {
        try {
            URI uri = new URI(endpoint);
            boolean validScheme = "https".equalsIgnoreCase(uri.getScheme())
                    || ("http".equalsIgnoreCase(uri.getScheme()) && isLoopbackHost(uri.getHost()));
            if (validScheme && uri.getHost() != null && uri.getRawUserInfo() == null
                    && uri.getRawQuery() == null && uri.getRawFragment() == null
                    && (uri.getPath().isEmpty() || uri.getPath().equals("/"))
                    && uri.getPort() != 0 && uri.getPort() <= 65535) {
                return new URI(uri.getScheme().toLowerCase(Locale.ROOT), null,
                        uri.getHost(), uri.getPort(), null, null, null);
            }
        } catch (URISyntaxException ignored) {
            // Endpoint 配置值不写入启动错误。
        }
        throw new IllegalStateException("OBS 已启用，请将 HUAWEI_OBS_ENDPOINT 设置为桶所在区域的 HTTPS 服务地址");
    }

    private static boolean isLoopbackHost(String host) {
        return "localhost".equalsIgnoreCase(host) || "127.0.0.1".equals(host);
    }
}
