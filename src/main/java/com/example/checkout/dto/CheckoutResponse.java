package com.example.checkout.dto;

import java.util.UUID;

public record CheckoutResponse(
    UUID orderId,
    UUID userId,
    UUID productId,
    int quantity
) {
}