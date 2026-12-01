package com.example.inventoryservice.Controller;

import com.example.inventoryservice.Service.ProductService;
import com.example.inventoryservice.pojo.PageResult;
import com.example.inventoryservice.pojo.Product;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Controller;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/products")
public class ProductController {
    @Autowired
    private ProductService productService;
//拿到前端所需的展示数据
    @GetMapping
    public PageResult<Product> list(
            @RequestParam(name = "page",defaultValue = "1") int page,
            @RequestParam(name = "size",defaultValue = "20") int size,
            @RequestParam(name = "keyword", required = false) String keyword) {
        return productService.list(page, size, keyword);
    }
//按id查询商品
    @GetMapping("/{productId}")
        public Product detail(@PathVariable("productId") String productId) {
        return productService.getById(productId);
    }
}
