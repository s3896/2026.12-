package com.example.orderservice.Controller;

import com.example.orderservice.client.AdminCatalogClient;
import com.example.orderservice.security.MallPrincipal;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;
import tools.jackson.databind.JsonNode;

@RestController
@RequestMapping("/api/admin/products")
public class AdminProductController {
    private final AdminCatalogClient catalog;

    public AdminProductController(AdminCatalogClient catalog) {
        this.catalog = catalog;
    }

    @GetMapping
    public ResponseEntity<JsonNode> page(@RequestParam(defaultValue = "1") int page,
                                         @RequestParam(defaultValue = "20") int size,
                                         @RequestParam(defaultValue = "") String keyword,
                                         HttpServletRequest request, HttpServletResponse response) {
        return catalog.list(page, size, keyword, OrderApiErrors.requestId(request, response));
    }

    @PostMapping
    public ResponseEntity<JsonNode> create(@RequestBody JsonNode product, @AuthenticationPrincipal MallPrincipal admin,
                                           HttpServletRequest request, HttpServletResponse response) {
        return catalog.create(admin.userId(), product, OrderApiErrors.requestId(request, response));
    }

    @PostMapping("/{productId}/changes")
    public ResponseEntity<JsonNode> change(@PathVariable String productId, @RequestBody JsonNode change,
                                           @AuthenticationPrincipal MallPrincipal admin,
                                           HttpServletRequest request, HttpServletResponse response) {
        // 管理员编号取自已认证会话，浏览器不能替换操作者。
        return catalog.change(productId, admin.userId(), change, OrderApiErrors.requestId(request, response));
    }

    @PostMapping(value = "/{productId}/image", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public ResponseEntity<JsonNode> upload(@PathVariable String productId, @RequestParam int revision,
                                           @RequestParam("file") MultipartFile file,
                                           @AuthenticationPrincipal MallPrincipal admin,
                                           HttpServletRequest request, HttpServletResponse response) {
        return catalog.upload(productId, admin.userId(), revision, file, OrderApiErrors.requestId(request, response));
    }
}
