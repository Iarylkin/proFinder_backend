package io.github.strogolsky.profinder.api;

import io.github.strogolsky.profinder.api.Users.User;
import io.github.strogolsky.profinder.core.search.OrderSearchDto;
import io.quarkus.test.junit.QuarkusTest;
import io.restassured.response.ValidatableResponse;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

import java.time.LocalDateTime;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static io.restassured.RestAssured.given;
import static org.hamcrest.Matchers.contains;
import static org.hamcrest.Matchers.empty;
import static org.hamcrest.Matchers.equalTo;
import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.lessThanOrEqualTo;
import static org.hamcrest.Matchers.notNullValue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.verify;

/** Orders: {@code /api/v1/orders}. Every change of an order is saved to the search index. */
@QuarkusTest
class OrderResourceTest extends ApiTestBase {

    private static final String PROBLEM_JSON = "application/problem+json";

    // ---- create ----

    @Test
    void customerCreatesAnOrderAndItIsIndexed() {
        User customer = Users.customer();
        Mockito.clearInvocations(orderSearch);

        ValidatableResponse response = Orders.create(customer, Map.of());

        response.statusCode(201)
                .body("id", notNullValue())
                .body("customerId", equalTo(customer.id().toString()))
                .body("status", equalTo("CREATED"))
                .body("title", equalTo("Fix the kitchen sink"))
                .body("price", equalTo(100))
                .body("location.name", equalTo("Prague"))
                .body("categories.name", contains("Haircut"));
        verify(orderSearch).save(any(OrderSearchDto.class));
    }

    @Test
    void orderCannotBeCreatedWithoutAToken() {
        ValidatableResponse response = given().contentType("application/json").body(Orders.body(Map.of()))
                .post(API + "/orders").then();

        response.statusCode(401);
    }

    @Test
    void professionalCannotCreateAnOrder() {
        User professional = Users.professional();

        ValidatableResponse response = Orders.create(professional, Map.of());

        response.statusCode(403).body("code", equalTo("FORBIDDEN"));
    }

    @Test
    void shortTitleIsValidationError() {
        ValidatableResponse response = Orders.create(Users.customer(), Map.of("title", "abc"));

        response.statusCode(400).contentType(PROBLEM_JSON).body("code", equalTo("VALIDATION_ERROR"));
    }

    @Test
    void shortDescriptionIsValidationError() {
        ValidatableResponse response = Orders.create(Users.customer(), Map.of("description", "too short"));

        response.statusCode(400).body("code", equalTo("VALIDATION_ERROR"));
    }

    @Test
    void titleWithControlCharactersIsValidationError() {
        ValidatableResponse response = Orders.create(Users.customer(), Map.of("title", "Fix the\u0000 sink"));

        response.statusCode(400).body("code", equalTo("VALIDATION_ERROR"));
    }

    @Test
    void zeroPriceIsValidationError() {
        ValidatableResponse response = Orders.create(Users.customer(), Map.of("price", 0));

        response.statusCode(400).body("code", equalTo("VALIDATION_ERROR"));
    }

    @Test
    void priceAboveTheLimitIsValidationError() {
        ValidatableResponse response = Orders.create(Users.customer(), Map.of("price", 1_000_001));

        response.statusCode(400).body("code", equalTo("VALIDATION_ERROR"));
    }

    @Test
    void deadlineInThePastIsValidationError() {
        ValidatableResponse response = Orders.create(Users.customer(),
                Map.of("deadline", LocalDateTime.now().minusDays(1).toString()));

        response.statusCode(400).body("code", equalTo("VALIDATION_ERROR"));
    }

    @Test
    void unknownCategoryIsNotFound() {
        ValidatableResponse response = Orders.create(Users.customer(),
                Map.of("categoryIds", List.of(UUID.randomUUID())));

        response.statusCode(404).body("code", equalTo("NOT_FOUND"));
    }

    // ---- read ----

    @Test
    void authenticatedUserReadsAnOrderById() {
        UUID orderId = Orders.createOrder(Users.customer());

        ValidatableResponse response = Users.as(Users.professional()).get(API + "/orders/" + orderId).then();

        response.statusCode(200).body("id", equalTo(orderId.toString())).body("version", notNullValue());
    }

    @Test
    void orderNeedsAToken() {
        UUID orderId = Orders.createOrder(Users.customer());

        ValidatableResponse response = given().get(API + "/orders/" + orderId).then();

        response.statusCode(401);
    }

    @Test
    void listOfOrdersNeedsAToken() {
        ValidatableResponse response = given().get(API + "/orders").then();

        response.statusCode(401);
    }

    @Test
    void unknownOrderIsNotFound() {
        ValidatableResponse response = Users.as(Users.customer()).get(API + "/orders/" + UUID.randomUUID()).then();

        response.statusCode(404).body("code", equalTo("NOT_FOUND"));
    }

    @Test
    void idThatIsNotAUuidIsNotFound() {
        ValidatableResponse response = Users.as(Users.customer()).get(API + "/orders/not-a-uuid").then();

        response.statusCode(404);
    }

    @Test
    void listIsPagedAndDoesNotUseTheSearchWithoutFilters() {
        Orders.createOrder(Users.customer());
        Orders.createOrder(Users.customer());
        Mockito.clearInvocations(orderSearch);

        ValidatableResponse response = Users.as(Users.customer()).queryParam("page", 1).queryParam("size", 1).get(API + "/orders").then();

        response.statusCode(200).body("$", hasSize(lessThanOrEqualTo(1))).body("[0].id", notNullValue());
        Mockito.verifyNoInteractions(orderSearch);
    }

    @Test
    void filtersGoToTheSearchIndex() {
        Mockito.clearInvocations(orderSearch);

        ValidatableResponse response = Users.as(Users.customer()).queryParam("query", "sink").get(API + "/orders").then();

        response.statusCode(200).body("$", empty());
        verify(orderSearch).search(Mockito.eq("sink"), Mockito.any(), Mockito.any(), Mockito.eq(1), Mockito.eq(20));
    }

    // ---- update ----

    @Test
    void ownerChangesTheOrderAndItIsIndexed() {
        User customer = Users.customer();
        UUID orderId = Orders.createOrder(customer);
        long before = Orders.orderVersion(customer, orderId);
        Mockito.clearInvocations(orderSearch);

        ValidatableResponse response = update(customer, orderId, Map.of("title", "New title for the order", "price", 250));

        response.statusCode(200)
                .body("title", equalTo("New title for the order"))
                .body("price", equalTo(250))
                .body("description", equalTo("The sink leaks under the cabinet, needs a new pipe"))
                .body("version", equalTo((int) before + 1));
        verify(orderSearch).save(any(OrderSearchDto.class));
    }

    @Test
    void ownerCancelsTheOrder() {
        User customer = Users.customer();
        UUID orderId = Orders.createOrder(customer);

        ValidatableResponse response = update(customer, orderId, Map.of("status", "CANCELLED"));

        response.statusCode(200).body("status", equalTo("CANCELLED"));
    }

    @Test
    void otherStatusThanCancelledIsConflict() {
        User customer = Users.customer();
        UUID orderId = Orders.createOrder(customer);

        ValidatableResponse response = update(customer, orderId, Map.of("status", "COMPLETED"));

        response.statusCode(409).body("code", equalTo("CONFLICT"));
    }

    @Test
    void cancelledOrderCannotBeChangedBackToCreated() {
        User customer = Users.customer();
        UUID orderId = Orders.createOrder(customer);
        update(customer, orderId, Map.of("status", "CANCELLED")).statusCode(200);

        ValidatableResponse response = update(customer, orderId, Map.of("status", "CREATED"));

        response.statusCode(409);
    }

    @Test
    void anotherCustomerCannotChangeTheOrder() {
        UUID orderId = Orders.createOrder(Users.customer());

        ValidatableResponse response = update(Users.customer(), orderId, Map.of("title", "Somebody else's order"));

        response.statusCode(403).body("code", equalTo("FORBIDDEN"));
    }

    @Test
    void professionalCannotChangeAnOrder() {
        UUID orderId = Orders.createOrder(Users.customer());

        ValidatableResponse response = update(Users.professional(), orderId, Map.of("title", "Not mine at all"));

        response.statusCode(403);
    }

    @Test
    void updateOfAnUnknownOrderIsNotFound() {
        ValidatableResponse response = Users.as(Users.customer())
                .body(Map.of("title", "New title for it", "version", 0))
                .patch(API + "/orders/" + UUID.randomUUID()).then();

        response.statusCode(404);
    }

    @Test
    void updateWithoutAVersionIsValidationError() {
        User customer = Users.customer();
        UUID orderId = Orders.createOrder(customer);

        ValidatableResponse response = Users.as(customer).body(Map.of("title", "New title for it"))
                .patch(API + "/orders/" + orderId).then();

        response.statusCode(400).body("code", equalTo("VALIDATION_ERROR"));
    }

    @Test
    void updateWithAStaleVersionIsConflict() {
        User customer = Users.customer();
        UUID orderId = Orders.createOrder(customer);
        long stale = Orders.orderVersion(customer, orderId);
        update(customer, orderId, Map.of("price", 120)).statusCode(200);

        ValidatableResponse response = Users.as(customer).body(Map.of("price", 130, "version", stale))
                .patch(API + "/orders/" + orderId).then();

        response.statusCode(409).body("code", equalTo("CONFLICT"));
    }

    @Test
    void updateWithAPastDeadlineIsValidationError() {
        User customer = Users.customer();
        UUID orderId = Orders.createOrder(customer);

        ValidatableResponse response = update(customer, orderId,
                Map.of("deadline", LocalDateTime.now().minusDays(1).toString()));

        response.statusCode(400).body("code", equalTo("VALIDATION_ERROR"));
    }

    // ---- delete ----

    @Test
    void ownerDeletesTheOrderAndItLeavesTheIndex() {
        User customer = Users.customer();
        UUID orderId = Orders.createOrder(customer);
        Mockito.clearInvocations(orderSearch);

        ValidatableResponse deleted = Users.as(customer).delete(API + "/orders/" + orderId).then();

        deleted.statusCode(204);
        verify(orderSearch).delete(orderId);
        Users.as(customer).get(API + "/orders/" + orderId).then().statusCode(404);
    }

    @Test
    void ownerDeletesTheOrderThatHasBids() {
        User customer = Users.customer();
        UUID orderId = Orders.createOrder(customer);
        UUID bidId = Orders.bid(Users.professional(), orderId);

        ValidatableResponse deleted = Users.as(customer).delete(API + "/orders/" + orderId).then();

        deleted.statusCode(204);
        Users.as(customer).get(API + "/bids/" + bidId).then().statusCode(404);
    }

    @Test
    void anotherCustomerCannotDeleteTheOrder() {
        User owner = Users.customer();
        UUID orderId = Orders.createOrder(owner);

        ValidatableResponse response = Users.as(Users.customer()).delete(API + "/orders/" + orderId).then();

        response.statusCode(403);
        Users.as(owner).get(API + "/orders/" + orderId).then().statusCode(200);
    }

    @Test
    void deleteOfAnUnknownOrderIsNotFound() {
        ValidatableResponse response = Users.as(Users.customer()).delete(API + "/orders/" + UUID.randomUUID()).then();

        response.statusCode(404);
    }

    // ---- bids of an order ----

    @Test
    void professionalPlacesABidAndTheOrderWaitsForTheCustomer() {
        User professional = Users.professional();
        UUID orderId = Orders.createOrder(Users.customer());
        Mockito.clearInvocations(orderSearch);

        ValidatableResponse response = Orders.placeBid(professional, orderId, 90);

        response.statusCode(201)
                .body("orderId", equalTo(orderId.toString()))
                .body("professionalId", equalTo(professional.id().toString()))
                .body("status", equalTo("CREATED"))
                .body("price", equalTo(90));
        Users.as(professional).get(API + "/orders/" + orderId).then().body("status", equalTo("CUSTOMER_PENDING"));
        verify(orderSearch).save(any(OrderSearchDto.class));
    }

    @Test
    void severalProfessionalsMayBidOnTheSameOrder() {
        UUID orderId = Orders.createOrder(Users.customer());
        Orders.placeBid(Users.professional(), orderId, 90).statusCode(201);

        ValidatableResponse response = Orders.placeBid(Users.professional(), orderId, 80);

        response.statusCode(201);
    }

    @Test
    void professionalCannotBidTwiceOnTheSameOrder() {
        User professional = Users.professional();
        UUID orderId = Orders.createOrder(Users.customer());
        Orders.placeBid(professional, orderId, 90).statusCode(201);

        ValidatableResponse response = Orders.placeBid(professional, orderId, 70);

        response.statusCode(409);
    }

    @Test
    void bidOnACancelledOrderIsRejectedAsClosed() {
        User customer = Users.customer();
        UUID orderId = Orders.createOrder(customer);
        update(customer, orderId, Map.of("status", "CANCELLED")).statusCode(200);

        ValidatableResponse response = Orders.placeBid(Users.professional(), orderId, 90);

        response.statusCode(409).body("code", equalTo("ORDER_CLOSED"));
    }

    @Test
    void customerCannotPlaceABid() {
        UUID orderId = Orders.createOrder(Users.customer());
        User another = Users.customer();

        ValidatableResponse response = Users.as(another).body(Map.of("description", "I can do it", "price", 90))
                .post(API + "/orders/" + orderId + "/bids").then();

        response.statusCode(403);
    }

    @Test
    void bidOnAnUnknownOrderIsNotFound() {
        ValidatableResponse response = Orders.placeBid(Users.professional(), UUID.randomUUID(), 90);

        response.statusCode(404);
    }

    @Test
    void bidWithoutADescriptionIsValidationError() {
        UUID orderId = Orders.createOrder(Users.customer());

        ValidatableResponse response = Users.as(Users.professional()).body(Map.of("price", 90))
                .post(API + "/orders/" + orderId + "/bids").then();

        response.statusCode(400).body("code", equalTo("VALIDATION_ERROR"));
    }

    @Test
    void negativeBidPriceIsValidationError() {
        UUID orderId = Orders.createOrder(Users.customer());

        ValidatableResponse response = Orders.placeBid(Users.professional(), orderId, -1);

        response.statusCode(400).body("code", equalTo("VALIDATION_ERROR"));
    }

    @Test
    void ownerListsTheBidsOfTheOrder() {
        User customer = Users.customer();
        UUID orderId = Orders.createOrder(customer);
        UUID first = Orders.bid(Users.professional(), orderId);
        UUID second = Orders.bid(Users.professional(), orderId);

        ValidatableResponse response = Users.as(customer).get(API + "/orders/" + orderId + "/bids").then();

        response.statusCode(200).body("$", hasSize(2)).body("id", org.hamcrest.Matchers.hasItems(
                first.toString(), second.toString()));
    }

    @Test
    void bidsOfTheOrderArePaged() {
        User customer = Users.customer();
        UUID orderId = Orders.createOrder(customer);
        Orders.bid(Users.professional(), orderId);
        Orders.bid(Users.professional(), orderId);

        ValidatableResponse response = Users.as(customer).queryParam("page", 1).queryParam("size", 1)
                .get(API + "/orders/" + orderId + "/bids").then();

        response.statusCode(200).body("$", hasSize(1));
    }

    @Test
    void anotherCustomerCannotListTheBids() {
        UUID orderId = Orders.createOrder(Users.customer());

        ValidatableResponse response = Users.as(Users.customer()).get(API + "/orders/" + orderId + "/bids").then();

        response.statusCode(403);
    }

    @Test
    void professionalCannotListTheBidsOfAnOrder() {
        UUID orderId = Orders.createOrder(Users.customer());

        ValidatableResponse response = Users.as(Users.professional()).get(API + "/orders/" + orderId + "/bids").then();

        response.statusCode(403);
    }

    @Test
    void bidsOfAnUnknownOrderAreNotFound() {
        ValidatableResponse response = Users.as(Users.customer())
                .get(API + "/orders/" + UUID.randomUUID() + "/bids").then();

        response.statusCode(404);
    }

    // ---- helpers ----

    /** Sends the fields with the current version of the order. */
    private static ValidatableResponse update(final User customer, final UUID orderId, final Map<String, ?> fields) {
        Map<String, Object> body = new HashMap<>(fields);
        body.put("version", Orders.orderVersion(customer, orderId));
        return Users.as(customer).body(body).patch(API + "/orders/" + orderId).then();
    }
}
