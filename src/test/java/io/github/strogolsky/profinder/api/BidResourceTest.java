package io.github.strogolsky.profinder.api;

import io.github.strogolsky.profinder.api.Users.User;
import io.github.strogolsky.profinder.core.search.OrderSearchDto;
import io.quarkus.test.junit.QuarkusTest;
import io.restassured.response.ValidatableResponse;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

import java.time.LocalDateTime;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

import static io.restassured.RestAssured.given;
import static org.hamcrest.Matchers.equalTo;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.verify;

/** Bids: {@code /api/v1/bids/{id}}. The customer approves one bid, the order is completed. */
@QuarkusTest
class BidResourceTest extends ApiTestBase {

    // ---- read ----

    @Test
    void orderOwnerReadsTheBid() {
        User customer = Users.customer();
        User professional = Users.professional();
        UUID bidId = Orders.bid(professional, Orders.createOrder(customer));

        ValidatableResponse response = Users.as(customer).get(API + "/bids/" + bidId).then();

        response.statusCode(200)
                .body("id", equalTo(bidId.toString()))
                .body("professionalId", equalTo(professional.id().toString()))
                .body("status", equalTo("CREATED"));
    }

    @Test
    void authorReadsTheBid() {
        User professional = Users.professional();
        UUID bidId = Orders.bid(professional, Orders.createOrder(Users.customer()));

        ValidatableResponse response = Users.as(professional).get(API + "/bids/" + bidId).then();

        response.statusCode(200).body("id", equalTo(bidId.toString()));
    }

    @Test
    void anotherProfessionalCannotReadTheBid() {
        UUID bidId = Orders.bid(Users.professional(), Orders.createOrder(Users.customer()));

        ValidatableResponse response = Users.as(Users.professional()).get(API + "/bids/" + bidId).then();

        response.statusCode(403).body("code", equalTo("FORBIDDEN"));
    }

    @Test
    void anotherCustomerCannotReadTheBid() {
        UUID bidId = Orders.bid(Users.professional(), Orders.createOrder(Users.customer()));

        ValidatableResponse response = Users.as(Users.customer()).get(API + "/bids/" + bidId).then();

        response.statusCode(403);
    }

    @Test
    void bidNeedsAToken() {
        UUID bidId = Orders.bid(Users.professional(), Orders.createOrder(Users.customer()));

        ValidatableResponse response = given().get(API + "/bids/" + bidId).then();

        response.statusCode(401);
    }

    @Test
    void unknownBidIsNotFound() {
        ValidatableResponse response = Users.as(Users.customer()).get(API + "/bids/" + UUID.randomUUID()).then();

        response.statusCode(404);
    }

    @Test
    void idThatIsNotAUuidIsNotFound() {
        ValidatableResponse response = Users.as(Users.customer()).get(API + "/bids/not-a-uuid").then();

        response.statusCode(404);
    }

    // ---- approve ----

    @Test
    void ownerApprovesABidAndTheOrderIsCompleted() {
        User customer = Users.customer();
        UUID orderId = Orders.createOrder(customer);
        UUID bidId = Orders.bid(Users.professional(), orderId);
        Mockito.clearInvocations(orderSearch);
        String deadline = LocalDateTime.now().plusDays(5).toString();

        ValidatableResponse response = approve(customer, bidId, Map.of("finalPrice", 95, "finalDeadline", deadline));

        response.statusCode(200)
                .body("id", equalTo(orderId.toString()))
                .body("status", equalTo("COMPLETED"))
                .body("price", equalTo(95));
        Users.as(customer).get(API + "/bids/" + bidId).then().body("status", equalTo("APPROVED"));
        verify(orderSearch).save(any(OrderSearchDto.class));
    }

    @Test
    void otherBidsOfTheOrderAreRejected() {
        User customer = Users.customer();
        UUID orderId = Orders.createOrder(customer);
        User loser = Users.professional();
        UUID winning = Orders.bid(Users.professional(), orderId);
        UUID losing = Orders.bid(loser, orderId);

        approve(customer, winning, Map.of()).statusCode(200);

        Users.as(loser).get(API + "/bids/" + losing).then().statusCode(200).body("status", equalTo("REJECTED"));
    }

    @Test
    void approvedOrderDoesNotAcceptNewBids() {
        User customer = Users.customer();
        UUID orderId = Orders.createOrder(customer);
        approve(customer, Orders.bid(Users.professional(), orderId), Map.of()).statusCode(200);

        ValidatableResponse response = Orders.placeBid(Users.professional(), orderId, 50);

        response.statusCode(409).body("code", equalTo("ORDER_CLOSED"));
    }

    @Test
    void bidCannotBeApprovedTwice() {
        User customer = Users.customer();
        UUID bidId = Orders.bid(Users.professional(), Orders.createOrder(customer));
        approve(customer, bidId, Map.of()).statusCode(200);

        ValidatableResponse response = approve(customer, bidId, Map.of());

        response.statusCode(409);
    }

    @Test
    void bidOfACancelledOrderCannotBeApproved() {
        User customer = Users.customer();
        UUID orderId = Orders.createOrder(customer);
        UUID bidId = Orders.bid(Users.professional(), orderId);
        Users.as(customer).body(Map.of("status", "CANCELLED", "version", Orders.orderVersion(customer, orderId)))
                .patch(API + "/orders/" + orderId).then().statusCode(200);

        ValidatableResponse response = approve(customer, bidId, Map.of());

        response.statusCode(409);
    }

    @Test
    void otherStatusThanApprovedIsConflict() {
        User customer = Users.customer();
        UUID bidId = Orders.bid(Users.professional(), Orders.createOrder(customer));

        ValidatableResponse response = approve(customer, bidId, Map.of("status", "REJECTED"));

        response.statusCode(409).body("code", equalTo("CONFLICT"));
    }

    @Test
    void anotherCustomerCannotApprove() {
        UUID bidId = Orders.bid(Users.professional(), Orders.createOrder(Users.customer()));

        ValidatableResponse response = approve(Users.customer(), bidId, Map.of(), 0L);

        response.statusCode(403);
    }

    @Test
    void professionalCannotApprove() {
        User professional = Users.professional();
        UUID bidId = Orders.bid(professional, Orders.createOrder(Users.customer()));

        ValidatableResponse response = approve(professional, bidId, Map.of(), 0L);

        response.statusCode(403);
    }

    @Test
    void approveWithoutAVersionIsValidationError() {
        User customer = Users.customer();
        UUID bidId = Orders.bid(Users.professional(), Orders.createOrder(customer));
        Map<String, Object> body = approveBody(Map.of());
        body.remove("version");

        ValidatableResponse response = Users.as(customer).body(body).patch(API + "/bids/" + bidId).then();

        response.statusCode(400).body("code", equalTo("VALIDATION_ERROR"));
    }

    @Test
    void approveWithAStaleVersionIsConflict() {
        User customer = Users.customer();
        UUID bidId = Orders.bid(Users.professional(), Orders.createOrder(customer));

        ValidatableResponse response = approve(customer, bidId, Map.of(), 999L);

        response.statusCode(409).body("code", equalTo("CONFLICT"));
    }

    @Test
    void approveWithAPastDeadlineIsValidationError() {
        User customer = Users.customer();
        UUID bidId = Orders.bid(Users.professional(), Orders.createOrder(customer));

        ValidatableResponse response = approve(customer, bidId,
                Map.of("finalDeadline", LocalDateTime.now().minusDays(1).toString()));

        response.statusCode(400).body("code", equalTo("VALIDATION_ERROR"));
    }

    @Test
    void approveWithANegativePriceIsValidationError() {
        User customer = Users.customer();
        UUID bidId = Orders.bid(Users.professional(), Orders.createOrder(customer));

        ValidatableResponse response = approve(customer, bidId, Map.of("finalPrice", -1));

        response.statusCode(400).body("code", equalTo("VALIDATION_ERROR"));
    }

    @Test
    void approveOfAnUnknownBidIsNotFound() {
        ValidatableResponse response = approve(Users.customer(), UUID.randomUUID(), Map.of(), 0L);

        response.statusCode(404);
    }

    // ---- helpers ----

    private static Map<String, Object> approveBody(final Map<String, Object> overrides) {
        Map<String, Object> body = new HashMap<>();
        body.put("status", "APPROVED");
        body.put("finalPrice", 90);
        body.put("finalDeadline", LocalDateTime.now().plusDays(5).toString());
        body.put("version", 0);
        body.putAll(overrides);
        return body;
    }

    /** Approves with the current version of the bid. */
    private static ValidatableResponse approve(final User customer, final UUID bidId, final Map<String, Object> overrides) {
        return approve(customer, bidId, overrides, Orders.bidVersion(customer, bidId));
    }

    private static ValidatableResponse approve(final User customer, final UUID bidId,
                                               final Map<String, Object> overrides, final long version) {
        Map<String, Object> body = approveBody(overrides);
        body.put("version", version);
        return Users.as(customer).body(body).patch(API + "/bids/" + bidId).then();
    }
}
