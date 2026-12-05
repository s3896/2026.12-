package com.example.inventoryservice.Service;

import com.aliyun.oss.ClientException;
import com.example.inventoryservice.Mapper.ProductAssetMapper;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.mockito.Mockito.*;

class ProductAssetTasksTest {
    private static final String EVENT_ID = "test-change";
    private static final String PAYLOAD = "{}";

    @Test
    void committedChangeIsExportedWithoutWaitingForScheduledScan() {
        var assets = mock(ProductAssetMapper.class);
        var storage = mock(ProductObjectStore.class);
        when(storage.enabled()).thenReturn(true);
        when(assets.findPendingChange(EVENT_ID)).thenReturn(new ProductAssetMapper.Change(EVENT_ID, PAYLOAD));
        var tasks = new ProductAssetTasks(assets, storage);
        try {
            tasks.afterCommit(new ProductAssetTasks.ChangeReady(EVENT_ID));
            verify(assets, timeout(3000)).markExported(EVENT_ID);
            verify(storage).putChange(EVENT_ID, PAYLOAD);
            verify(assets, never()).pendingChangeIds();
        } finally {
            tasks.shutdown();
        }
    }

    @Test
    void scheduledScanRetriesAndMarksExportedOnlyAfterSuccessfulUpload() {
        var assets = mock(ProductAssetMapper.class);
        var storage = mock(ProductObjectStore.class);
        when(storage.enabled()).thenReturn(true);
        when(assets.pendingChangeIds()).thenReturn(List.of(EVENT_ID));
        when(assets.expiredImages()).thenReturn(List.of());
        when(assets.findPendingChange(EVENT_ID))
                .thenReturn(new ProductAssetMapper.Change(EVENT_ID, PAYLOAD))
                .thenReturn(new ProductAssetMapper.Change(EVENT_ID, PAYLOAD))
                .thenReturn(null);
        doThrow(new ClientException("temporary failure")).doNothing().when(storage).putChange(EVENT_ID, PAYLOAD);
        var tasks = new ProductAssetTasks(assets, storage);
        try {
            tasks.maintain();
            verify(assets, never()).markExported(EVENT_ID);
            tasks.maintain();
            tasks.maintain();
            verify(storage, times(2)).putChange(EVENT_ID, PAYLOAD);
            verify(assets).markExported(EVENT_ID);
        } finally {
            tasks.shutdown();
        }
    }
}
