
package com.example.checkout.dto;

import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import java.util.UUID;


public record CheckoutRequest(
    @NotNull
    UUID userId,

    @NotNull
    UUID productId,

    @NotNull
    @Positive
    Integer quantity
) {

}
