package io.github.strogolsky.profinder.api;

import io.github.strogolsky.profinder.api.Users.User;
import io.quarkus.mailer.MockMailbox;
import io.quarkus.test.junit.QuarkusTest;
import io.restassured.response.ValidatableResponse;
import jakarta.inject.Inject;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.Map;

import static io.restassured.RestAssured.given;
import static io.restassured.http.ContentType.JSON;
import static org.hamcrest.Matchers.equalTo;
import static org.hamcrest.Matchers.notNullValue;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The account of the current user: {@code PATCH /api/v1/users/me/password} and {@code /users/me/email}. The avatar
 * needs MinIO and is tested together with the container.
 */
@QuarkusTest
class UserResourceTest extends ApiTestBase {

    private static final String NEW_PASSWORD = "NewPassw0rd!x";
    private static final String PROBLEM_JSON = "application/problem+json";

    @Inject
    MockMailbox mailbox;

    @BeforeEach
    void clearMailbox() {
        mailbox.clear();
    }

    // ---- password ----

    @Test
    void userChangesThePasswordAndLogsInWithTheNewOne() {
        User user = Users.customer();

        ValidatableResponse response = changePassword(user, Users.PASSWORD, NEW_PASSWORD, NEW_PASSWORD);

        response.statusCode(200).body("token", notNullValue());
        login(user.email(), NEW_PASSWORD).statusCode(200);
    }

    @Test
    void oldPasswordStopsWorking() {
        User user = Users.customer();
        changePassword(user, Users.PASSWORD, NEW_PASSWORD, NEW_PASSWORD).statusCode(200);

        ValidatableResponse response = login(user.email(), Users.PASSWORD);

        response.statusCode(401);
    }

    @Test
    void wrongOldPasswordIsBadRequest() {
        User user = Users.customer();

        ValidatableResponse response = changePassword(user, "Wrong0ld!pass", NEW_PASSWORD, NEW_PASSWORD);

        response.statusCode(400).contentType(PROBLEM_JSON);
        login(user.email(), Users.PASSWORD).statusCode(200);
    }

    @Test
    void differentConfirmationIsBadRequest() {
        User user = Users.customer();

        ValidatableResponse response = changePassword(user, Users.PASSWORD, NEW_PASSWORD, "Other0ne!xxxx");

        response.statusCode(400);
        login(user.email(), Users.PASSWORD).statusCode(200);
    }

    @Test
    void shortNewPasswordIsValidationError() {
        User user = Users.customer();

        ValidatableResponse response = changePassword(user, Users.PASSWORD, "short", "short");

        response.statusCode(400).body("code", equalTo("VALIDATION_ERROR"));
    }

    @Test
    void blankOldPasswordIsValidationError() {
        User user = Users.customer();

        ValidatableResponse response = changePassword(user, "", NEW_PASSWORD, NEW_PASSWORD);

        response.statusCode(400).body("code", equalTo("VALIDATION_ERROR"));
    }

    @Test
    void passwordChangeNeedsAToken() {
        ValidatableResponse response = given().contentType(JSON)
                .body(Map.of("oldPassword", Users.PASSWORD, "newPassword", NEW_PASSWORD, "confirmPassword", NEW_PASSWORD))
                .patch(API + "/users/me/password").then();

        response.statusCode(401);
    }

    // ---- email ----

    @Test
    void userChangesTheEmailAndLogsInWithTheNewOne() {
        User user = Users.customer();
        String newEmail = Users.randomEmail();

        ValidatableResponse response = changeEmail(user, newEmail, Users.PASSWORD);

        response.statusCode(200).body("token", notNullValue());
        login(newEmail, Users.PASSWORD).statusCode(200);
        login(user.email(), Users.PASSWORD).statusCode(401);
    }

    @Test
    void oldAddressIsToldAboutTheChange() {
        User user = Users.customer();
        String newEmail = Users.randomEmail();

        changeEmail(user, newEmail, Users.PASSWORD).statusCode(200);

        assertEquals(1, mailbox.getMailsSentTo(user.email()).size());
        assertTrue(mailbox.getMailsSentTo(user.email()).get(0).getText().contains(newEmail));
    }

    @Test
    void wrongPasswordDoesNotChangeTheEmail() {
        User user = Users.customer();

        ValidatableResponse response = changeEmail(user, Users.randomEmail(), "Wrong0ld!pass");

        response.statusCode(400);
        login(user.email(), Users.PASSWORD).statusCode(200);
    }

    @Test
    void sameEmailIsBadRequest() {
        User user = Users.customer();

        ValidatableResponse response = changeEmail(user, user.email(), Users.PASSWORD);

        response.statusCode(400);
    }

    @Test
    void emailOfAnotherAccountIsConflict() {
        User user = Users.customer();
        User another = Users.professional();

        ValidatableResponse response = changeEmail(user, another.email(), Users.PASSWORD);

        response.statusCode(409).body("code", equalTo("EMAIL_ALREADY_REGISTERED"));
    }

    @Test
    void malformedEmailIsValidationError() {
        User user = Users.customer();

        ValidatableResponse response = changeEmail(user, "not-an-email", Users.PASSWORD);

        response.statusCode(400).body("code", equalTo("VALIDATION_ERROR"));
    }

    @Test
    void emailChangeNeedsAToken() {
        ValidatableResponse response = given().contentType(JSON)
                .body(Map.of("newEmail", Users.randomEmail(), "password", Users.PASSWORD))
                .patch(API + "/users/me/email").then();

        response.statusCode(401);
    }

    @Test
    void newTokenAfterTheEmailChangeIsValid() {
        User user = Users.customer();
        String token = changeEmail(user, Users.randomEmail(), Users.PASSWORD).statusCode(200).extract().path("token");

        ValidatableResponse response = given().auth().oauth2(token).get(API + "/customers/me").then();

        response.statusCode(200).body("id", equalTo(user.id().toString()));
    }

    // ---- helpers ----

    private static ValidatableResponse changePassword(final User user, final String old, final String password,
                                                      final String confirm) {
        return Users.as(user)
                .body(Map.of("oldPassword", old, "newPassword", password, "confirmPassword", confirm))
                .patch(API + "/users/me/password").then();
    }

    private static ValidatableResponse changeEmail(final User user, final String newEmail, final String password) {
        return Users.as(user).body(Map.of("newEmail", newEmail, "password", password))
                .patch(API + "/users/me/email").then();
    }

    private static ValidatableResponse login(final String email, final String password) {
        return given().contentType(JSON).body(Map.of("email", email, "password", password, "role", "CUSTOMER"))
                .post(API + "/auth/login").then();
    }
}
