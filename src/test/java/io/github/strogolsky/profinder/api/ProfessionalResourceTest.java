package io.github.strogolsky.profinder.api;

import io.github.strogolsky.profinder.api.Users.User;
import io.github.strogolsky.profinder.core.search.ProfessionalSearchDto;
import io.quarkus.test.junit.QuarkusTest;
import io.restassured.response.ValidatableResponse;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static io.restassured.RestAssured.given;
import static org.hamcrest.Matchers.contains;
import static org.hamcrest.Matchers.empty;
import static org.hamcrest.Matchers.equalTo;
import static org.hamcrest.Matchers.hasItems;
import static org.hamcrest.Matchers.notNullValue;
import static org.hamcrest.Matchers.nullValue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.verify;

/**
 * The profile of a professional: {@code /api/v1/professionals/me} (own profile) and
 * {@code /api/v1/professionals/{id}} (public). The profile is saved to the search index on every change.
 */
@QuarkusTest
class ProfessionalResourceTest extends ApiTestBase {

    private static final String PROBLEM_JSON = "application/problem+json";
    private static final String HAIRCUT_ID = "00000000-0000-4000-b000-000000000001";
    private static final String LEGAL_ID = "00000000-0000-4000-b000-000000000002";

    // ---- own profile ----

    @Test
    void newProfessionalSeesOwnProfile() {
        User professional = Users.professional();

        ValidatableResponse response = Users.as(professional).get(API + "/professionals/me").then();

        response.statusCode(200)
                .body("id", equalTo(professional.id().toString()))
                .body("email", equalTo(professional.email()))
                .body("rating", equalTo(0.0f))
                .body("location.name", equalTo("Prague"))
                .body("categories", empty())
                .body("description", nullValue());
    }

    @Test
    void ownProfileNeedsAToken() {
        ValidatableResponse response = given().get(API + "/professionals/me").then();

        response.statusCode(401);
    }

    @Test
    void customerCannotReadTheProfileOfAProfessional() {
        User customer = Users.customer();

        ValidatableResponse response = Users.as(customer).get(API + "/professionals/me").then();

        response.statusCode(403).contentType(PROBLEM_JSON).body("code", equalTo("FORBIDDEN"));
    }

    // ---- update ----

    @Test
    void professionalChangesTheProfileAndItIsIndexed() {
        User professional = Users.professional();
        Mockito.clearInvocations(professionalSearch);

        ValidatableResponse response = update(professional, Map.of(
                "firstName", "Jan", "lastName", "Novak", "description", "Plumber with 10 years of practice",
                "categoryIds", List.of(HAIRCUT_ID, LEGAL_ID)));

        response.statusCode(200)
                .body("firstName", equalTo("Jan"))
                .body("description", equalTo("Plumber with 10 years of practice"))
                .body("categories.name", hasItems("Haircut", "Legal Consultation"));
        verify(professionalSearch).save(any(ProfessionalSearchDto.class));
    }

    @Test
    void onlyTheSentFieldsChange() {
        User professional = Users.professional();
        update(professional, Map.of("firstName", "Jan", "categoryIds", List.of(HAIRCUT_ID))).statusCode(200);

        ValidatableResponse response = update(professional, Map.of("description", "New description"));

        response.statusCode(200)
                .body("firstName", equalTo("Jan"))
                .body("description", equalTo("New description"))
                .body("categories.name", contains("Haircut"));
    }

    @Test
    void emptyDescriptionClearsIt() {
        User professional = Users.professional();
        update(professional, Map.of("description", "Something")).statusCode(200);

        ValidatableResponse response = update(professional, Map.of("description", ""));

        response.statusCode(200).body("description", nullValue());
    }

    @Test
    void emptyListOfCategoriesIsRejected() {
        User professional = Users.professional();
        update(professional, Map.of("categoryIds", List.of(HAIRCUT_ID))).statusCode(200);

        ValidatableResponse response = update(professional, Map.of("categoryIds", List.of()));

        response.statusCode(400).contentType(PROBLEM_JSON).body("code", equalTo("CATEGORY_REQUIRED"));
    }

    @Test
    void unknownCategoryIsNotFound() {
        User professional = Users.professional();

        ValidatableResponse response = update(professional, Map.of("categoryIds", List.of(UUID.randomUUID())));

        response.statusCode(404).body("code", equalTo("NOT_FOUND"));
    }

    @Test
    void updateWithoutAVersionIsValidationError() {
        User professional = Users.professional();

        ValidatableResponse response = Users.as(professional).body(Map.of("firstName", "Jan"))
                .patch(API + "/professionals/me").then();

        response.statusCode(400).body("code", equalTo("VALIDATION_ERROR"));
    }

    @Test
    void updateWithAStaleVersionIsConflict() {
        User professional = Users.professional();
        long stale = versionOf(professional);
        update(professional, Map.of("firstName", "Jan")).statusCode(200);

        ValidatableResponse response = Users.as(professional)
                .body(Map.of("firstName", "Petr", "version", stale)).patch(API + "/professionals/me").then();

        response.statusCode(409).body("code", equalTo("CONFLICT"));
    }

    @Test
    void emptyNameIsValidationError() {
        User professional = Users.professional();

        ValidatableResponse response = update(professional, Map.of("lastName", ""));

        response.statusCode(400).body("code", equalTo("VALIDATION_ERROR"));
    }

    @Test
    void tooLongDescriptionIsValidationError() {
        User professional = Users.professional();

        ValidatableResponse response = update(professional, Map.of("description", "x".repeat(2001)));

        response.statusCode(400).body("code", equalTo("VALIDATION_ERROR"));
    }

    @Test
    void customerCannotUpdateTheProfileOfAProfessional() {
        User customer = Users.customer();

        ValidatableResponse response = Users.as(customer).body(Map.of("firstName", "Jan", "version", 0))
                .patch(API + "/professionals/me").then();

        response.statusCode(403);
    }

    // ---- public profile ----

    @Test
    void anyoneSeesTheProfileOfAProfessionalWithoutAToken() {
        User professional = Users.professional();
        update(professional, Map.of("firstName", "Jan", "categoryIds", List.of(HAIRCUT_ID))).statusCode(200);

        ValidatableResponse response = given().get(API + "/professionals/" + professional.id()).then();

        response.statusCode(200)
                .body("id", equalTo(professional.id().toString()))
                .body("firstName", equalTo("Jan"))
                .body("categories.name", contains("Haircut"))
                .body("createAt", notNullValue());
    }

    @Test
    void unknownProfessionalIsNotFound() {
        ValidatableResponse response = given().get(API + "/professionals/" + UUID.randomUUID()).then();

        response.statusCode(404);
    }

    @Test
    void idThatIsNotAUuidIsNotFound() {
        ValidatableResponse response = given().get(API + "/professionals/not-a-uuid").then();

        response.statusCode(404);
    }

    // ---- lists ----

    @Test
    void newProfessionalHasNoReviews() {
        User professional = Users.professional();

        ValidatableResponse response = given().get(API + "/professionals/" + professional.id() + "/reviews").then();

        response.statusCode(200).body("$", empty());
    }

    @Test
    void professionalReadsOwnBids() {
        User professional = Users.professional();

        ValidatableResponse response = Users.as(professional)
                .get(API + "/professionals/" + professional.id() + "/bids").then();

        response.statusCode(200).body("$", empty());
    }

    @Test
    void professionalCannotReadTheBidsOfAnother() {
        User professional = Users.professional();
        User another = Users.professional();

        ValidatableResponse response = Users.as(professional)
                .get(API + "/professionals/" + another.id() + "/bids").then();

        response.statusCode(403);
    }

    @Test
    void customerCannotReadTheBidsOfAProfessional() {
        User customer = Users.customer();
        User professional = Users.professional();

        ValidatableResponse response = Users.as(customer)
                .get(API + "/professionals/" + professional.id() + "/bids").then();

        response.statusCode(403);
    }

    // ---- delete ----

    @Test
    void deletedProfessionalLeavesTheIndexAndLosesTheProfile() {
        User professional = Users.professional();
        Mockito.clearInvocations(professionalSearch);

        ValidatableResponse deleted = Users.as(professional).delete(API + "/professionals/me").then();

        deleted.statusCode(204);
        verify(professionalSearch).delete(professional.id());
        given().get(API + "/professionals/" + professional.id()).then().statusCode(404);
    }

    // ---- helpers ----

    private static long versionOf(final User professional) {
        return Users.as(professional).get(API + "/professionals/me").then().statusCode(200).extract()
                .jsonPath().getLong("version");
    }

    /** Sends the fields with the current version of the profile. */
    private static ValidatableResponse update(final User professional, final Map<String, ?> fields) {
        Map<String, Object> body = new HashMap<>(fields);
        body.put("version", versionOf(professional));
        return Users.as(professional).body(body).patch(API + "/professionals/me").then();
    }
}
