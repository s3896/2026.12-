package com.example.inventoryservice.Service;

import com.example.inventoryservice.Mapper.ProductMapper;
import com.example.inventoryservice.pojo.PageResult;
import com.example.inventoryservice.pojo.Product;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

import java.util.List;

@Service
public class ProductService {

    @Autowired
    private ProductMapper productMapper;

    public PageResult<Product> list(int page, int size, String keyword) {
        return list(page, size, keyword, false);
    }

    public PageResult<Product> list(int page, int size, String keyword, boolean admin) {
        // 1. 按接口文档校验分页范围
        if (page < 1 || size < 1 || size > 100 || (long) page * size > 10_000) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "分页参数超出允许范围");
        }
        // 2. 算出已经被前面几页占用的条数
        int offset = (page - 1) * size;
        // 3. 查商品总数，再查当前这一页
        String namePattern = toNamePattern(keyword, admin ? 128 : 100);
        long total = productMapper.countProducts(namePattern, admin);
        List<Product> items = productMapper.findPage(offset, size, namePattern, admin);
        // 4. 把商品列表和分页信息装进同一个响应对象
        return new PageResult<>(items, page, size, total);
    }

    private String toNamePattern(String keyword, int maxLength) {
        if (keyword == null || keyword.isBlank()) {
            return null;
        }
        String text = keyword.strip();
        if (text.codePointCount(0, text.length()) > maxLength) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "搜索关键词最多 " + maxLength + " 个字符");
        }
        // 用户输入中的 % 和 _ 按普通字符匹配，只有两端添加的 % 用作通配符。
        return "%" + text.replace("!", "!!").replace("%", "!%").replace("_", "!_") + "%";
    }

    public Product getById(String productId) {
//        检查传入的商品id是否符合
            if (productId.codePointCount(0, productId.length()) > 128) {
                throw new ResponseStatusException(
                        HttpStatus.BAD_REQUEST, "商品编号最多 128 个字符");
            }

            Product product = productMapper.findById(productId);
            if (product == null) {
                throw new ResponseStatusException(
                        HttpStatus.NOT_FOUND, "商品不存在");
            }
            return product;
        }
}
