package com.example.checkout.repository;

import com.example.checkout.entity.Inventory;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.UUID;

public interface InventoryRepository
        extends JpaRepository<Inventory, UUID> {

    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query(value = """
            UPDATE inventory
            SET stock = :newStock
            WHERE product_id = :productId
            """, nativeQuery = true)
    int decreaseStockByProductId(
            @Param("productId") UUID productId,
            @Param("quantity") int quantity
    );
}
