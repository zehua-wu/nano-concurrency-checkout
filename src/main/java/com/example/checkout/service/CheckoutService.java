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

    // @Transactional
    // public CheckoutResponse checkout(CheckoutRequest request) {

    //     // 1. 从数据库读取库存
    //     Inventory inventory = inventoryRepository
    //             .findById(request.productId())
    //             .orElseThrow(() ->
    //                 new ResponseStatusException(
    //                     HttpStatus.NOT_FOUND,
    //                     "Product not found"
    //                 )
    //             );

    //     // 2. 获取当前库存
    //     int currentStock = inventory.getStock();

    //     // 3. 检查库存是否充足
    //     if (currentStock < request.quantity()) {
    //         throw new ResponseStatusException(
    //             HttpStatus.CONFLICT,
    //             "Insufficient stock"
    //         );
    //     }

    //     // 4. 在 Java 内存中计算剩余库存
    //     int newStock = currentStock - request.quantity();


    //     // 实验代码：扩大并发竞争的时间窗口
    //     System.out.printf(
    //         "[%s] currentStock=%d, newStock=%d%n",
    //         Thread.currentThread().getName(),
    //         currentStock,
    //         newStock
    //     );

    //     try {
    //         Thread.sleep(2000);
    //     } catch (InterruptedException e) {
    //         Thread.currentThread().interrupt();
    //         throw new IllegalStateException(e);
    //     }

    //     // 5. 将计算结果写回数据库
    //     int affectedRows = inventoryRepository.updateStock(
    //         request.productId(),
    //         newStock
    //     );

    //     if (affectedRows != 1) {
    //         throw new IllegalStateException(
    //             "Inventory update failed"
    //         );
    //     }

    //     // 6. 创建订单对象
    //     Order order = new Order(
    //         request.userId(),
    //         request.productId(),
    //         request.quantity()
    //     );

    //     // 7. 保存订单
    //     Order savedOrder = orderRepository.save(order);

    //     // 8. 返回结果
    //     return new CheckoutResponse(
    //         savedOrder.getId(),
    //         savedOrder.getUserId(),
    //         savedOrder.getProductId(),
    //         savedOrder.getQuantity()
    //     );
    // }






    /* 
        我们定义了dto，response dto以及request dto，是来帮助我们在service层和controller层之间传递数据的。因为我们不希望直接把entity暴露给controller层，所以我们定义了request dto和response dto来作为中间层。


        我们的checkout的API的类型要是CheckoutResponse类型的，就是说这个method必须返回一个CheckoutResponse类型的对象。CheckoutResponse是一个record类型的类，它有四个属性，分别是id，userId，productId，quantity。我们在service层中创建了一个Order对象，然后把这个Order对象保存到数据库中，然后再从数据库中取出这个Order对象，并把它的属性值传递给CheckoutResponse的构造函数，最后返回这个CheckoutResponse对象。

        同样这个checkout方法的参数是一个CheckoutRequest类型的对象，这个CheckoutRequest对象是从controller层传递过来的，它包含了userId，productId，quantity这三个属性。我们在service层中使用这个CheckoutRequest对象的属性值来创建一个Order对象，然后把这个Order对象保存到数据库中。

    */


    @Transactional 
    public CheckoutResponse checkout(CheckoutRequest request) {
        
        
        // 1. 从数据库读取库存
        Inventory inventory = inventoryRepository
                .findById(request.productId()) // 因为request dto中有productId属性，所以我们可以直接使用request.productId()来获取productId的值，然后传递给findById方法来查询库存信息
                .orElseThrow(() ->
                    new ResponseStatusException(
                        HttpStatus.NOT_FOUND,
                        "Product not found"
                    )
                );

        



        if(inventory.getStock() < request.quantity()){
            throw new ResponseStatusException(
                HttpStatus.CONFLICT,
                "Insufficient stock"
            );
        }
        

        // 扩大并发竞争的时间窗口
        System.out.printf(
            "[%s] currentStock=%d%n",
            Thread.currentThread().getName(),
            inventory.getStock()
        );

        try {
            Thread.sleep(2000);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        }


        // 因为是就是体现single instance的data racing，这里直接找到product id后去更新stock数量，所以直接利用已经在inventory repo层写的updateStock方法就行了，不需要再去计算newStock了，直接使用在repo层定义的去更新库存数量的数据库操作就行了



        inventoryRepository.updateStock(
            request.productId(),
            inventory.getStock() - request.quantity()
        );
        

       

        // 保存订单
        Order order = new Order(
            request.userId(),
            request.productId(),
            request.quantity()
        );

        Order savedOrder = orderRepository.save(order);

        // 8. 返回结果
        return new CheckoutResponse(
            savedOrder.getId(),
            savedOrder.getUserId(),
            savedOrder.getProductId(),
            savedOrder.getQuantity()
        );
    }
}