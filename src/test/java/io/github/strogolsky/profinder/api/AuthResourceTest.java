package io.github.strogolsky.profinder.api;

import io.quarkus.mailer.MockMailbox;
import io.restassured.response.ValidatableResponse;
import io.quarkus.test.junit.QuarkusTest;
import jakarta.inject.Inject;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static io.restassured.RestAssured.given;
import static io.restassured.http.ContentType.JSON;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.equalTo;
import static org.hamcrest.Matchers.hasItem;
import static org.hamcrest.Matchers.notNullValue;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Registration, login and the password recovery of {@code /api/v1/auth}. An email is matched exactly as it was sent.
 */
@QuarkusTest
class AuthResourceTest extends ApiTestBase {

    private static final String NEW_PASSWORD = "NewPassw0rd!x";
    private static final String PROBLEM_JSON = "application/problem+json";
    private static final Pattern SIX_DIGITS = Pattern.compile("\\d{6}");

    @Inject
    MockMailbox mailbox;

    @BeforeEach
    void clearMailbox() {
        mailbox.clear();
    }

    // ---- register ----

    @Test
    void customerRegistersAndGetsAToken() {
        ValidatableResponse response = register(Users.credentials(Users.randomEmail(), "CUSTOMER"));

        response.statusCode(201).body("token", notNullValue());
    }

    @Test
    void professionalRegistersAndGetsAToken() {
        ValidatableResponse response = register(Users.credentials(Users.randomEmail(), "PROFESSIONAL"));

        response.statusCode(201).body("token", notNullValue());
    }

    @Test
    void takenEmailIsConflict() {
        String email = Users.randomEmail();
        register(Users.credentials(email, "CUSTOMER")).statusCode(201);

        ValidatableResponse response = register(Users.credentials(email, "CUSTOMER"));

        response.statusCode(409).contentType(PROBLEM_JSON).body("status", equalTo(409));
    }

    @Test
    void sameLettersInAnotherCaseAreAnotherAccount() {
        String email = Users.randomEmail();
        register(Users.credentials(email, "CUSTOMER")).statusCode(201);

        ValidatableResponse response = register(Users.credentials(email.toUpperCase(), "CUSTOMER"));

        response.statusCode(201);
    }

    @Test
    void invalidEmailIsValidationError() {
        ValidatableResponse response = register(Users.credentials("not-an-email", "CUSTOMER"));

        response.statusCode(400).contentType(PROBLEM_JSON)
                .body("code", equalTo("VALIDATION_ERROR"))
                .body("violations.field", hasItem(containsString("email")));
    }

    @Test
    void shortPasswordIsValidationError() {
        ValidatableResponse response = register(
                Map.of("email", Users.randomEmail(), "password", "short", "role", "CUSTOMER"));

        response.statusCode(400).body("code", equalTo("VALIDATION_ERROR"));
    }

    @Test
    void missingRoleIsValidationError() {
        ValidatableResponse response = register(Map.of("email", Users.randomEmail(), "password", Users.PASSWORD));

        response.statusCode(400).body("code", equalTo("VALIDATION_ERROR"));
    }

    @Test
    void unknownRoleIsBadRequest() {
        ValidatableResponse response = register(Users.credentials(Users.randomEmail(), "ADMIN"));

        response.statusCode(400);
    }

    @Test
    void brokenJsonIsBadRequest() {
        ValidatableResponse response = given().contentType(JSON).body("{not json")
                .post(API + "/auth/register").then();

        response.statusCode(400);
    }

    // ---- login ----

    @Test
    void registeredUserLogsIn() {
        String email = Users.randomEmail();
        register(Users.credentials(email, "CUSTOMER")).statusCode(201);

        ValidatableResponse response = login(Users.credentials(email, "CUSTOMER"));

        response.statusCode(200).body("token", notNullValue());
    }

    @Test
    void wrongPasswordIsUnauthorized() {
        String email = Users.randomEmail();
        register(Users.credentials(email, "CUSTOMER")).statusCode(201);

        ValidatableResponse response = login(
                Map.of("email", email, "password", "Wrong0rd!x1", "role", "CUSTOMER"));

        response.statusCode(401).body("code", equalTo("INVALID_CREDENTIALS"));
    }

    @Test
    void unknownEmailIsUnauthorizedLikeAWrongPassword() {
        ValidatableResponse response = login(Users.credentials(Users.randomEmail(), "CUSTOMER"));

        response.statusCode(401).body("code", equalTo("INVALID_CREDENTIALS"));
    }

    @Test
    void loginWithTheOtherRoleIsUnauthorized() {
        String email = Users.randomEmail();
        register(Users.credentials(email, "CUSTOMER")).statusCode(201);

        ValidatableResponse response = login(Users.credentials(email, "PROFESSIONAL"));

        response.statusCode(401).body("code", equalTo("INVALID_CREDENTIALS"));
    }

    @Test
    void invalidLoginBodyIsValidationError() {
        ValidatableResponse response = login(Map.of("email", "x"));

        response.statusCode(400).body("code", equalTo("VALIDATION_ERROR"));
    }

    // ---- password recovery ----

    @Test
    void unknownAccountGetsAcceptedAndNoMail() {
        String email = Users.randomEmail();

        ValidatableResponse response = requestRecovery(email);

        response.statusCode(202);
        assertTrue(mailbox.getMailsSentTo(email).isEmpty());
    }

    @Test
    void invalidEmailOfRecoveryIsValidationError() {
        ValidatableResponse response = requestRecovery("nope");

        response.statusCode(400).body("code", equalTo("VALIDATION_ERROR"));
    }

    @Test
    void codeFromTheMailResetsThePasswordOnlyOnce() {
        String email = Users.randomEmail();
        register(Users.credentials(email, "CUSTOMER")).statusCode(201);
        String code = recoveryCodeOf(email);

        ValidatableResponse first = resetPassword(email, NEW_PASSWORD, NEW_PASSWORD, code);
        ValidatableResponse second = resetPassword(email, NEW_PASSWORD, NEW_PASSWORD, code);

        first.statusCode(200).body("token", notNullValue());
        second.statusCode(400).body("code", equalTo("RESET_TOKEN_INVALID"));
        login(Map.of("email", email, "password", NEW_PASSWORD, "role", "CUSTOMER")).statusCode(200);
    }

    @Test
    void differentNewPasswordsAreRejected() {
        String email = Users.randomEmail();
        register(Users.credentials(email, "CUSTOMER")).statusCode(201);
        String code = recoveryCodeOf(email);

        ValidatableResponse response = resetPassword(email, NEW_PASSWORD, "Other0rd!xx", code);

        response.statusCode(400);
    }

    @Test
    void fiveWrongCodesLockTheResetEvenForTheRightCode() {
        String email = Users.randomEmail();
        register(Users.credentials(email, "CUSTOMER")).statusCode(201);
        String code = recoveryCodeOf(email);
        String wrong = "000000".equals(code) ? "111111" : "000000";
        for (int attempt = 0; attempt < 5; attempt++) {
            resetPassword(email, NEW_PASSWORD, NEW_PASSWORD, wrong).statusCode(400)
                    .body("code", equalTo("RESET_TOKEN_INVALID"));
        }

        ValidatableResponse locked = resetPassword(email, NEW_PASSWORD, NEW_PASSWORD, code);

        locked.statusCode(429).header("Retry-After", notNullValue());
    }

    // ---- helpers ----

    private static ValidatableResponse register(final Object body) {
        return given().contentType(JSON).body(body).post(API + "/auth/register").then();
    }

    private static ValidatableResponse login(final Object body) {
        return given().contentType(JSON).body(body).post(API + "/auth/login").then();
    }

    private static ValidatableResponse requestRecovery(final String email) {
        return given().contentType(JSON).body(Map.of("email", email)).post(API + "/auth/password-recovery").then();
    }

    private static ValidatableResponse resetPassword(final String email, final String password,
                                                     final String confirmation, final String code) {
        return given().contentType(JSON)
                .body(Map.of("email", email, "newPassword", password, "confirmPassword", confirmation,
                        "verificationCode", code))
                .patch(API + "/auth/password-recovery").then();
    }

    private String recoveryCodeOf(final String email) {
        requestRecovery(email).statusCode(202);
        var mails = mailbox.getMailsSentTo(email);
        assertEquals(1, mails.size());
        Matcher code = SIX_DIGITS.matcher(mails.get(0).getText());
        assertTrue(code.find(), "the mail holds a 6-digit code");
        return code.group();
    }
}
