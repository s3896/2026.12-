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
    public enum ReleaseOutcome { RELEASED, NO_DEDUCTION }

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
                if (operations.completeDeduction(orderId, outcome.name()) != 1) {
                    throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "暂未确认库存扣减结果");
                }
                return outcome;
            });
        } catch (DuplicateKeyException e) {
            // 库存事务已回滚，用新事务读取原操作的已提交结果。
            return transactions.execute(status -> replay(orderId, productId, quantity));
        }
    }

    public ReleaseOutcome release(String orderId, String productId, int quantity) {
        try {
            return transactions.execute(status -> {
                // 先占用回补流水，再核对同一订单的原扣减。
                operations.insertRelease(orderId, productId, quantity);
                var deduction = operations.findDeduction(orderId);
                if (deduction != null) {
                    verifySameCommand(deduction, productId, quantity);
                }
                if (deduction == null || !Outcome.DEDUCTED.name().equals(deduction.result())) {
                    // 即使正常返回业务结果，也要撤销本次写入的 PENDING 流水。
                    status.setRollbackOnly();
                    return ReleaseOutcome.NO_DEDUCTION;
                }

                // 加库存和确认流水在同一事务内，任一步失败都一起回滚。
                if (products.releaseAvailableStock(productId, quantity) != 1
                        || operations.completeRelease(orderId) != 1) {
                    throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "暂未确认库存回补结果");
                }
                return ReleaseOutcome.RELEASED;
            });
        } catch (DuplicateKeyException e) {
            // 重复插入的事务已经回滚，新开事务读取已提交结果，避免再次加库存。
            return transactions.execute(status -> replayRelease(orderId, productId, quantity));
        }
    }

    private Outcome replay(String orderId, String productId, int quantity) {
        var saved = operations.findDeduction(orderId);
        if (saved == null) {
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "暂未读到库存操作结果");
        }
        verifySameCommand(saved, productId, quantity);
        return Outcome.valueOf(saved.result());
    }

    private ReleaseOutcome replayRelease(String orderId, String productId, int quantity) {
        var saved = operations.findRelease(orderId);
        if (saved == null || !ReleaseOutcome.RELEASED.name().equals(saved.result())) {
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "暂未读到库存回补结果");
        }
        verifySameCommand(saved, productId, quantity);
        return ReleaseOutcome.RELEASED;
    }

    private void verifySameCommand(InventoryOperationMapper.OperationRecord saved, String productId, int quantity) {
        if (!productId.equals(saved.productId()) || quantity != saved.quantity()) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "同一个订单号对应不同的商品或件数");
        }
    }
}
