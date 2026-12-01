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

    public PageResult<Product> list(int page, int size) {
        // 1. 按接口文档校验分页范围
        if (page < 1 || size < 1 || size > 100 || (long) page * size > 10_000) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "分页参数超出允许范围");
        }

        // 2. 算出已经被前面几页占用的条数
        int offset = (page - 1) * size;

        // 3. 查商品总数，再查当前这一页
        long total = productMapper.countProducts();
        List<Product> items = productMapper.findPage(offset, size);

        // 4. 把商品列表和分页信息装进同一个响应对象
        return new PageResult<>(items, page, size, total);
    }
}