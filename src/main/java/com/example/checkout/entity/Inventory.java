package com.example.checkout.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.util.UUID;

@Entity
@Table(name = "inventory")
public class Inventory {

    @Id
    @Column(name = "product_id", nullable = false)
    private UUID productId;

    @Column(name = "stock", nullable = false)
    private int stock;

    @Column(name = "version", nullable = false)
    private Long version;

    protected Inventory() {
    }

    public UUID getProductId() {
        return productId;
    }

    public int getStock() {
        return stock;
    }

    public Long getVersion() {
        return version;
    }
}