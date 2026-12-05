package com.example.orderservice.client;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.databind.JsonNode;

@Component
public class AdminCatalogClient {
    private static final String PRODUCTS = "/internal/inventory/products";
    private final RestClient rest;
    private final String token;

    public AdminCatalogClient(RestClient.Builder builder, @Value("${inventory.base-url}") String baseUrl,
                              @Value("${inventory.internal.token}") String token) {
        this.token = token;
        var factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(1000);
        // 图片要经过文件重编码和 OSS 上传，独立于普通库存请求的超时设置。
        factory.setReadTimeout(12000);
        this.rest = builder.baseUrl(baseUrl).requestFactory(factory).build();
    }

    public ResponseEntity<JsonNode> list(int page, int size, String keyword, String requestId) {
        return send(rest.get().uri(uri -> uri.path(PRODUCTS).queryParam("page", page)
                .queryParam("size", size).queryParam("keyword", "{keyword}").build(keyword)), requestId);
    }

    public ResponseEntity<JsonNode> change(String productId, String actor, JsonNode change, String requestId) {
        return send(rest.post().uri(PRODUCTS + "/{productId}/changes", productId)
                .header("X-Admin-Id", actor).contentType(MediaType.APPLICATION_JSON).body(change), requestId);
    }

    public ResponseEntity<JsonNode> create(String actor, JsonNode product, String requestId) {
        return send(rest.post().uri(PRODUCTS).header("X-Admin-Id", actor)
                .contentType(MediaType.APPLICATION_JSON).body(product), requestId);
    }

    public ResponseEntity<JsonNode> upload(String productId, String actor, int revision, MultipartFile file,
                                           String requestId) {
        var multipart = new LinkedMultiValueMap<String, Object>();
        multipart.add("revision", Integer.toString(revision));
        multipart.add("file", file.getResource());
        return send(rest.post().uri(PRODUCTS + "/{productId}/image", productId)
                .header("X-Admin-Id", actor).contentType(MediaType.MULTIPART_FORM_DATA).body(multipart), requestId);
    }

    private ResponseEntity<JsonNode> send(RestClient.RequestHeadersSpec<?> request, String requestId) {
        try {
            return request.header("X-Inventory-Token", token).header("X-Request-ID", requestId)
                    .exchange((ignored, response) -> {
                        if (response.getStatusCode().value() == 401) {
                            throw new ResponseStatusException(HttpStatus.BAD_GATEWAY, "库存服务调用凭证无效");
                        }
                        return ResponseEntity.status(response.getStatusCode()).cacheControl(CacheControl.noStore())
                                .body(response.bodyTo(JsonNode.class));
                    });
        } catch (RestClientException e) {
            throw new ResponseStatusException(HttpStatus.BAD_GATEWAY, "商品管理暂时不可用，请稍后刷新", e);
        }
    }
}
