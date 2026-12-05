package com.example.checkout.service;

import com.example.checkout.dto.CheckoutRequest;
import com.example.checkout.dto.CheckoutResponse;
import com.example.checkout.entity.Order;
import com.example.checkout.repository.InventoryRepository;
import com.example.checkout.repository.OrderRepository;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

@Service
public class CheckoutService {

    private final InventoryRepository inventoryRepository;
    private final OrderRepository orderRepository;

    public CheckoutService(
            InventoryRepository inventoryRepository,
            OrderRepository orderRepository
    ) {
        this.inventoryRepository = inventoryRepository;
        this.orderRepository = orderRepository;
    }

    @Transactional
    public CheckoutResponse checkout(CheckoutRequest request) {
        if (request.quantity() == null || request.quantity() <= 0) {
            throw new ResponseStatusException(
                    HttpStatus.BAD_REQUEST,
                    "Quantity must be positive"
            );
        }

        int affectedRows = inventoryRepository.decreaseStockByProductId(
                request.productId(),
                request.quantity()
        );

        if (affectedRows == 0) {
            if (!inventoryRepository.existsById(request.productId())) {
                throw new ResponseStatusException(
                        HttpStatus.NOT_FOUND,
                        "Product not found"
                );
            }

            throw new ResponseStatusException(
                    HttpStatus.CONFLICT,
                    "Insufficient stock"
            );
        }

        Order order = new Order(
                request.userId(),
                request.productId(),
                request.quantity()
        );
        Order savedOrder = orderRepository.save(order);

        return new CheckoutResponse(
                savedOrder.getId(),
                savedOrder.getUserId(),
                savedOrder.getProductId(),
                savedOrder.getQuantity()
        );
    }
}
