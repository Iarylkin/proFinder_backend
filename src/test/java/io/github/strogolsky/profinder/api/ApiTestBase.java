package io.github.strogolsky.profinder.api;

import io.github.strogolsky.profinder.core.search.OrderSearchService;
import io.github.strogolsky.profinder.core.search.ProfessionalSearchService;
import io.quarkus.test.common.QuarkusTestResource;
import io.quarkus.test.InjectMock;
import org.junit.jupiter.api.Tag;

/**
 * Base of the tests of the REST resources: the whole application runs on real databases (and a real Redis) and
 * the requests go over HTTP. Quarkus resets the RestAssured base path before every test and does not add
 * {@code quarkus.rest.path}, so a test builds its paths from {@link #API}.
 * <p>
 * Elasticsearch is not available in these tests, so the two search services are replaced by mocks: what is saved to
 * or deleted from the index is not what these tests check. Every test makes its own users with a random email, so
 * tests do not depend on each other and nothing has to be cleaned.
 * </p>
 */
@Tag("api")
@QuarkusTestResource(JwtTestKeys.class)
public abstract class ApiTestBase {

    /** The root path of the REST API: {@code quarkus.rest.path} plus the version. */
    protected static final String API = "/api/v1";

    @InjectMock
    protected OrderSearchService orderSearch;

    @InjectMock
    protected ProfessionalSearchService professionalSearch;
}
