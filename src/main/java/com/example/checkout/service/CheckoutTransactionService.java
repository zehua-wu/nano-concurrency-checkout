package com.example.checkout.service;

import com.example.checkout.entity.Inventory;
import com.example.checkout.entity.Order;

import com.example.checkout.repository.InventoryRepository;
import com.example.checkout.repository.OrderRepository;

import com.example.checkout.dto.CheckoutRequest;
import com.example.checkout.dto.CheckoutResponse;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

@Service
public class CheckoutTransactionService {

    private final InventoryRepository inventoryRepository;
    private final OrderRepository orderRepository;

    public CheckoutTransactionService(
            InventoryRepository inventoryRepository,
            OrderRepository orderRepository
    ) {
        this.inventoryRepository = inventoryRepository;
        this.orderRepository = orderRepository;
    }

    @Transactional
    public CheckoutResponse checkout(CheckoutRequest request) {

        // 1. 查询库存
        Inventory inventory = inventoryRepository
                .findById(request.productId())
                .orElseThrow(() ->
                    new ResponseStatusException(
                        HttpStatus.NOT_FOUND,
                        "Product not found"
                    )
                );

        int currentStock = inventory.getStock();

        System.out.printf(
            "[%s] Read stock = %d%n",
            Thread.currentThread().getName(),
            currentStock
        );

        // 2. 检查库存
        if (currentStock < request.quantity()) {
            throw new ResponseStatusException(
                HttpStatus.CONFLICT,
                "Insufficient stock"
            );
        }

        // 3. 计算库存
        int newStock = currentStock - request.quantity();

        // 实验延迟：与上一节保持一致
        try {
            Thread.sleep(2000);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        }

        // 4. 更新库存
        int affectedRows = inventoryRepository.updateStock(
            request.productId(),
            newStock
        );

        if (affectedRows != 1) {
            throw new IllegalStateException(
                "Inventory update failed"
            );
        }

        // 5. 创建订单
        Order order = new Order(
            request.userId(),
            request.productId(),
            request.quantity()
        );

        Order savedOrder = orderRepository.save(order);

        // 6. 返回结果
        return new CheckoutResponse(
            savedOrder.getId(),
            savedOrder.getUserId(),
            savedOrder.getProductId(),
            savedOrder.getQuantity()
        );
    }
}