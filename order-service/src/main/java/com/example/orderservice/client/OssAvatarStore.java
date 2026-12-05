package com.example.orderservice.client;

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
import java.io.IOException;

@Component
public class OssAvatarStore {
    private static final int MAX_STORED_BYTES = 2 * 1024 * 1024;
    private final String bucket;
    private final OSS client;

    public OssAvatarStore(@Value("${mall.oss.bucket}") String bucket, @Value("${mall.oss.region}") String region)
            throws com.aliyuncs.exceptions.ClientException {
        this.bucket = bucket;
        if (!bucket.matches("[a-z0-9][a-z0-9-]{1,61}[a-z0-9]") || !region.matches("[a-z][a-z0-9-]{1,32}")
                || !present("OSS_ACCESS_KEY_ID") || !present("OSS_ACCESS_KEY_SECRET")) {
            client = null;
            return;
        }
        var config = new ClientBuilderConfiguration();
        config.setSignatureVersion(SignVersion.V4);
        config.setConnectionTimeout(3000);
        config.setSocketTimeout(4000);
        config.setMaxErrorRetry(0);
        client = OSSClientBuilder.create()
                .endpoint("https://oss-" + region + ".aliyuncs.com")
                .region(region)
                .credentialsProvider(CredentialsProviderFactory.newEnvironmentVariableCredentialsProvider())
                .clientConfiguration(config)
                .build();
    }

    public boolean enabled() {
        return client != null;
    }

    public void put(String key, byte[] bytes) {
        var metadata = new ObjectMetadata();
        metadata.setContentType("image/jpeg");
        metadata.setContentLength(bytes.length);
        // 即使 Bucket 允许公开读取，头像对象也使用独立的私有 ACL。
        metadata.setHeader("x-oss-object-acl", "private");
        client.putObject(bucket, key, new ByteArrayInputStream(bytes), metadata);
    }

    public byte[] get(String key) throws IOException {
        try (var object = client.getObject(bucket, key)) {
            byte[] data = object.getObjectContent().readNBytes(MAX_STORED_BYTES + 1);
            if (data.length > MAX_STORED_BYTES) throw new IOException("Stored avatar is too large");
            return data;
        }
    }

    public void delete(String key) {
        client.deleteObject(bucket, key);
    }

    @PreDestroy
    public void close() {
        if (client != null) client.shutdown();
    }

    private static boolean present(String key) {
        String value = System.getenv(key);
        return value != null && !value.isBlank();
    }
}
