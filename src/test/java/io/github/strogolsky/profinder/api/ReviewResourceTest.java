package io.github.strogolsky.profinder.api;

import io.github.strogolsky.profinder.api.Users.User;
import io.github.strogolsky.profinder.core.search.ProfessionalSearchDto;
import io.quarkus.test.junit.QuarkusTest;
import io.restassured.response.ValidatableResponse;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

import java.util.Map;
import java.util.UUID;

import static io.restassured.RestAssured.given;
import static org.hamcrest.Matchers.empty;
import static org.hamcrest.Matchers.equalTo;
import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.notNullValue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.verify;

/**
 * Reviews of professionals: {@code POST/GET /api/v1/professionals/{id}/reviews} and
 * {@code GET /api/v1/customers/me/reviews}. A review changes the rating of the professional.
 */
@QuarkusTest
class ReviewResourceTest extends ApiTestBase {

    private static final String COMMENT = "Great work, came on time";

    // ---- create ----

    @Test
    void customerReviewsAProfessionalAndTheRatingIsIndexed() {
        User customer = Users.customer();
        User professional = Users.professional();
        Mockito.clearInvocations(professionalSearch);

        ValidatableResponse response = review(customer, professional, 5, COMMENT);

        response.statusCode(201)
                .body("id", notNullValue())
                .body("professionalId", equalTo(professional.id().toString()))
                .body("customerId", equalTo(customer.id().toString()))
                .body("rating", equalTo(5))
                .body("comment", equalTo(COMMENT));
        verify(professionalSearch).save(any(ProfessionalSearchDto.class));
    }

    @Test
    void ratingIsTheMeanOfAllReviews() {
        User professional = Users.professional();
        review(Users.customer(), professional, 5, COMMENT).statusCode(201);
        review(Users.customer(), professional, 2, COMMENT).statusCode(201);

        ValidatableResponse response = given().get(API + "/professionals/" + professional.id()).then();

        response.statusCode(200).body("rating", equalTo(3.5f));
    }

    @Test
    void reviewNeedsAToken() {
        User professional = Users.professional();

        ValidatableResponse response = given().contentType("application/json")
                .body(Map.of("rating", 5, "comment", COMMENT))
                .post(API + "/professionals/" + professional.id() + "/reviews").then();

        response.statusCode(401);
    }

    @Test
    void professionalCannotWriteAReview() {
        User professional = Users.professional();

        ValidatableResponse response = review(Users.professional(), professional, 5, COMMENT);

        response.statusCode(403).body("code", equalTo("FORBIDDEN"));
    }

    @Test
    void reviewOfAnUnknownProfessionalIsNotFound() {
        ValidatableResponse response = Users.as(Users.customer())
                .body(Map.of("rating", 5, "comment", COMMENT))
                .post(API + "/professionals/" + UUID.randomUUID() + "/reviews").then();

        response.statusCode(404);
    }

    @Test
    void ratingBelowOneIsValidationError() {
        ValidatableResponse response = review(Users.customer(), Users.professional(), 0, COMMENT);

        response.statusCode(400).body("code", equalTo("VALIDATION_ERROR"));
    }

    @Test
    void ratingAboveFiveIsValidationError() {
        ValidatableResponse response = review(Users.customer(), Users.professional(), 6, COMMENT);

        response.statusCode(400).body("code", equalTo("VALIDATION_ERROR"));
    }

    @Test
    void shortCommentIsValidationError() {
        ValidatableResponse response = review(Users.customer(), Users.professional(), 5, "ok");

        response.statusCode(400).body("code", equalTo("VALIDATION_ERROR"));
    }

    @Test
    void tooLongCommentIsValidationError() {
        ValidatableResponse response = review(Users.customer(), Users.professional(), 5, "x".repeat(1001));

        response.statusCode(400).body("code", equalTo("VALIDATION_ERROR"));
    }

    @Test
    void commentWithControlCharactersIsValidationError() {
        ValidatableResponse response = review(Users.customer(), Users.professional(), 5, "Great\u0000 work here");

        response.statusCode(400).body("code", equalTo("VALIDATION_ERROR"));
    }

    // ---- read ----

    @Test
    void anyoneListsTheReviewsOfAProfessional() {
        User customer = Users.customer();
        User professional = Users.professional();
        review(customer, professional, 4, COMMENT).statusCode(201);

        ValidatableResponse response = given().get(API + "/professionals/" + professional.id() + "/reviews").then();

        response.statusCode(200)
                .body("$", hasSize(1))
                .body("[0].rating", equalTo(4))
                .body("[0].customerId", equalTo(customer.id().toString()));
    }

    @Test
    void reviewsArePaged() {
        User professional = Users.professional();
        review(Users.customer(), professional, 4, COMMENT).statusCode(201);
        review(Users.customer(), professional, 3, COMMENT).statusCode(201);

        ValidatableResponse response = given().queryParam("page", 2).queryParam("size", 1)
                .get(API + "/professionals/" + professional.id() + "/reviews").then();

        response.statusCode(200).body("$", hasSize(1));
    }

    @Test
    void reviewsOfAnUnknownProfessionalAreNotFound() {
        ValidatableResponse response = given().get(API + "/professionals/" + UUID.randomUUID() + "/reviews").then();

        response.statusCode(404);
    }

    @Test
    void customerListsTheReviewsTheyWrote() {
        User customer = Users.customer();
        review(customer, Users.professional(), 5, COMMENT).statusCode(201);
        review(Users.customer(), Users.professional(), 1, COMMENT).statusCode(201);

        ValidatableResponse response = Users.as(customer).get(API + "/customers/me/reviews").then();

        response.statusCode(200)
                .body("$", hasSize(1))
                .body("[0].customerId", equalTo(customer.id().toString()));
    }

    @Test
    void professionalWithoutReviewsHasAnEmptyList() {
        User professional = Users.professional();

        ValidatableResponse response = given().get(API + "/professionals/" + professional.id() + "/reviews").then();

        response.statusCode(200).body("$", empty());
    }

    // ---- helpers ----

    private static ValidatableResponse review(final User customer, final User professional, final int rating,
                                              final String comment) {
        return Users.as(customer).body(Map.of("rating", rating, "comment", comment))
                .post(API + "/professionals/" + professional.id() + "/reviews").then();
    }
}
