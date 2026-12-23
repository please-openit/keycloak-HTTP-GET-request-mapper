package it.pleaseopen;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.io.IOException;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.ServiceLoader;
import java.util.stream.Collectors;

import com.sun.net.httpserver.Headers;
import com.sun.net.httpserver.HttpServer;
import org.apache.http.impl.client.CloseableHttpClient;
import org.apache.http.impl.client.HttpClients;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.keycloak.connections.httpclient.HttpClientProvider;
import org.keycloak.models.KeycloakSession;
import org.keycloak.models.ProtocolMapperModel;
import org.keycloak.models.UserModel;
import org.keycloak.models.UserSessionModel;
import org.keycloak.protocol.ProtocolMapper;
import org.keycloak.provider.ProviderConfigProperty;
import org.keycloak.representations.AccessToken;
import org.keycloak.representations.IDToken;

/** Tests the mapper against a local HTTP server that records the last request. */
class HttpGetRequestMapperTest {

    private final HttpGetRequestMapper mapper = new HttpGetRequestMapper();
    private final KeycloakSession session = mock(KeycloakSession.class);
    private final UserSessionModel userSession = mock(UserSessionModel.class);
    private final UserModel user = mock(UserModel.class);
    private final ProtocolMapperModel model = new ProtocolMapperModel();
    private final CloseableHttpClient client = HttpClients.createDefault();
    private HttpServer server;
    private int status = 200;
    private String body = "{\"id\": \"from-service\", \"level\": 3}";
    private String requested;
    private Headers headers;

    @BeforeEach
    void setUp() throws IOException {
        server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        server.createContext("/", exchange -> {
            requested = exchange.getRequestMethod() + " " + exchange.getRequestURI();
            headers = exchange.getRequestHeaders();
            byte[] content = body.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(status, content.length);
            exchange.getResponseBody().write(content);
            exchange.close();
        });
        server.start();

        HttpClientProvider http = mock(HttpClientProvider.class);
        when(http.getHttpClient()).thenReturn(client);
        when(http.getMaxConsumedResponseSize()).thenReturn(HttpClientProvider.DEFAULT_MAX_CONSUMED_RESPONSE_SIZE);
        when(session.getProvider(HttpClientProvider.class)).thenReturn(http);
        when(user.getId()).thenReturn("1234");
        when(user.getUsername()).thenReturn("ada");
        when(user.getEmail()).thenReturn("ada@example.com");
        when(userSession.getUser()).thenReturn(user);

        model.setName("test");
        model.setConfig(new HashMap<>(Map.of(
                "URL", url("/users/$userID"), "field", "id", "timeout", "5000",
                "claim.name", "external", "jsonType.label", "String")));
    }

    @AfterEach
    void tearDown() throws IOException {
        server.stop(0);
        client.close();
    }

    @Test
    void mapsAFieldOfTheResponse() {
        assertEquals("from-service", accessTokenClaim());
        assertEquals("GET /users/1234", requested);
    }

    @Test
    void replacesEveryPlaceholder() {
        model.getConfig().put("URL", url("/$userID/$userName?mail=$userEmail&again=$userID"));
        accessTokenClaim();
        assertEquals("GET /1234/ada?mail=ada@example.com&again=1234", requested);
    }

    @ParameterizedTest(name = "{0} sent as {1}")
    @CsvSource({
            "ada@example.com, ada@example.com",
            "ada.l-b_c@sub.example-1.org, ada.l-b_c@sub.example-1.org",
            "o'neil@example.com, o'neil@example.com",
            // A plus sign is read as a space in a query string.
            "ada+tag@example.com, ada%2Btag@example.com",
    })
    void sendsAValidEmail(String email, String sent) {
        when(user.getEmail()).thenReturn(email);
        model.getConfig().put("URL", url("/q?email=$userEmail&role=user"));
        assertEquals("from-service", accessTokenClaim());
        assertEquals("GET /q?email=" + sent + "&role=user", requested);
    }

    /** The service is not called, and the token is still issued. */
    @ParameterizedTest
    @NullSource
    @ValueSource(strings = {"", "ada", "ada@", "@example.com", "a@b@example.com", "x&role=admin@example.com", "x@example.com&role=admin",
            "pay$1@example.com", "$userID@example.com", "ada#a@example.com", "ada?a@example.com", "../a@example.com", "a%26b@example.com",
            "a b@example.com", "ada@example.com\r\nX: y"})
    void refusesAnInvalidEmail(String email) {
        when(user.getEmail()).thenReturn(email);
        model.getConfig().put("URL", url("/q?email=$userEmail&role=user"));
        assertNoValue();
        assertNull(requested);
    }

    @ParameterizedTest
    @ValueSource(strings = {"ada", "ada.lovelace", "ada@example.com", "f:3f1c:ada", "ad\u00e9la\u00efde", "0c1f7a52-9d3b-4a55-8f0e-1d2c3b4a5968"})
    void sendsAValidIdAndUsername(String value) {
        when(user.getId()).thenReturn(value);
        when(user.getUsername()).thenReturn(value);
        for (String variable : List.of("$userID", "$userName")) {
            model.getConfig().put("URL", url("/users/" + variable));
            assertEquals("from-service", accessTokenClaim());
            assertEquals("/users/" + value, URLDecoder.decode(requested.substring("GET ".length()), StandardCharsets.UTF_8));
        }
    }

    @ParameterizedTest
    @NullSource
    @ValueSource(strings = {"", "../admin", "a?b", "a&b", "a#b", "a%2Fb", "a$1", "a b", "a\nb"})
    void refusesAnInvalidIdOrUsername(String value) {
        when(user.getId()).thenReturn(value);
        when(user.getUsername()).thenReturn(value);
        for (String variable : List.of("$userID", "$userName")) {
            model.getConfig().put("URL", url("/users/" + variable));
            assertNoValue();
            assertNull(requested);
        }
    }

    /** A user without email must not be blocked by a URL that does not use it. */
    @Test
    void ignoresAnUnusedVariable() {
        when(user.getEmail()).thenReturn(null);
        when(user.getUsername()).thenReturn("a&b");
        assertEquals("from-service", accessTokenClaim());
    }

    @Test
    void convertsTheFieldToText() {
        model.getConfig().put("field", "level");
        assertEquals("3", accessTokenClaim());
    }

    @Test
    void sendsTheConfiguredHeaders() {
        model.getConfig().put("headers", "[{\"key\":\"X-Api-Key\",\"value\":\"abc\"},{\"key\":\"X-Tenant\",\"value\":\"t1\"}]");
        accessTokenClaim();
        assertEquals("abc", headers.getFirst("X-Api-Key"));
        assertEquals("t1", headers.getFirst("X-Tenant"));
    }

    /** A failure of the service must not prevent the user from logging in. */
    @Test
    void keepsTheTokenWhenTheServiceFails() {
        model.getConfig().put("field", "missing");
        assertNoValue();

        body = "not json";
        status = 500;
        assertNoValue();

        server.stop(0);
        assertNoValue();
    }

    @Test
    void mapsEveryKindOfToken() {
        AccessToken userInfo = new AccessToken();
        AccessToken introspection = new AccessToken();
        IDToken idToken = new IDToken();
        mapper.transformUserInfoToken(userInfo, model, session, userSession, null);
        mapper.transformIntrospectionToken(introspection, model, session, userSession, null);
        mapper.transformIDToken(idToken, model, session, userSession, null);
        for (IDToken token : List.of(userInfo, introspection, idToken)) {
            assertEquals("from-service", token.getOtherClaims().get("external"));
        }
    }

    @Test
    void declaresItsConfiguration() {
        List<String> names = mapper.getConfigProperties().stream()
                .map(ProviderConfigProperty::getName).collect(Collectors.toList());
        assertTrue(names.containsAll(List.of("URL", "field", "headers", "timeout", "claim.name", "access.token.claim",
                "id.token.claim", "userinfo.token.claim")), names::toString);
    }

    @Test
    void isRegistered() {
        assertEquals("HTTP-GET-request-mapper", mapper.getId());
        assertTrue(ServiceLoader.load(ProtocolMapper.class).stream()
                .anyMatch(provider -> provider.type().equals(HttpGetRequestMapper.class)));
    }

    /**
     * Reflection is used because the compiler does not catch an API change when Maven reuses
     * classes compiled against another Keycloak version.
     */
    @Test
    void implementsEveryAbstractMethod() {
        for (Method method : HttpGetRequestMapper.class.getMethods()) {
            assertFalse(Modifier.isAbstract(method.getModifiers()), () -> "Not implemented: " + method);
        }
    }

    private void assertNoValue() {
        Object claim = accessTokenClaim();
        assertTrue(claim == null || "".equals(claim), () -> "Unexpected claim: " + claim);
    }

    private Object accessTokenClaim() {
        AccessToken token = new AccessToken();
        assertEquals(token, mapper.transformAccessToken(token, model, session, userSession, null));
        return token.getOtherClaims().get("external");
    }

    private String url(String path) {
        return "http://127.0.0.1:" + server.getAddress().getPort() + path;
    }
}
