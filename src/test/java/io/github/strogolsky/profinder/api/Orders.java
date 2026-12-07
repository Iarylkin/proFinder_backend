package io.github.strogolsky.profinder.api;

import io.github.strogolsky.profinder.api.Users.User;
import io.restassured.response.ValidatableResponse;

import java.time.LocalDateTime;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** Builds orders and bids through the API for the tests of the order and bid resources. */
final class Orders {

    static final String API = "/api/v1";
    static final String HAIRCUT_ID = "00000000-0000-4000-b000-000000000001";

    private Orders() {
    }

    /** A valid body of an order; the fields can be overridden. */
    static Map<String, Object> body(final Map<String, Object> overrides) {
        Map<String, Object> body = new HashMap<>();
        body.put("title", "Fix the kitchen sink");
        body.put("description", "The sink leaks under the cabinet, needs a new pipe");
        body.put("price", 100);
        body.put("deadline", LocalDateTime.now().plusDays(10).toString());
        body.put("categoryIds", List.of(HAIRCUT_ID));
        body.putAll(overrides);
        return body;
    }

    static ValidatableResponse create(final User customer, final Map<String, Object> overrides) {
        return Users.as(customer).body(body(overrides)).post(API + "/orders").then();
    }

    /** Creates an order and returns its id. */
    static UUID createOrder(final User customer) {
        return UUID.fromString(create(customer, Map.of()).statusCode(201).extract().path("id"));
    }

    static ValidatableResponse placeBid(final User professional, final UUID orderId, final int price) {
        return Users.as(professional)
                .body(Map.of("description", "I can do it this week", "price", price))
                .post(API + "/orders/" + orderId + "/bids").then();
    }

    /** Places a bid and returns its id. */
    static UUID bid(final User professional, final UUID orderId) {
        return UUID.fromString(placeBid(professional, orderId, 90).statusCode(201).extract().path("id"));
    }

    static long orderVersion(final User user, final UUID orderId) {
        return Users.as(user).get(API + "/orders/" + orderId).then().statusCode(200)
                .extract().jsonPath().getLong("version");
    }

    static long bidVersion(final User user, final UUID bidId) {
        return Users.as(user).get(API + "/bids/" + bidId).then().statusCode(200).extract().jsonPath()
                .getLong("version");
    }
}
