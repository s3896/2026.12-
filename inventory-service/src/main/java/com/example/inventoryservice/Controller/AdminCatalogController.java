package com.example.inventoryservice.Controller;

import com.example.inventoryservice.Service.AdminCatalogService;
import com.example.inventoryservice.Service.AdminCatalogService.NewProduct;
import com.example.inventoryservice.Service.AdminCatalogService.Update;
import com.example.inventoryservice.Service.ProductService;
import com.example.inventoryservice.pojo.PageResult;
import com.example.inventoryservice.pojo.Product;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;

@RestController
@RequestMapping("/internal/inventory/products")
public class AdminCatalogController {
    private final ProductService products;
    private final AdminCatalogService admin;

    public AdminCatalogController(ProductService products, AdminCatalogService admin) {
        this.products = products;
        this.admin = admin;
    }

    @GetMapping
    public PageResult<Product> page(@RequestParam(defaultValue = "1") int page,
                                    @RequestParam(defaultValue = "20") int size,
                                    @RequestParam(required = false) String keyword) {
        return products.list(page, size, keyword, true);
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public Product create(@RequestHeader("X-Admin-Id") String actor, @RequestBody NewProduct product) {
        return admin.create(actor, product);
    }

    @PostMapping("/{productId}/changes")
    public Product change(@PathVariable String productId, @RequestHeader("X-Admin-Id") String actor,
                          @RequestBody Update change) {
        return admin.change(productId, actor, change);
    }

    @PostMapping(value = "/{productId}/image", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public Product image(@PathVariable String productId, @RequestHeader("X-Admin-Id") String actor,
                         @RequestParam Integer revision, @RequestParam("file") MultipartFile file) {
        return admin.replaceImage(productId, actor, revision, file);
    }
}
