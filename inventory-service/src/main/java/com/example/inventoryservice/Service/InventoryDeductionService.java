package com.example.inventoryservice.Service;

import com.example.inventoryservice.Mapper.InventoryOperationMapper;
import com.example.inventoryservice.Mapper.ProductMapper;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.server.ResponseStatusException;

@Service
public class InventoryDeductionService {
    public enum Outcome { DEDUCTED, OUT_OF_STOCK }

    private final InventoryOperationMapper operations;
    private final ProductMapper products;
    private final TransactionTemplate transactions;

    public InventoryDeductionService(InventoryOperationMapper operations, ProductMapper products,
                                     PlatformTransactionManager transactionManager) {
        this.operations = operations;
        this.products = products;
        transactions = new TransactionTemplate(transactionManager);
        transactions.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    }

    public Outcome deduct(String orderId, String productId, int quantity) {
        try {
            return transactions.execute(status -> {
                operations.insertDeduction(orderId, productId, quantity);
                Outcome outcome = products.deductAvailableStock(productId, quantity) == 1
                        ? Outcome.DEDUCTED : Outcome.OUT_OF_STOCK;
                operations.completeDeduction(orderId, outcome.name());
                return outcome;
            });
        } catch (DuplicateKeyException e) {
            // 库存事务已回滚，用新事务读取原操作的已提交结果。
            return transactions.execute(status -> replay(orderId, productId, quantity));
        }
    }

    private Outcome replay(String orderId, String productId, int quantity) {
        var saved = operations.findDeduction(orderId);
        if (saved == null) {
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "暂未读到库存操作结果");
        }
        if (!productId.equals(saved.productId()) || quantity != saved.quantity()) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "同一个订单号对应不同的商品或件数");
        }
        return Outcome.valueOf(saved.result());
    }
}
