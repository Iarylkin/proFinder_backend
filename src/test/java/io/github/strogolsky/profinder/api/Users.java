package io.github.strogolsky.profinder.api;

import io.restassured.path.json.JsonPath;
import io.restassured.specification.RequestSpecification;

import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.Map;
import java.util.UUID;

import static io.restassured.RestAssured.given;
import static io.restassured.http.ContentType.JSON;

/**
 * The users of the API tests: registers a user through the real endpoint and hands back what a test needs.
 */
final class Users {

    static final String PASSWORD = "Passw0rd!x1";

    /** A registered user: the address it signed up with, its token and its id (the {@code sub} of the token). */
    record User(String email, String token, UUID id) {
    }

    private Users() {
    }

    static User customer() {
        return register("CUSTOMER");
    }

    static User professional() {
        return register("PROFESSIONAL");
    }

    /** A request sent on behalf of the user: its token and a JSON body. */
    static RequestSpecification as(final User user) {
        return given().auth().oauth2(user.token()).contentType(JSON);
    }

    static String randomEmail() {
        return "user-" + UUID.randomUUID() + "@example.com";
    }

    static Map<String, String> credentials(final String email, final String role) {
        return Map.of("email", email, "password", PASSWORD, "role", role);
    }

    private static User register(final String role) {
        String email = randomEmail();
        String token = given().contentType(JSON).body(credentials(email, role))
                .post(ApiTestBase.API + "/auth/register").then().statusCode(201).extract().path("token");
        return new User(email, token, UUID.fromString(subjectOf(token)));
    }

    private static String subjectOf(final String token) {
        String payload = token.split("\\.")[1];
        return JsonPath.from(new String(Base64.getUrlDecoder().decode(payload), StandardCharsets.UTF_8))
                .getString("sub");
    }
}
