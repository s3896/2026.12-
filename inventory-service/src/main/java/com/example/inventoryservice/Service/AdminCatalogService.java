package com.example.inventoryservice.Service;

import com.aliyun.oss.ClientException;
import com.aliyun.oss.OSSException;
import com.example.inventoryservice.Mapper.ProductAssetMapper;
import com.example.inventoryservice.Mapper.ProductMapper;
import com.example.inventoryservice.pojo.Product;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.databind.ObjectMapper;

import javax.imageio.ImageIO;
import java.awt.Color;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

@Service
public class AdminCatalogService {
    public enum Action { CREATE, DESCRIPTION, PRICE_STOCK, IMAGE, ON_SALE, OFF_SALE, DELETE }

    private static final Logger log = LoggerFactory.getLogger(AdminCatalogService.class);
    private static final int MAX_UPLOAD = 2 * 1024 * 1024;
    private static final int MAX_EDGE = 2048;
    private static final long MAX_PRICE_CENTS = 9_007_199_254_740_991L;
    private final ProductMapper products;
    private final ProductAssetMapper assets;
    private final ProductObjectStore storage;
    private final TransactionTemplate tx;
    private final ObjectMapper json;
    private final ApplicationEventPublisher events;

    public AdminCatalogService(ProductMapper products, ProductAssetMapper assets, ProductObjectStore storage,
                               TransactionTemplate tx, ObjectMapper json, ApplicationEventPublisher events) {
        this.products = products;
        this.assets = assets;
        this.storage = storage;
        this.tx = tx;
        this.json = json;
        this.events = events;
    }

    public Product create(String actor, NewProduct input) {
        validateActor(actor);
        if (input.name() == null || input.name().isBlank()
                || input.name().codePointCount(0, input.name().length()) > 100) {
            throw badRequest("商品名称必须填写，最多 100 字");
        }
        validatePrice(input.priceCents());
        if (input.availableStock() == null || input.availableStock() < 0) {
            throw badRequest("可售库存必须是非负整数");
        }
        var product = new Product();
        product.setName(input.name().strip());
        product.setPriceCents(input.priceCents());
        product.setAvailableStock(input.availableStock());
        product.setDescription(input.description() == null ? "" : cleanDescription(input.description()));
        product.setStatus(Boolean.TRUE.equals(input.publish()) ? "ON_SALE" : "OFF_SALE");
        product.setRevision(0);
        product.setLastChangeId(UUID.randomUUID().toString());
        return tx.execute(transaction -> {
            // 分配编号与新增商品共用一个事务。行锁让并发请求拿到不同编号。
            Long last = products.lockSkuSequence();
            if (last == null || last == Long.MAX_VALUE) {
                throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "商品编号序列不可用");
            }
            long next = last + 1;
            product.setProductId("SKU-" + next);
            products.saveSkuSequence(next);
            try {
                products.insertCatalog(product);
            } catch (DuplicateKeyException e) {
                // 已删除的 SKU 也仍有历史库存和订单，不能让新商品复用它。
                throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "商品编号冲突，请检查编号序列");
            }
            recordChange(product, actor, Action.CREATE, null);
            return product;
        });
    }

    public Product change(String productId, String actor, Update input) {
        validateEdit(productId, actor, input.revision());
        if (input.action() == null || input.action() == Action.IMAGE || input.action() == Action.CREATE) {
            throw badRequest("请选择有效的商品操作");
        }
        return apply(productId, actor, input, null);
    }

    public Product replaceImage(String productId, String actor, Integer revision, MultipartFile file) {
        validateEdit(productId, actor, revision);
        if (!storage.enabled()) {
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "商品图片存储尚未配置");
        }
        byte[] image = normalizeImage(file);
        String key = "products/" + productId + "/" + UUID.randomUUID() + ".jpg";
        // 先登记待上传对象再访问 OSS。中途超时或服务退出时，未启用的新图会自动回收。
        assets.stageUpload(key);
        try {
            storage.putImage(key, image);
        } catch (OSSException | ClientException e) {
            log.warn("上传商品图失败 productId={} type={}", productId, e.getClass().getSimpleName());
            throw new ResponseStatusException(HttpStatus.BAD_GATEWAY, "商品图片暂时无法上传，请稍后重试");
        }
        return apply(productId, actor, new Update(revision, Action.IMAGE, null, null, null, null), key);
    }

    private Product apply(String productId, String actor, Update input, String uploadedImageKey) {
        return tx.execute(transaction -> {
            // 与库存扣减共用商品行锁。下架生效后，新扣减会失败，历史订单仍可回补。
            Product product = products.lockProduct(productId);
            if (product == null || "DELETED".equals(product.getStatus())) {
                throw new ResponseStatusException(HttpStatus.NOT_FOUND, "商品不存在或已删除");
            }
            if (!product.getRevision().equals(input.revision())) {
                throw new ResponseStatusException(HttpStatus.CONFLICT, "商品已经被更新，请刷新后再操作");
            }
            CatalogState before = CatalogState.from(product);
            switch (input.action()) {
                case DESCRIPTION -> product.setDescription(cleanDescription(input.description()));
                case PRICE_STOCK -> changePriceAndStock(product, input);
                case IMAGE -> {
                    if (assets.activate(uploadedImageKey) != 1) {
                        throw new ResponseStatusException(HttpStatus.CONFLICT, "图片上传已失效，请重新上传");
                    }
                    product.setImageKey(uploadedImageKey);
                }
                case ON_SALE, OFF_SALE -> product.setStatus(input.action().name());
                case DELETE -> {
                    product.setStatus("DELETED");
                    product.setImageKey(null);
                }
                case CREATE -> throw badRequest("请通过新增商品接口创建");
            }
            if (before.equals(CatalogState.from(product))) {
                if (product.getLastChangeId() != null) {
                    product.setCloudSyncStatus(assets.syncStatus(product.getLastChangeId()));
                }
                return product;
            }
            // 每个新版本使用独一的键，旧图停用后延时删除，避免连带在售图片。
            if (before.imageKey() != null && !Objects.equals(before.imageKey(), product.getImageKey())) {
                assets.retire(before.imageKey());
            }
            product.setRevision(input.revision() + 1);
            product.setLastChangeId(UUID.randomUUID().toString());
            products.updateCatalog(product);
            recordChange(product, actor, input.action(), before);
            return product;
        });
    }

    private static void changePriceAndStock(Product product, Update input) {
        if (input.priceCents() == null && input.availableStock() == null) {
            throw badRequest("请填写要更新的价格或库存");
        }
        if (input.availableStock() != null) {
            if (input.availableStock() < 0 || input.expectedStock() == null || input.expectedStock() < 0) {
                throw badRequest("可售库存和原库存必须是非负整数");
            }
            // 下单和回补不会增加商品编辑版本，所以还要核对管理员打开页面时看见的库存。
            if (!input.expectedStock().equals(product.getAvailableStock())) {
                throw new ResponseStatusException(HttpStatus.CONFLICT, "库存已发生变化，请刷新后再修改");
            }
            product.setAvailableStock(input.availableStock());
        }
        if (input.priceCents() != null) {
            validatePrice(input.priceCents());
            product.setPriceCents(input.priceCents());
        }
    }

    private void recordChange(Product product, String actor, Action action, CatalogState before) {
        // 同事务保留带价格、库存的完整快照。只有 OSS 确认上传后，后台才会把记录标为已同步。
        String eventId = product.getLastChangeId();
        var change = new Change(eventId, product.getProductId(), actor, action, Instant.now(), before, CatalogState.from(product));
        assets.saveChange(eventId, json.writeValueAsString(change));
        events.publishEvent(new ProductAssetTasks.ChangeReady(eventId));
        product.setCloudSyncStatus("PENDING");
    }

    private static void validatePrice(Long priceCents) {
        if (priceCents == null || priceCents < 1 || priceCents > MAX_PRICE_CENTS) {
            throw badRequest("商品价格至少 0.01 元，并以整数分表示");
        }
    }

    private static void validateEdit(String productId, String actor, Integer revision) {
        validateActor(actor);
        if (productId == null || !productId.matches("[A-Za-z0-9][A-Za-z0-9_-]{0,127}")
                || revision == null || revision < 0 || revision == Integer.MAX_VALUE) {
            throw badRequest("请检查页面版本");
        }
    }

    private static void validateActor(String actor) {
        if (actor == null || actor.isBlank() || actor.length() > 128) {
            throw badRequest("管理员编号不合法");
        }
    }

    private static String cleanDescription(String description) {
        if (description == null || description.codePointCount(0, description.length()) > 2000) {
            throw badRequest("商品描述最多 2000 字");
        }
        return description.strip();
    }

    private static byte[] normalizeImage(MultipartFile file) {
        if (file.isEmpty() || file.getSize() > MAX_UPLOAD) throw invalidImage();
        try (var stream = file.getInputStream(); var input = ImageIO.createImageInputStream(stream)) {
            var readers = ImageIO.getImageReaders(input);
            if (!readers.hasNext()) throw invalidImage();
            var reader = readers.next();
            try {
                reader.setInput(input, true, true);
                String format = reader.getFormatName();
                int width = reader.getWidth(0);
                int height = reader.getHeight(0);
                if ((!format.equalsIgnoreCase("jpeg") && !format.equalsIgnoreCase("png"))
                        || width < 1 || height < 1 || width > MAX_EDGE || height > MAX_EDGE) {
                    throw invalidImage();
                }
                // 重新编码清除原文件的元数据，也统一 OSS 对象的格式。
                var output = new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB);
                var painter = output.createGraphics();
                try {
                    painter.drawImage(reader.read(0), 0, 0, Color.WHITE, null);
                } finally {
                    painter.dispose();
                }
                var encoded = new ByteArrayOutputStream();
                if (!ImageIO.write(output, "jpg", encoded)) throw invalidImage();
                return encoded.toByteArray();
            } finally {
                reader.dispose();
            }
        } catch (IOException | IllegalArgumentException e) {
            throw invalidImage();
        }
    }

    private static ResponseStatusException invalidImage() {
        return badRequest("请选择不超过 2 MB、最长边不超过 2048 像素的 JPG 或 PNG");
    }

    private static ResponseStatusException badRequest(String reason) {
        return new ResponseStatusException(HttpStatus.BAD_REQUEST, reason);
    }

    public record NewProduct(String name, Long priceCents, Integer availableStock,
                             String description, Boolean publish) {}

    public record Update(Integer revision, Action action, String description, Long priceCents,
                         Integer availableStock, Integer expectedStock) {}

    record CatalogState(String name, long priceCents, int availableStock, String description,
                        String imageKey, String status, int revision) {
        static CatalogState from(Product product) {
            return new CatalogState(product.getName(), product.getPriceCents(), product.getAvailableStock(),
                    product.getDescription(), product.getImageKey(), product.getStatus(), product.getRevision());
        }
    }

    record Change(String eventId, String productId, String actorId, Action action, Instant occurredAt,
                  CatalogState before, CatalogState after) {}
}
