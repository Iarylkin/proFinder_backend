package io.github.strogolsky.profinder.api;

import io.github.strogolsky.profinder.api.Users.User;
import io.quarkus.test.junit.QuarkusTest;
import io.restassured.response.ValidatableResponse;
import org.junit.jupiter.api.Test;

import java.util.Map;
import java.util.UUID;

import static io.restassured.RestAssured.given;
import static org.hamcrest.Matchers.empty;
import static org.hamcrest.Matchers.equalTo;
import static org.hamcrest.Matchers.hasKey;
import static org.hamcrest.Matchers.not;
import static org.hamcrest.Matchers.notNullValue;
import static org.hamcrest.Matchers.nullValue;

/**
 * The profile of a customer: {@code /api/v1/customers/me} (own profile) and {@code /api/v1/customers/{id}}
 * (what other users may see).
 */
@QuarkusTest
class CustomerResourceTest extends ApiTestBase {

    private static final String PROBLEM_JSON = "application/problem+json";
    private static final String BRNO_ID = "00000000-0000-4000-a000-000000000002";

    // ---- own profile ----

    @Test
    void newCustomerSeesOwnProfileWithTheDefaultLocation() {
        User customer = Users.customer();

        ValidatableResponse response = Users.as(customer).get(API + "/customers/me").then();

        response.statusCode(200)
                .body("id", equalTo(customer.id().toString()))
                .body("email", equalTo(customer.email()))
                .body("version", notNullValue())
                .body("location.name", equalTo("Prague"))
                .body("firstName", nullValue());
    }

    @Test
    void ownProfileNeedsAToken() {
        ValidatableResponse response = given().get(API + "/customers/me").then();

        response.statusCode(401);
    }

    @Test
    void professionalCannotReadTheProfileOfACustomer() {
        User professional = Users.professional();

        ValidatableResponse response = Users.as(professional).get(API + "/customers/me").then();

        response.statusCode(403).contentType(PROBLEM_JSON).body("code", equalTo("FORBIDDEN"));
    }

    // ---- update ----

    @Test
    void customerChangesNameCommentPhoneAndLocation() {
        User customer = Users.customer();
        long version = versionOf(customer);

        ValidatableResponse response = Users.as(customer)
                .body(Map.of("firstName", "Anna", "lastName", "Novak", "phoneNumber", "+420 123 456 789",
                        "location", Map.of("id", BRNO_ID), "version", version))
                .patch(API + "/customers/me").then();

        response.statusCode(200)
                .body("firstName", equalTo("Anna"))
                .body("lastName", equalTo("Novak"))
                .body("phoneNumber", equalTo("+420 123 456 789"))
                .body("location.name", equalTo("Brno"))
                .body("version", equalTo((int) version + 1));
    }

    @Test
    void onlyTheSentFieldsChange() {
        User customer = Users.customer();
        update(customer, Map.of("firstName", "Anna", "lastName", "Novak")).statusCode(200);

        ValidatableResponse response = update(customer, Map.of("firstName", "Eva"));

        response.statusCode(200).body("firstName", equalTo("Eva")).body("lastName", equalTo("Novak"));
    }

    @Test
    void emptyPhoneClearsIt() {
        User customer = Users.customer();
        update(customer, Map.of("phoneNumber", "+420123")).statusCode(200);

        ValidatableResponse response = update(customer, Map.of("phoneNumber", ""));

        response.statusCode(200).body("phoneNumber", nullValue());
    }

    @Test
    void updateWithoutAVersionIsValidationError() {
        User customer = Users.customer();

        ValidatableResponse response = Users.as(customer).body(Map.of("firstName", "Anna"))
                .patch(API + "/customers/me").then();

        response.statusCode(400).contentType(PROBLEM_JSON).body("code", equalTo("VALIDATION_ERROR"));
    }

    @Test
    void updateWithAStaleVersionIsConflict() {
        User customer = Users.customer();
        long stale = versionOf(customer);
        update(customer, Map.of("firstName", "Anna")).statusCode(200);

        ValidatableResponse response = Users.as(customer)
                .body(Map.of("firstName", "Eva", "version", stale)).patch(API + "/customers/me").then();

        response.statusCode(409).body("code", equalTo("CONFLICT"));
    }

    @Test
    void emptyNameIsValidationError() {
        User customer = Users.customer();

        ValidatableResponse response = update(customer, Map.of("firstName", ""));

        response.statusCode(400).body("code", equalTo("VALIDATION_ERROR"));
    }

    @Test
    void nameWithForbiddenCharactersIsValidationError() {
        User customer = Users.customer();

        ValidatableResponse response = update(customer, Map.of("lastName", "<script>"));

        response.statusCode(400).body("code", equalTo("VALIDATION_ERROR"));
    }

    @Test
    void phoneWithLettersIsValidationError() {
        User customer = Users.customer();

        ValidatableResponse response = update(customer, Map.of("phoneNumber", "call me"));

        response.statusCode(400).body("code", equalTo("VALIDATION_ERROR"));
    }

    @Test
    void unknownLocationIsNotFound() {
        User customer = Users.customer();

        ValidatableResponse response = update(customer, Map.of("location", Map.of("id", UUID.randomUUID())));

        response.statusCode(404).body("code", equalTo("NOT_FOUND"));
    }

    @Test
    void professionalCannotUpdateTheProfileOfACustomer() {
        User professional = Users.professional();

        ValidatableResponse response = Users.as(professional).body(Map.of("firstName", "Anna", "version", 0))
                .patch(API + "/customers/me").then();

        response.statusCode(403);
    }

    // ---- what others see ----

    @Test
    void anotherUserSeesOnlyThePublicDataOfACustomer() {
        User customer = Users.customer();
        update(customer, Map.of("firstName", "Anna", "phoneNumber", "+420123")).statusCode(200);
        User professional = Users.professional();

        ValidatableResponse response = Users.as(professional).get(API + "/customers/" + customer.id()).then();

        response.statusCode(200)
                .body("firstName", equalTo("Anna"))
                .body("$", not(hasKey("email")))
                .body("$", not(hasKey("phoneNumber")));
    }

    @Test
    void publicProfileOfACustomerNeedsAToken() {
        User customer = Users.customer();

        ValidatableResponse response = given().get(API + "/customers/" + customer.id()).then();

        response.statusCode(401);
    }

    @Test
    void unknownCustomerIsNotFound() {
        User customer = Users.customer();

        ValidatableResponse response = Users.as(customer).get(API + "/customers/" + UUID.randomUUID()).then();

        response.statusCode(404);
    }

    @Test
    void idThatIsNotAUuidIsNotFound() {
        User customer = Users.customer();

        ValidatableResponse response = Users.as(customer).get(API + "/customers/not-a-uuid").then();

        response.statusCode(404);
    }

    // ---- lists of the customer ----

    @Test
    void newCustomerHasNoOrdersAndNoReviews() {
        User customer = Users.customer();

        ValidatableResponse orders = Users.as(customer).get(API + "/customers/me/orders").then();
        ValidatableResponse reviews = Users.as(customer).get(API + "/customers/me/reviews").then();

        orders.statusCode(200).body("$", empty());
        reviews.statusCode(200).body("$", empty());
    }

    @Test
    void professionalCannotReadTheOrdersOfACustomer() {
        User professional = Users.professional();

        ValidatableResponse response = Users.as(professional).get(API + "/customers/me/orders").then();

        response.statusCode(403);
    }

    // ---- delete ----

    @Test
    void deletedCustomerLosesTheProfileAndTheAccount() {
        User customer = Users.customer();
        User professional = Users.professional();

        ValidatableResponse deleted = Users.as(customer).delete(API + "/customers/me").then();

        deleted.statusCode(204);
        Users.as(professional).get(API + "/customers/" + customer.id()).then().statusCode(404);
        given().contentType("application/json").body(Users.credentials(customer.email(), "CUSTOMER"))
                .post(API + "/auth/login").then().statusCode(401);
    }

    // ---- helpers ----

    private static long versionOf(final User customer) {
        return Users.as(customer).get(API + "/customers/me").then().statusCode(200).extract()
                .jsonPath().getLong("version");
    }

    /** Sends the fields with the current version of the profile. */
    private static ValidatableResponse update(final User customer, final Map<String, ?> fields) {
        Map<String, Object> body = new java.util.HashMap<>(fields);
        body.put("version", versionOf(customer));
        return Users.as(customer).body(body).patch(API + "/customers/me").then();
    }
}
