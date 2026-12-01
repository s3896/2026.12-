USE inventory_db;

CREATE TABLE IF NOT EXISTS products (
    product_id VARCHAR(128) COLLATE utf8mb4_0900_bin PRIMARY KEY,
    name TEXT NOT NULL,
    price_cents BIGINT NOT NULL,
    available_stock INT NOT NULL,
    CHECK (price_cents >= 0),
    CHECK (available_stock >= 0)
) ENGINE=InnoDB DEFAULT CHARACTER SET utf8mb4;

CREATE TABLE IF NOT EXISTS inventory_operations (
    order_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    operation VARCHAR(16) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    product_id VARCHAR(128) COLLATE utf8mb4_0900_bin NOT NULL,
    quantity INT NOT NULL,
    result VARCHAR(20) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    PRIMARY KEY (order_id, operation),
    CHECK (quantity > 0)
) ENGINE=InnoDB DEFAULT CHARACTER SET utf8mb4;
