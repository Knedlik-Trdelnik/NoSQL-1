# Лабораторная №4 — Neo4j, вариант 125

PostgreSQL (пользователи, аудитории, слоты), MongoDB (заявки) и Redis (временный статус) остаются источниками истины. Neo4j — восстанавливаемая проекция. При изменении заявки приложение повторно upsert-ит граф из сохраненного состояния; `/api/graph/rebuild` повторяет синхронизацию целиком.

## Запуск

```powershell
docker compose -f docker-compose.neo4j.yml up -d
$env:NEO4J_URI='bolt://localhost:7687'
$env:NEO4J_USERNAME='neo4j'
$env:NEO4J_PASSWORD='<пароль из .env compose-сервера>'
.
mvnw.cmd spring-boot:run
```

После запуска вызовите `POST /api/graph/rebuild` с JWT администратора.

## Граф

Вершины: `User(userId)`, `Classroom(classroomId)`, `TimeSlot(slotId)`, `Booking(bidId)`, `Tag(name lowercase)`. Ограничения уникальности создаются при старте сервиса. Рёбра имеют детерминированный `relId`: `CREATED`, `FOR_ROOM`, `IN_SLOT`, `TAGGED`, `INTERACTED`. Заявки имеют свойства `status`, `createdAt`, `updatedAt`, `requestNumber`; пароли пользователей не передаются.

API: `GET /api/graph/common-neighbors?a=1&b=2`, `GET /api/graph/similarity?a=1&b=2`, `GET /api/graph/users/{id}/similar`, `GET /api/graph/users/{id}/recommendations`, `POST /api/graph/rebuild`.

## Эксперимент индекса

Используйте из Neo4j Browser запрос по `Booking.requestNumber`, снимите `PROFILE` до и после индекса. Заполняйте разными уникальными значениями, перед каждым замером выполните прогрев, затем 30 запусков; медиану и p95 вычислите отдельно. Индекс создаётся так:

```cypher
PROFILE MATCH (u:User)-[:CREATED]->(b:Booking {requestNumber: $n})-[:FOR_ROOM]->(c:Classroom)
RETURN u.userId, b.status, c.name;
CREATE INDEX booking_request_number IF NOT EXISTS FOR (b:Booking) ON (b.requestNumber);
CALL db.awaitIndexes();
```

Для 10k/100k/500k синтетических заявок вносите метку `synthetic:true`, не трогайте реальные заявки. Записывайте latency, `db hits`, количество затронутых вершин и рёбер для обоих планов. Сравнивайте `NodeByLabelScan` с фильтром и `NodeIndexSeek`. Фактические измерения нужно снять в запущенном Neo4j; таблицу нельзя заполнять выдуманными значениями.
