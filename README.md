# Lab 01 — Checkout Race Condition & Lost Update

本实验基于 Java 17、Spring Boot、Gradle、Spring Data JPA 和 Docker PostgreSQL，研究同一商品被多个用户同时购买时，为什么会发生库存丢失更新（Lost Update）和超卖（Overselling）。

实验分支：`exp/data-racing`

## 1. 实验目的与前提

- 理解 Tomcat 如何使用多个工作线程并发处理 HTTP 请求。
- 理解 Read-Modify-Write（读取、计算、写回）为什么不是一个原子操作。
- 观察 `@Transactional` 为什么不能单独防止超卖。
- 学会使用 curl 并发发送请求，并通过 PostgreSQL 验证业务数据一致性。

当前版本故意不使用 `synchronized`、`ReentrantLock`、CAS、`@Version` 乐观锁、`SELECT FOR UPDATE` 悲观锁或原子条件扣减 SQL。保留 Service 层的 `@Transactional`，以及数据库中的普通 `version` 字段（不参与更新或校验）。

注意：这里所谓的“无锁版本”是指没有主动保护整个库存读写流程的并发控制机制。PostgreSQL 执行 UPDATE 时仍然有自身的行级锁和事务机制，并不是数据库内部完全没有锁。

## 2. 当前代码及 Race Condition 的原因

### 2.1 Repository：普通库存更新

`InventoryRepository.java` 中的库存更新方法：

```java
@Modifying
@Query(value = """
        UPDATE inventory
        SET stock = :newStock
        WHERE product_id = :productId
        """, nativeQuery = true)
int updateStock(
    @Param("productId") UUID productId,
    @Param("newStock") int newStock
);
```

这条 SQL 直接使用 Java 传入的 `newStock` 覆盖数据库中的库存，不会重新读取旧库存并计算，也不会检查当前版本号或库存是否仍然充足。

`affectedRows` 表示 UPDATE 影响的行数。由于 `product_id` 是主键，正常情况下返回 0 或 1。即使一条记录原来的 stock 已经是 0，再执行 `SET stock = 0`，PostgreSQL 也可以返回 1。因此 `affectedRows == 1` 不能证明库存扣减在业务上是正确的。

### 2.2 Service：Read-Modify-Write

`CheckoutService.java` 中的关键流程（省略订单构造及响应代码）：

```java
@Transactional
public CheckoutResponse checkout(CheckoutRequest request) {
    // READ: 读取数据库中的库存
    Inventory inventory = inventoryRepository
            .findById(request.productId())
            .orElseThrow(() -> new ResponseStatusException(
                HttpStatus.NOT_FOUND, "Product not found"
            ));

    int currentStock = inventory.getStock();

    // CHECK: 检查库存是否充足
    if (currentStock < request.quantity()) {
        throw new ResponseStatusException(
            HttpStatus.CONFLICT, "Insufficient stock"
        );
    }

    // MODIFY: 在 Java 内存中计算剩余库存
    int newStock = currentStock - request.quantity();

    // 当前实验在写回前打印库存，并暂停约两秒

    // WRITE: 将计算结果写回数据库
    inventoryRepository.updateStock(request.productId(), newStock);

    // 后续：创建订单、orderRepository.save(order)、返回 CheckoutResponse
}
```

片段展示了读、检查、计算和写回的顺序。完整实现见 [CheckoutService.java](src/main/java/com/example/checkout/service/CheckoutService.java)。

### 2.3 两个请求为什么都会成功？

假设初始库存只有 1 件，用户 A 和用户 B 各购买 1 件。一个可能的执行顺序如下：

| 步骤 | Thread A | Thread B | 数据库已提交库存 | 已提交订单数 |
| --- | --- | --- | ---: | ---: |
| 1 | SELECT，读到 1 | 尚未读取 | 1 | 0 |
| 2 | 检查通过 | SELECT，读到 1 | 1 | 0 |
| 3 | 计算 newStock = 0 | 检查通过，计算 newStock = 0 | 1 | 0 |
| 4 | UPDATE stock = 0 | 等待或尚未执行 UPDATE | 1 | 0 |
| 5 | INSERT order A，COMMIT | 准备 UPDATE | 0 | 1 |
| 6 | 返回 HTTP 201 | UPDATE stock = 0 | 0 | 1 |
| 7 | 完成 | INSERT order B，COMMIT，返回 HTTP 201 | 0 | 2 |

```mermaid
sequenceDiagram
    participant A as Tomcat Thread A
    participant DB as PostgreSQL
    participant B as Tomcat Thread B
    A->>DB: SELECT stock
    DB-->>A: stock = 1
    B->>DB: SELECT stock
    DB-->>B: stock = 1
    Note over A,B: 两个线程都通过库存检查，各自计算 newStock = 0
    A->>DB: UPDATE stock = 0
    A->>DB: INSERT order A
    A->>DB: COMMIT
    B->>DB: UPDATE stock = 0
    B->>DB: INSERT order B
    B->>DB: COMMIT
    Note over DB: stock = 0, orders = 2
```

数据库执行 UPDATE 时会保护正在写入的行。如果 B 在 A 提交前尝试 UPDATE，它可能等待 A 释放行锁。但在默认 `READ COMMITTED` 隔离级别下，A 提交后，B 仍然可以使用早先计算出的 `newStock = 0` 更新同一行。

因此，第二次写入覆盖了第一次扣减的业务效果，最终成功创建了两个订单，而库存只减少一次。这就是 Lost Update。

**为什么没有出现负库存，也会超卖？** 因为两次写入的都是 0。即使数据库有 `CHECK (stock >= 0)`，这个约束也不会拒绝这种更新。

### 2.4 为什么没有自己创建 Thread，API 仍然是并发的？

```text
curl A ──> Tomcat 工作线程 A ──┐
                              ├──> Controller / Service（共享 Bean）
curl B ──> Tomcat 工作线程 B ──┘             │
                                    各自的事务和 JDBC 连接
                                              │
                                    PostgreSQL 同一条库存记录
```

Spring Boot 内嵌 Tomcat 已经管理工作线程池。不同请求可以由不同工作线程同时处理。两个线程各自拥有局部变量 `currentStock`、`newStock`，也通常拥有各自的 Inventory 实体和事务上下文，但它们访问同一条 PostgreSQL 库存记录。

严格来说，本实验是数据库业务层面的 Race Condition，而不是 Java Memory Model 中两个线程对同一个内存变量进行无同步冲突访问的 Data Race。分支名 `exp/data-racing` 沿用实验命名。

### 2.5 为什么 @Transactional 没有解决超卖？

`@Transactional` 保证本次下单的库存更新和订单写入在同一个事务中提交或回滚，但不保证不同事务的整个业务流程互斥执行。

当前数据库默认隔离级别是 `READ COMMITTED`。两个事务可以读取同一个已提交库存，然后各自计算并写回旧值。单个事务的原子性与跨事务 Read-Modify-Write 的并发安全，是两个不同的问题。

## 3. 启动实验

打开 Docker Desktop。在 `nano-concurrency/checkout` 目录开三个 Git Bash 终端。

| 终端 | 用途 |
| --- | --- |
| 1 | 启动 Spring Boot，观察 Tomcat 日志 |
| 2 | 用容器中的 `psql` 创建测试商品，查询库存和订单 |
| 3 | 运行脚本，查看两个 curl 的响应 |

在终端 1 执行以下命令。如果本机使用 Compose 插件，把下文的 `docker-compose` 换成 `docker compose`。

```bash
docker-compose up -d postgres
./gradlew bootRun
```

看到 `Started CheckoutApplication` 后，保持终端 1 运行。应用使用 `http://localhost:8080`，数据库是 `checkout_lab_db`。

## 4. 创建一件测试商品并查询初始状态

在终端 2 的 **Git Bash 提示符**下运行。命令通过 `psql -c` 执行一次 `INSERT`，然后把新商品的 UUID 保存在当前终端的 `product_id` 变量里。

```bash
product_id=$(docker-compose exec -T postgres psql -X -qAt -v ON_ERROR_STOP=1 -U checkout -d checkout_lab_db -c "INSERT INTO inventory (product_id, stock, version) VALUES (gen_random_uuid(), 1, 0) RETURNING product_id;")
printf 'bash scripts/test-checkout-race.sh %s\n' "$product_id"
```

保留终端 2 和它的 `product_id`，查询测试前的状态。

```bash
docker-compose exec -T postgres psql -U checkout -d checkout_lab_db -c "SELECT i.product_id, i.stock, COUNT(o.id) AS order_count, COALESCE(SUM(o.quantity), 0) AS sold_quantity, i.stock + COALESCE(SUM(o.quantity), 0) = 1 AS consistent FROM inventory i LEFT JOIN orders o ON o.product_id = i.product_id WHERE i.product_id = '$product_id' GROUP BY i.product_id, i.stock;"
```

初始状态应为 `stock = 1`、`order_count = 0`、`sold_quantity = 0`、`consistent = t`。

## 5. 发送两个并发请求

把终端 2 打印的那条 `bash scripts/test-checkout-race.sh ...` 命令复制到终端 3 执行。[测试脚本](scripts/test-checkout-race.sh) 用两个后台 curl 进程向 `POST /api/checkout` 发送请求。两个用户各买 1 件，`productId` 相同。脚本等两次请求结束后，分别打印状态码和响应体。

复现时，两边都返回 `HTTP 201 Created`，各有一个不同的 `orderId`。终端 1 也会看到两个 Tomcat 工作线程各读到了 `currentStock=1`。当前实验代码已经在读库存和写回之间暂停约两秒，方便这两个请求重叠。

## 6. 查库并判断结果

等两个 curl 结束后，回到终端 2，重新执行第 4 节的 **查询命令**。如果终端 2 已关闭，从 curl 响应复制 `productId`，在新的 Git Bash 窗口执行 `product_id='这里粘贴完整的 productId'`，再运行查询。查询结果里的 `product_id` 应与响应里的 `productId` 一致。

查两笔订单的明细：

```bash
docker-compose exec -T postgres psql -U checkout -d checkout_lab_db -c "SELECT id, user_id, quantity, created_at FROM orders WHERE product_id = '$product_id' ORDER BY created_at;"
```

| 场景 | HTTP 响应 | 剩余库存 | 订单数 | 已售数量 | 库存一致 |
| --- | --- | ---: | ---: | ---: | --- |
| 测试前 | — | 1 | 0 | 0 | `t` |
| 顺序下单 | 第一次 `201`，第二次 `409` | 0 | 1 | 1 | `t` |
| 并发复现超卖（实测） | 两次 `201` | 0 | 2 | 2 | `f` |

`201` 表示订单已创建，`409` 在这里表示库存不足。库存一致性按 **初始库存 = 剩余库存 + 已售数量** 判断。并发实测中 `1 ≠ 0 + 2`，因此超卖 1 件。如果并发时只看到一个 `201` 和一个 `409`，这次请求可能错开了。重新执行第 4 节创建新商品，再用新的 UUID 测试。

想做顺序对照时，先按第 4 节创建另一个库存为 1 的商品。然后在终端 2 依次执行下面两条 curl，等第一条返回再执行第二条。最后用同一条查询核对结果。

```bash
curl -i http://localhost:8080/api/checkout -H 'Content-Type: application/json' -d "{\"userId\":\"00000000-0000-0000-0000-000000000101\",\"productId\":\"$product_id\",\"quantity\":1}"
curl -i http://localhost:8080/api/checkout -H 'Content-Type: application/json' -d "{\"userId\":\"00000000-0000-0000-0000-000000000102\",\"productId\":\"$product_id\",\"quantity\":1}"
```

### 终端排查

- 如果看到 `stock = 1` 且订单数为 `0`，先核对所查 UUID 与 curl 响应里的 `productId`。
- 如果在交互式 `psql` 里看到 `INSERT 0 1` 每秒出现，按 `Ctrl+C` 停止 `\watch`，再单独输入 `\q` 退出。`\watch` 会重跑查询缓冲区里的语句，粘贴错行时可能反复执行 `INSERT`。回到 Git Bash 后用上面的 `psql -c "SELECT ..."` 查一次即可。

## 7. 实验要点

- Tomcat 可以用两个工作线程并发处理两个正常的 HTTP 请求。两个事务各自读库存，却访问同一条数据库记录。
- 在 `READ COMMITTED` 下，两个事务都可能读到库存 `1` 并各自计算出 `0`。普通 `UPDATE` 会锁住正在修改的行，但第二个事务随后仍然可以把先前算出的 `0` 写入，导致两笔订单只对应一次实际库存扣减。
- `@Transactional` 让单笔订单的库存更新和订单写入一起提交或回滚。跨事务的读取、计算和回写仍然可能交错。
- 判断超卖要把 HTTP 响应和数据库数据对起来。即使剩余库存是 `0`，只要库存加已售数量超过初始库存，就可以判定这次实验发生了超卖。
