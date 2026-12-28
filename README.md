# Booking API

An appointment service for clinics, salons and tutors that cannot double-book. Many businesses (tenants) share one
service, and each sees only its own data.

Built with Java 21, Spring Boot 4.2, PostgreSQL 18, Flyway, Thymeleaf and htmx.

![The demo booking page after a booking](docs/demo.png)

## What it does

- Each tenant signs in with an API key. Only a SHA-256 hash of the key is stored.
- Tenants manage resources (a doctor, chair or tutor) and weekly opening hours in the resource's own time zone.
- It lists free slots for a date, including on days when the clocks change.
- It creates, reschedules and cancels bookings.
- An `Idempotency-Key` header makes it safe to retry a booking request.

## Try the demo

You need Docker.

```bash
cp .env.example .env     # then set DB_PASSWORD, and SPRING_PROFILES_ACTIVE=demo
docker compose up --build
```

Open <http://localhost:8081/demo>. The sample clinic and its doctors are invented.

The demo page has no login, so anyone who can open it can book in the sample clinic. Leave
`SPRING_PROFILES_ACTIVE` empty anywhere real; the page then does not exist.

## Use the API

Create a tenant. This prints its id and its API key. The key is shown once and cannot be recovered.

```bash
docker compose run --rm app --create-tenant="My Clinic"
```

If a key is lost or leaked, replace it. The old key stops working at once.

```bash
docker compose run --rm app --replace-key=<tenant id>
# To look up an id:
docker compose exec db psql -U booking -c "select id, name from tenant"
```

Then, with a key (the `date` command below is the Linux version):

```bash
KEY=bk_...
API=http://localhost:8081/api/v1
MONDAY=$(date -d "next monday" +%F)

# Add a doctor, and copy the "id" from the answer
curl -H "X-API-Key: $KEY" -H "Content-Type: application/json" $API/resources \
  -d '{"name": "Dr Rahman", "timeZone": "Asia/Dhaka", "slotMinutes": 30}'
ID=...

# Set the opening hours for the whole week
curl -X PUT -H "X-API-Key: $KEY" -H "Content-Type: application/json" $API/resources/$ID/opening-hours \
  -d '{"windows": [{"day": "MONDAY", "opens": "09:00", "closes": "17:00"}]}'

# List free slots
curl -H "X-API-Key: $KEY" "$API/resources/$ID/slots?date=$MONDAY"

# Book one. Send the same request again and you get the same booking back.
curl -H "X-API-Key: $KEY" -H "Content-Type: application/json" -H "Idempotency-Key: order-1" $API/bookings \
  -d "{\"resourceId\": \"$ID\", \"startsAt\": \"${MONDAY}T10:00:00+06:00\", \"endsAt\": \"${MONDAY}T10:30:00+06:00\",
       \"customerName\": \"Test Customer\", \"customerContact\": \"test@example.com\"}"
```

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

If port 8081 is taken, change `APP_PORT` in `.env`. The database is not opened to your machine. To look inside it, run
`docker compose exec db psql -U booking`.

Interactive docs are at <http://localhost:8081/swagger-ui.html>, and the health check is at `/actuator/health`.

Errors use the RFC 9457 problem details format:

| Status | Meaning |
|---|---|
| 400 | The request is not valid |
| 401 | The API key is missing or wrong |
| 404 | It does not exist, or it belongs to another tenant |
| 409 | The time is already booked, or the booking is cancelled or has already started |
| 422 | Outside opening hours, in the past, on an inactive resource, or an idempotency key reused for a different request |
| 500 | A fault in the service. The cause is logged, not returned |
| 503 | The database is busy, or a lock took more than 2 seconds. Try again, with the same `Idempotency-Key` for a booking |

## How double booking is prevented

PostgreSQL makes the decision, not Java:

```sql
CONSTRAINT booking_no_overlap EXCLUDE USING gist (
    resource_id WITH =,
    tstzrange(starts_at, ends_at, '[)') WITH &&
) WHERE (status <> 'CANCELLED')
```

- `[)` leaves out the end time, so back-to-back bookings are allowed.
- Java never checks "is it free?" first. Two requests could both pass such a check and then both book.
- The service locks the resource row before writing. This is not what prevents double bookings. It prevents
  deadlocks, which PostgreSQL can report when several inserts hit an exclusion constraint at once.

**What we measured**

- 100 simultaneous HTTP requests for one slot: 1 booking and 99 `409` answers. This runs as a test on every push.
- The same test with the constraint removed, run once by hand: all 100 requests succeeded.
- 10 database clients racing for the same 150 slots: 14 deadlocks without the row lock, none with it. This was a
  single manual run, and the number will vary.

## Other design decisions

- **Tenant isolation:** the tenant comes only from the API key, every query includes it, and a foreign key ties each
  booking to a resource of the same tenant. One test calls every endpoint with another tenant's key, and fails if a
  new endpoint is not covered.
- **Daylight saving:** times are stored in UTC and opening hours in local time. An opening time skipped by the clocks
  becomes the moment they change. When an hour happens twice, the window covers both.
- **Privacy:** customer names and contact details are kept out of the logs.

## Known limits

- A tenant has one API key. Replacing it cuts off every program still using the old one, with no overlap period.
- There is no rate limiting.
- The app connects to PostgreSQL as a superuser. A real deployment should give it a role with fewer rights.
- If two people edit the same resource or its opening hours at once, the last save wins without a warning.
- The rule that a started booking cannot be changed is checked in Java only, because it depends on the current time.
- Opening hours are checked in Java only. Changing them leaves existing bookings in place.
- A window cannot cross midnight, and one booking cannot span two windows.
- Bookings can be any length, so they can leave gaps shorter than a slot.
- Idempotency keys do not expire.

## Run the tests

You need Java 21, Maven 3.6.3 or later, and Docker. The tests start a real PostgreSQL with Testcontainers.

```bash
mvn verify
```

## Licence

See [LICENSE](LICENSE).
