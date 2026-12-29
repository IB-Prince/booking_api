# Booking API

[![CI](https://github.com/IB-Prince/booking_api/actions/workflows/ci.yml/badge.svg)](https://github.com/IB-Prince/booking_api/actions/workflows/ci.yml)

An appointment service for clinics, salons and tutors that cannot double-book, even when 100 requests for the
same slot arrive at once.

**Live demo:** <https://bookingapi-production-558170e4.up.railway.app/demo>

The clinic is invented, and its bookings are deleted every night. Please don't enter real details.

![The demo booking page, confirming a booking](docs/demo.png)

Built with Java 21, Spring Boot 4.2, PostgreSQL 18, Flyway, Thymeleaf and htmx.

## The problem

Two people open the same doctor's page and both see 10:00 as free. Both press "Book". If the software
first checks that the slot is free and then saves the booking, both checks can pass before either booking is saved, and
two people arrive at 10:00.

This service makes that impossible. It also handles the problems around it:

- **Many businesses, one service.** Each business (a tenant) has its own API key and sees only its own data.
- **Unreliable networks.** An `Idempotency-Key` header makes it safe to send the same booking request again.
- **Clock changes.** Opening hours are kept in local time and bookings in UTC, so slots are right on days when the
  clocks change.

## Architecture

One Spring Boot application and one PostgreSQL database.

```mermaid
flowchart LR
    client["API client"] -->|"X-API-Key"| filter["API key check<br/>finds the tenant"]
    browser["Browser"] --> demo["Demo page<br/>only with the demo profile"]

    subgraph app["Spring Boot application"]
        filter --> controllers["REST controllers"]
        controllers --> services["Booking and resource services<br/>opening hours, time zones, idempotency"]
        demo --> services
    end

    services -->|"lock the resource, then insert"| db[("PostgreSQL<br/>refuses overlapping bookings")]
```

The code is organised by feature: [`tenant`](src/main/java/dev/bookingapi/tenant),
[`resource`](src/main/java/dev/bookingapi/resource), [`booking`](src/main/java/dev/bookingapi/booking) and
[`demo`](src/main/java/dev/bookingapi/demo).

## The hardest decision: let the database say no

Java never asks "is this slot free?" before booking. It tries to insert, and
[a PostgreSQL constraint](src/main/resources/db/migration/V4__create_booking.sql) refuses any overlap:

```sql
CONSTRAINT booking_no_overlap EXCLUDE USING gist (
    resource_id WITH =,
    tstzrange(starts_at, ends_at, '[)') WITH &&
) WHERE (status <> 'CANCELLED')
```

The rule holds however many copies of the application run, and even for SQL typed by hand. `[)` leaves out the end time,
so back-to-back bookings are allowed. The API turns a refusal into a `409`.

**What it costs**

- The service depends on PostgreSQL and its `btree_gist` extension, so the tests need a real PostgreSQL too.
- Simultaneous inserts can deadlock on such a constraint. To avoid that, the service locks the resource row first, so
  bookings for one doctor are written one at a time. Different doctors do not wait for each other.
- A request that waits more than 2 seconds for a lock gets a `503` and can try again.

## How the tests prove it

[One test](src/test/java/dev/bookingapi/booking/BookingApiTest.java) sends 100 HTTP requests for the same slot at the
same moment, to the real application and a real PostgreSQL. It runs on every push.

| | Booked (`201`) | Refused (`409`) |
|---|---|---|
| As built | 1 | 99 |
| With the constraint removed, run by hand | 100 | 0 |

The second row matters most: it shows that the test can fail, and that the constraint is what prevents double booking.

Another test calls every `/api` endpoint that takes an id with another tenant's key, and fails if a new endpoint is not
covered.

## Run it

You need Docker.

```bash
git clone https://github.com/IB-Prince/booking_api.git && cd booking_api
```

```bash
cp .env.example .env && SPRING_PROFILES_ACTIVE=demo docker compose up --build
```

Then open <http://localhost:8081/demo>. The clinic and its doctors are invented, and its bookings are deleted
every night and each time the app starts. The demo page has no login, so leave the `demo` profile off anywhere real.

To run the tests you need Java 21, Maven 3.6.3 or later, and Docker:

```bash
mvn verify
```

## Use the API

These examples use Bash and `jq`, and the Linux version of `date`. With the service running, open a second terminal in
the same folder and create a tenant. Its key is shown only once, so this keeps it in a variable:

```bash
KEY=$(docker compose run --rm -T app --create-tenant="My Clinic" | grep -o 'bk_.*')
```

Add a doctor who works on Mondays, then list the free slots:

```bash
API=http://localhost:8081/api/v1
HEADERS=(-H "X-API-Key: $KEY" -H "Content-Type: application/json")
MONDAY=$(date -d "next monday" +%F)

ID=$(curl -s "${HEADERS[@]}" $API/resources \
  -d '{"name": "Dr Rahman", "timeZone": "Asia/Dhaka", "slotMinutes": 30}' | jq -r .id)

curl -s "${HEADERS[@]}" -X PUT $API/resources/$ID/opening-hours \
  -d '{"windows": [{"day": "MONDAY", "opens": "09:00", "closes": "17:00"}]}' | jq

curl -s "${HEADERS[@]}" "$API/resources/$ID/slots?date=$MONDAY" | jq
```

Book 10:00:

```bash
BOOKING='{"resourceId": "'$ID'", "startsAt": "'$MONDAY'T10:00:00+06:00", "endsAt": "'$MONDAY'T10:30:00+06:00",
  "customerName": "Test Customer", "customerContact": "test@example.com"}'

curl -s "${HEADERS[@]}" -H "Idempotency-Key: order-1" $API/bookings -d "$BOOKING" | jq
```

Send that last command again and you get the same booking back, not a second one. Without the key it counts as a new
request, and is refused:

```bash
curl -s "${HEADERS[@]}" $API/bookings -d "$BOOKING" | jq
```

```json
{
  "detail": "This time is already booked. Choose another slot.",
  "status": 409,
  "title": "Conflict"
}
```

Interactive docs are at <http://localhost:8081/swagger-ui.html>, and the health check is at
<http://localhost:8081/actuator/health>.

<details>
<summary>All endpoints, error codes and replacing a lost key</summary>

| Method and path | Purpose |
|---|---|
| `POST`, `GET /api/v1/resources` | Create, list |
| `GET`, `PUT /api/v1/resources/{id}` | Read, update or deactivate |
| `GET`, `PUT /api/v1/resources/{id}/opening-hours` | Read or replace the week |
| `GET /api/v1/resources/{id}/slots?date=` | Free slots on a local date |
| `POST /api/v1/bookings` | Create |
| `GET /api/v1/bookings?date=` | One local day, optionally for one `resourceId` |
| `GET`, `PATCH /api/v1/bookings/{id}` | Read, reschedule |
| `POST /api/v1/bookings/{id}/cancel` | Cancel |

Errors use the RFC 9457 problem details format.

| Status | Meaning |
|---|---|
| 400 | The request is not valid |
| 401 | The API key is missing or wrong |
| 404 | It does not exist, or it belongs to another tenant |
| 409 | The time is already booked, or the booking is cancelled or has already started |
| 422 | Outside opening hours, in the past, on an inactive resource, or an idempotency key reused for a different request |
| 500 | A fault in the service. The cause is logged, not returned |
| 503 | The database is busy, or a lock took more than 2 seconds. Try again, with the same `Idempotency-Key` for a booking |

If a key is lost or leaked, find the tenant's id and replace the key. The old one stops working at once.

```bash
docker compose exec db psql -U booking -c "select id, name from tenant"
```

```bash
docker compose run --rm app --replace-key=<tenant id>
```

If port 8081 is taken, change `APP_PORT` in `.env`.

</details>

## Known limits

**Security and operations**

- Only the `demo` profile limits how often each visitor can call the service. Without it there is no rate limiting, so
  one very busy tenant can slow down the others.
- A tenant has one API key. Replacing it cuts off every program still using the old one, with no overlap period.
- With Docker Compose, the app connects to PostgreSQL as a superuser. The live demo uses a role with fewer rights, and
  so should any real deployment.
- Idempotency keys do not expire.

**Booking rules**

- Opening hours are checked in Java only. Changing them leaves existing bookings in place.
- The rule that a started booking cannot be changed is also in Java only, because it depends on the current time.
- If two people edit the same resource or its opening hours at once, the last save wins without a warning.
- A window cannot cross midnight, and one booking cannot span two windows.
- Bookings can be any length, so they can leave gaps shorter than a slot.

## Licence

[MIT](LICENSE)
