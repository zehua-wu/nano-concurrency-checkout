package com.example.checkout.service;

import com.example.checkout.dto.CheckoutRequest;
import com.example.checkout.dto.CheckoutResponse;
import com.example.checkout.entity.Order;
import com.example.checkout.repository.InventoryRepository;
import com.example.checkout.repository.OrderRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class CheckoutServiceTests {

    @Mock
    private InventoryRepository inventoryRepository;

    @Mock
    private OrderRepository orderRepository;

    private CheckoutService checkoutService;

    @BeforeEach
    void setUp() {
        checkoutService = new CheckoutService(inventoryRepository, orderRepository);
    }

    @Test
    void createsOrderWhenStockWasDecreased() {
        UUID userId = UUID.randomUUID();
        UUID productId = UUID.randomUUID();
        CheckoutRequest request = new CheckoutRequest(userId, productId, 2);

        when(inventoryRepository.decreaseStockByProductId(productId, 2)).thenReturn(1);
        when(orderRepository.save(any(Order.class)))
                .thenAnswer(invocation -> invocation.getArgument(0));

        CheckoutResponse response = checkoutService.checkout(request);

        assertEquals(userId, response.userId());
        assertEquals(productId, response.productId());
        assertEquals(2, response.quantity());
        verify(inventoryRepository, never()).existsById(productId);
        verify(orderRepository).save(any(Order.class));
    }

    @Test
    void rejectsCheckoutWhenStockIsInsufficient() {
        UUID productId = UUID.randomUUID();
        CheckoutRequest request = new CheckoutRequest(UUID.randomUUID(), productId, 2);

        when(inventoryRepository.decreaseStockByProductId(productId, 2)).thenReturn(0);
        when(inventoryRepository.existsById(productId)).thenReturn(true);

        ResponseStatusException exception = assertThrows(
                ResponseStatusException.class,
                () -> checkoutService.checkout(request)
        );

        assertEquals(HttpStatus.CONFLICT, exception.getStatusCode());
        verify(orderRepository, never()).save(any(Order.class));
    }

    @Test
    void returnsNotFoundWhenProductDoesNotExist() {
        UUID productId = UUID.randomUUID();
        CheckoutRequest request = new CheckoutRequest(UUID.randomUUID(), productId, 2);

        when(inventoryRepository.decreaseStockByProductId(productId, 2)).thenReturn(0);
        when(inventoryRepository.existsById(productId)).thenReturn(false);

        ResponseStatusException exception = assertThrows(
                ResponseStatusException.class,
                () -> checkoutService.checkout(request)
        );

        assertEquals(HttpStatus.NOT_FOUND, exception.getStatusCode());
        verify(orderRepository, never()).save(any(Order.class));
    }

    @Test
    void rejectsNonPositiveQuantityBeforeAccessingInventory() {
        CheckoutRequest request = new CheckoutRequest(
                UUID.randomUUID(),
                UUID.randomUUID(),
                0
        );

        ResponseStatusException exception = assertThrows(
                ResponseStatusException.class,
                () -> checkoutService.checkout(request)
        );

        assertEquals(HttpStatus.BAD_REQUEST, exception.getStatusCode());
        verify(inventoryRepository, never())
                .decreaseStockByProductId(any(UUID.class), anyInt());
        verify(orderRepository, never()).save(any(Order.class));
    }
}
