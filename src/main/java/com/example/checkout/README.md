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
@Modifying(flushAutomatically = true, clearAutomatically = true)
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

    // 实验时可在此插入日志和 Thread.sleep(2000)

    // WRITE: 将计算结果写回数据库
    int affectedRows = inventoryRepository.updateStock(
        request.productId(), newStock
    );

    if (affectedRows != 1) {
        throw new IllegalStateException("Inventory update failed");
    }

    // 后续：创建订单、orderRepository.save(order)、返回 CheckoutResponse
}
```

以上是原理展示片段，不是完整可编译的方法；保留项目中原有的订单创建和返回逻辑即可。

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

## 3. 实验环境与准备

在项目根目录 `nano-concurrency/checkout` 下执行命令。建议使用三个 Git Bash Terminal：

| Terminal | 用途 |
| --- | --- |
| 1 | 运行 Spring Boot，观察服务端日志 |
| 2 | 进入 Docker 中的 PostgreSQL，检查和重置数据 |
| 3 | 发送 curl 请求 |

本项目启动日志显示实际使用的数据库是 `checkout_lab_db`，不是此前教程中的 `checkout_db`。下面以 Compose 服务名 `postgres`、数据库用户 `checkout`、API 端口 `8080`、测试商品 UUID `00000000-0000-0000-0000-000000000001` 为例。如果本地配置有所变化，以 `application.yml` 和数据库中的实际数据为准。

### 3.1 增大竞态出现的概率（可选，仅用于实验）

在 Service 中计算 `newStock` 后、调用 `updateStock()` 前加入：

```java
System.out.printf(
    "[%s] currentStock=%d, newStock=%d%n",
    Thread.currentThread().getName(),
    currentStock,
    newStock
);

try {
    Thread.sleep(2000);
} catch (InterruptedException e) {
    Thread.currentThread().interrupt();
    throw new IllegalStateException(e);
}
```

`Thread.sleep(2000)` 暂停当前 Tomcat 工作线程约两秒，为其他请求提供读取相同旧库存的机会。它不会创建新线程，也不是锁。事务及已经持有的资源不会因为 sleep 自动释放。

这个延迟只是为了提高复现概率，并不能严格保证线程执行顺序。正式压测或正常业务代码应移除它。

### 3.2 启动后端（Terminal 1）

```bash
docker compose up -d
docker compose ps
./gradlew bootRun
```

看到 `Started CheckoutApplication` 和 Tomcat 监听 8080 端口后，保持 Terminal 1 运行。修改 Java 代码后，先用 Ctrl+C 停止旧进程，再重新启动。

### 3.3 连接数据库（Terminal 2）

```bash
docker compose exec postgres psql -U checkout -d checkout_lab_db
```

命令解释：

| 参数 | 含义 |
| --- | --- |
| `docker compose exec` | 在正在运行的 Compose 服务容器中执行命令 |
| `postgres` | compose.yaml 中的服务名，不一定是容器名 |
| `psql` | PostgreSQL 命令行客户端 |
| `-U checkout` | 使用 checkout 数据库用户 |
| `-d checkout_lab_db` | 连接指定数据库 |

进入 psql 后，执行：

```sql
SELECT current_database(), current_user;
SHOW transaction_isolation;
```

查看表和表结构：

```text
\dt
\d inventory
\d orders
```

查看数据：

```sql
SELECT * FROM inventory;
SELECT * FROM orders;
```

`\dt`、`\d`、`\q` 是 psql 客户端命令，不是 SQL，不需要分号；普通 SQL 语句需要分号。输入 `\q` 即可退出 psql。

### 3.4 重置本次实验数据

在没有其他下单请求执行时，进入 psql 后运行以下 SQL。它会删除指定测试商品的历史订单，只用于本地实验数据库。

```sql
BEGIN;

DELETE FROM orders
WHERE product_id = '00000000-0000-0000-0000-000000000001';

UPDATE inventory
SET stock = 1, version = 0
WHERE product_id = '00000000-0000-0000-0000-000000000001';

COMMIT;
```

检查 UPDATE 返回 `UPDATE 1`，并确认测试商品库存为 1、version 为 0、没有关联订单。如果商品不存在，请先检查 `data.sql` 或使用数据库中实际存在的商品 UUID。

```sql
SELECT * FROM inventory
WHERE product_id = '00000000-0000-0000-0000-000000000001';

SELECT * FROM orders
WHERE product_id = '00000000-0000-0000-0000-000000000001';
```

## 4. 实验 A：顺序执行（Sequential Checkout）

在 Terminal 3 中发送第一个请求：

```bash
curl -i -X POST http://localhost:8080/api/checkout \
  -H "Content-Type: application/json" \
  -d '{
    "userId":"00000000-0000-0000-0000-000000000101",
    "productId":"00000000-0000-0000-0000-000000000001",
    "quantity":1
  }'
```

等待返回结果，再发送第二个请求：

```bash
curl -i -X POST http://localhost:8080/api/checkout \
  -H "Content-Type: application/json" \
  -d '{
    "userId":"00000000-0000-0000-0000-000000000102",
    "productId":"00000000-0000-0000-0000-000000000001",
    "quantity":1
  }'
```

预期：A 返回 HTTP 201，B 返回 HTTP 409；库存为 0，只产生 1 个订单。说明顺序执行时业务逻辑正确。

## 5. 实验 B：并发执行（Concurrent Checkout）

先重新执行第 3.4 节的重置 SQL，将测试商品库存恢复为 1，删除其订单。

然后在 Terminal 3 中一次性粘贴下面的 Git Bash 命令：

```bash
curl -s -o /dev/null -w "User A: HTTP %{http_code}\n" \
  -X POST http://localhost:8080/api/checkout \
  -H "Content-Type: application/json" \
  -d '{
    "userId":"00000000-0000-0000-0000-000000000101",
    "productId":"00000000-0000-0000-0000-000000000001",
    "quantity":1
  }' &

curl -s -o /dev/null -w "User B: HTTP %{http_code}\n" \
  -X POST http://localhost:8080/api/checkout \
  -H "Content-Type: application/json" \
  -d '{
    "userId":"00000000-0000-0000-0000-000000000102",
    "productId":"00000000-0000-0000-0000-000000000001",
    "quantity":1
  }' &

wait
```

### 5.1 curl 与 Bash 参数说明

| 命令/参数 | 含义 |
| --- | --- |
| `curl` | 命令行 HTTP 客户端 |
| `-X POST` | 指定 HTTP 请求方法为 POST（这里也可由 `-d` 隐式指定） |
| `-H "Content-Type: application/json"` | 告诉服务器请求 Body 为 JSON |
| `-d '...'` | 设置请求 Body；外层单引号让 Bash 保留 JSON 中的双引号 |
| `-i` | 显示 HTTP 响应头以及响应 Body |
| `-s` | 静默模式，不显示进度条和 curl 错误提示 |
| `-o /dev/null` | 丢弃响应 Body，避免输出大量 JSON |
| `-w "...%{http_code}\n"` | 请求结束后按指定格式输出 HTTP 状态码；`\n` 为换行 |
| 行尾 `\` | Bash 续行符，表示命令还没结束 |
| 行尾 `&` | 后台启动当前命令，不等待它结束就执行下一条命令 |
| `wait` | 等待当前 shell 的后台任务完成 |

两条 curl 命令在两个客户端进程中并发执行，Tomcat 可以使用两个工作线程处理它们。`&` 不保证它们在完全相同的时刻到达服务器。

注意：userId 和 productId 使用 UUID，所以 JSON 中必须用合法的 UUID 字符串；quantity 是整数。测试用户 ID 不需要事先存在，因为当前实验没有用户表。

### 5.2 输出交错现象

本次已观察到的实际 curl 输出：

```text
[1] 2243
[2] 2252
UUsseerr  AB::  HHTTTTPP  220011
```

`[1]`、`[2]` 是 Bash 的后台任务编号，后面的数字是进程 ID（不同运行会变化）。两个 curl 同时向同一个 Terminal 写入字符，因此输出出现交错；其中两个状态码均为 201。

正常分行的输出应该类似：

```text
User A: HTTP 201
User B: HTTP 201
```

如果希望避免终端输出交错，可以分别将两个请求的输出重定向到 `a.result` 和 `b.result`（将原命令行尾的 `&` 分别改成 `> a.result &` 和 `> b.result &`），等待完成后再执行 `cat a.result b.result`。遇到 HTTP 500 时，去掉 `-o /dev/null`，使用 `-i` 查看响应 Body，并检查 Spring Boot 异常日志。

### 5.3 服务端日志（预期示例）

如果添加了第 3.1 节的日志，可在 Terminal 1 中观察：

```text
[http-nio-8080-exec-1] currentStock=1, newStock=0
[http-nio-8080-exec-2] currentStock=1, newStock=0
```

线程编号及日志顺序可能不同。关键是确认两个线程都在写回之前读到了 1。两个 201 已经观察到，但最终数据库状态仍需通过下一节 SQL 验证。

## 6. 在 PostgreSQL 中验证实验结果

在 Terminal 2 的 psql 中执行：

```sql
SELECT * FROM inventory
WHERE product_id = '00000000-0000-0000-0000-000000000001';

SELECT * FROM orders
WHERE product_id = '00000000-0000-0000-0000-000000000001';

SELECT COUNT(*) AS order_count,
       COALESCE(SUM(quantity), 0) AS sold_quantity
FROM orders
WHERE product_id = '00000000-0000-0000-0000-000000000001';
```

- `COUNT(*)`：订单记录数量。
- `SUM(quantity)`：实际卖出的商品数量；一个订单可能包含多件商品。
- `COALESCE(..., 0)`：没有订单时将 SUM 返回的 NULL 转为 0。

假设初始库存为 1、订单为空，预期对照结果：

| 指标 | 实验 A：顺序执行 | 实验 B：复现竞态后 |
| --- | ---: | ---: |
| 请求数 | 2 | 2 |
| HTTP 201 | 1 | 2 |
| HTTP 409 | 1 | 0 |
| 剩余库存 | 0 | 0 |
| version | 0 | 0 |
| 订单数 | 1 | 2 |
| 实际售出数量 | 1 | 2 |
| 超卖数量 | 0 | 1 |

### 6.1 一条 SQL 检查库存一致性

在没有补货、取消订单等额外操作的本次实验中，应满足：

```text
初始库存 = 剩余库存 + 已售商品数量
```

使用以下 SQL 直接验证（初始库存为 1；以后调整库存时记得同步修改查询中的初始值）：

```sql
SELECT
    i.product_id,
    1 AS initial_stock,
    i.stock AS remaining_stock,
    COUNT(o.id) AS order_count,
    COALESCE(SUM(o.quantity), 0) AS sold_quantity,
    i.stock + COALESCE(SUM(o.quantity), 0) = 1 AS consistent
FROM inventory i
LEFT JOIN orders o ON i.product_id = o.product_id
WHERE i.product_id = '00000000-0000-0000-0000-000000000001'
GROUP BY i.product_id, i.stock;
```

顺序实验预期 `consistent = true`；成功复现并发超卖后，预期 `consistent = false`，因为 `0 + 2 != 1`。

如果并发实验只返回一个 201 和一个 409，说明这一次没有发生目标竞态，不能据此认定代码已经线程安全。重置数据后再试，或检查是否在读写之间加入了实验延迟、是否已经关闭原子扣减及版本校验。

## 7. 实验结论

- Tomcat 可以在没有手动创建 Thread 的情况下并发执行 CheckoutService。
- Java 局部变量不共享，并不代表整个业务操作是并发安全的，因为数据库库存记录是共享资源。
- SELECT、Java 中计算库存、UPDATE 是分开的操作。普通 UPDATE 的行锁只能保护写入过程，不能修复使用旧库存计算出的错误结果。
- `@Transactional` 可以保证单次下单中的库存更新与订单写入一起提交或回滚，但不能独自防止这种跨事务丢失更新。
- 当前分支故意保留这个问题，后续将通过 `synchronized`、`ReentrantLock`、数据库悲观锁、乐观锁和原子条件 UPDATE 逐步解决，并复用同一套测试验证。

后续 CAS / AtomicInteger 和 AQS 实验将重点解释 JVM 内存中的原子操作与同步机制。它们与数据库记录的并发控制不是同一层的问题，不能简单地用一个 AtomicInteger 就替代数据库事务和库存一致性设计。

---

本 README 根据当前实验代码、数据库启动日志及已观察到的两个 HTTP 201 整理。数据库最终结果和服务端示例日志属于待验证的预期值，不是已记录的实测结果。
