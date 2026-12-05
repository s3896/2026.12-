package com.example.inventoryservice.Service;

import com.aliyun.oss.ClientException;
import com.aliyun.oss.OSSException;
import com.example.inventoryservice.Mapper.ProductAssetMapper;
import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessException;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionalEventListener;
import org.springframework.util.CustomizableThreadCreator;

import java.util.Set;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

@Component
public class ProductAssetTasks {
    private static final Logger log = LoggerFactory.getLogger(ProductAssetTasks.class);
    private final ProductAssetMapper assets;
    private final ProductObjectStore storage;
    private final Set<String> uploading = ConcurrentHashMap.newKeySet();
    private final ThreadPoolExecutor worker = new ThreadPoolExecutor(
            1, 1, 0, TimeUnit.SECONDS, new ArrayBlockingQueue<>(64),
            new CustomizableThreadCreator("product-oss-")::createThread);

    public ProductAssetTasks(ProductAssetMapper assets, ProductObjectStore storage) {
        this.assets = assets;
        this.storage = storage;
    }

    @TransactionalEventListener
    public void afterCommit(ChangeReady event) {
        if (!storage.enabled()) return;
        try {
            // 提交后只排队，OSS 网络请求由工作线程执行。队列满时仍可从数据库补传。
            worker.execute(() -> exportPending(event.eventId()));
        } catch (RejectedExecutionException e) {
            log.debug("商品归档延后到定时任务 eventId={}", event.eventId());
        }
    }

    @Scheduled(initialDelay = 5000, fixedDelay = 15000)
    public void maintain() {
        if (!storage.enabled()) return;
        for (String eventId : assets.pendingChangeIds()) {
            exportPending(eventId);
        }
        for (String key : assets.expiredImages()) {
            try {
                storage.deleteImage(key);
                assets.markDeleted(key);
            } catch (OSSException | ClientException e) {
                log.warn("商品旧图待清理 key={} type={}", key, e.getClass().getSimpleName());
            }
        }
    }

    private void exportPending(String eventId) {
        // 即时任务和定时任务可能同时发现同一条记录。先抢占，再检查数据库里的最新状态。
        if (!uploading.add(eventId)) return;
        try {
            var change = assets.findPendingChange(eventId);
            if (change == null) return;
            storage.putChange(change.eventId(), change.payload());
            assets.markExported(change.eventId());
        } catch (OSSException | ClientException | DataAccessException e) {
            log.warn("商品变更待重传 eventId={} type={}", eventId, e.getClass().getSimpleName());
        } finally {
            uploading.remove(eventId);
        }
    }

    @PreDestroy
    void shutdown() {
        worker.shutdownNow();
    }

    record ChangeReady(String eventId) {}
}
