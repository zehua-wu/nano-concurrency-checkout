// package com.example.checkout.service;

// import com.example.checkout.entity.Inventory;
// import com.example.checkout.entity.Order;

// import com.example.checkout.repository.InventoryRepository;
// import com.example.checkout.repository.OrderRepository;

// import com.example.checkout.dto.CheckoutRequest;
// import com.example.checkout.dto.CheckoutResponse;

// import org.springframework.stereotype.Service;
// import org.springframework.transaction.annotation.Transactional;
// import org.springframework.http.HttpStatus;
// import org.springframework.web.server.ResponseStatusException;

// @Service
// public class CheckoutService {

//     private final InventoryRepository inventoryRepository;
//     private final OrderRepository orderRepository;

//     public CheckoutService(
//             InventoryRepository inventoryRepository,
//             OrderRepository orderRepository
//     ) {
//         this.inventoryRepository = inventoryRepository;
//         this.orderRepository = orderRepository;
//     }

//     @Transactional
//     public CheckoutResponse checkout(CheckoutRequest request) {

//         // 1. 从数据库读取库存
//         Inventory inventory = inventoryRepository
//                 .findById(request.productId())
//                 .orElseThrow(() ->
//                     new ResponseStatusException(
//                         HttpStatus.NOT_FOUND,
//                         "Product not found"
//                     )
//                 );

//         // 2. 获取当前库存
//         int currentStock = inventory.getStock();

//         // 3. 检查库存是否充足
//         if (currentStock < request.quantity()) {
//             throw new ResponseStatusException(
//                 HttpStatus.CONFLICT,
//                 "Insufficient stock"
//             );
//         }

//         // 4. 在 Java 内存中计算剩余库存
//         int newStock = currentStock - request.quantity();


//         // 实验代码：扩大并发竞争的时间窗口
//         System.out.printf(
//             "[%s] currentStock=%d, newStock=%d%n",
//             Thread.currentThread().getName(),
//             currentStock,
//             newStock
//         );

//         try {
//             Thread.sleep(2000);
//         } catch (InterruptedException e) {
//             Thread.currentThread().interrupt();
//             throw new IllegalStateException(e);
//         }

//         // 5. 将计算结果写回数据库
//         int affectedRows = inventoryRepository.updateStock(
//             request.productId(),
//             newStock
//         );

//         if (affectedRows != 1) {
//             throw new IllegalStateException(
//                 "Inventory update failed"
//             );
//         }

//         // 6. 创建订单对象
//         Order order = new Order(
//             request.userId(),
//             request.productId(),
//             request.quantity()
//         );

//         // 7. 保存订单
//         Order savedOrder = orderRepository.save(order);

//         // 8. 返回结果
//         return new CheckoutResponse(
//             savedOrder.getId(),
//             savedOrder.getUserId(),
//             savedOrder.getProductId(),
//             savedOrder.getQuantity()
//         );
//     }
// }




package com.example.checkout.service;

import com.example.checkout.dto.CheckoutRequest;
import com.example.checkout.dto.CheckoutResponse;

import org.springframework.stereotype.Service;

@Service
public class CheckoutService {

    private final Object checkoutLock = new Object();

    private final CheckoutTransactionService transactionService;

    public CheckoutService(
            CheckoutTransactionService transactionService
    ) {
        this.transactionService = transactionService;
    }

    public CheckoutResponse checkout(CheckoutRequest request) {

        String threadName = Thread.currentThread().getName();

        System.out.printf(
            "[%s] Trying to acquire lock%n",
            threadName
        );

        synchronized (checkoutLock) {

            System.out.printf(
                "[%s] Lock acquired%n",
                threadName
            );

            try {

                CheckoutResponse response =
                        transactionService.checkout(request);

                System.out.printf(
                    "[%s] Transaction committed%n",
                    threadName
                );

                return response;

            } finally {

                System.out.printf(
                    "[%s] Leaving synchronized block%n",
                    threadName
                );
            }
        }
    }
}