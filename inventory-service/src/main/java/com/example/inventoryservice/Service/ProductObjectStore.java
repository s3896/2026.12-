package com.example.inventoryservice.Service;

import com.aliyun.oss.ClientBuilderConfiguration;
import com.aliyun.oss.OSS;
import com.aliyun.oss.OSSClientBuilder;
import com.aliyun.oss.common.auth.CredentialsProviderFactory;
import com.aliyun.oss.common.comm.SignVersion;
import com.aliyun.oss.model.ObjectMetadata;
import jakarta.annotation.PreDestroy;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;

@Component
public class ProductObjectStore {
    private final OSS client;
    private final String bucket;

    public ProductObjectStore(@Value("${mall.oss.bucket}") String bucket, @Value("${mall.oss.region}") String region)
            throws com.aliyuncs.exceptions.ClientException {
        this.bucket = bucket;
        if (!bucket.matches("[a-z0-9][a-z0-9-]{1,61}[a-z0-9]") || !region.matches("[a-z][a-z0-9-]{1,32}")
                || !present("OSS_ACCESS_KEY_ID") || !present("OSS_ACCESS_KEY_SECRET")) {
            client = null;
            return;
        }
        var config = new ClientBuilderConfiguration();
        config.setSignatureVersion(SignVersion.V4);
        config.setConnectionTimeout(2000);
        config.setSocketTimeout(4000);
        config.setMaxErrorRetry(0);
        client = OSSClientBuilder.create()
                .endpoint("https://oss-" + region + ".aliyuncs.com").region(region)
                .credentialsProvider(CredentialsProviderFactory.newEnvironmentVariableCredentialsProvider())
                .clientConfiguration(config).build();
    }

    public boolean enabled() {
        return client != null;
    }

    public void putImage(String key, byte[] image) {
        put(key, image, "image/jpeg", "public-read", "public, max-age=86400");
    }

    public void putChange(String eventId, String payload) {
        put("product-changes/" + eventId + ".json", payload.getBytes(StandardCharsets.UTF_8),
                "application/json", "private", "no-store");
    }

    private void put(String key, byte[] data, String contentType, String acl, String cacheControl) {
        var metadata = new ObjectMetadata();
        metadata.setContentType(contentType);
        metadata.setContentLength(data.length);
        metadata.setCacheControl(cacheControl);
        metadata.setHeader("x-oss-object-acl", acl);
        client.putObject(bucket, key, new ByteArrayInputStream(data), metadata);
    }

    public void deleteImage(String key) {
        client.deleteObject(bucket, key);
    }

    @PreDestroy
    void close() {
        if (client != null) client.shutdown();
    }

    private static boolean present(String name) {
        String value = System.getenv(name);
        return value != null && !value.isBlank();
    }
}
