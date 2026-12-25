package uy.chivito.orderapi;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.UUID;

import com.networknt.schema.InputFormat;
import com.networknt.schema.SchemaRegistry;
import com.networknt.schema.SpecificationVersion;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.data.domain.Range;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.yaml.snakeyaml.Yaml;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * Real HTTP responses and stream entries against the files in contracts/.
 * A real port, not MockMvc: MockMvc never renders Spring Boot's error body.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = "truck.requeue.every=1h")
@Import(TestcontainersConfiguration.class)
class ContractTest {

    private static final JsonMapper JSON = new JsonMapper();
    private static final SchemaRegistry SCHEMAS =
            SchemaRegistry.withDefaultDialect(SpecificationVersion.DRAFT_2020_12);
    private static final Path CONTRACTS = Path.of("../contracts");
    private static final JsonNode API = openApi();

    private final HttpClient http = HttpClient.newHttpClient();

    @Value("${local.server.port}") int port;
    @Autowired StringRedisTemplate redis;
    @Autowired JdbcClient jdbc;
    @Autowired PostgreSQLContainer postgres;

    @BeforeEach
    void clean() {
        redis.delete(KitchenQueue.STREAM);
    }

    @Test
    void menu() throws Exception {
        check("get", "/menu", 200, send("GET", "/menu", null, null));
    }

    @Test
    void orderInEveryState() throws Exception {
        var created = order("{\"item\":\"chivito-vegano\",\"quantity\":2}");
        check("post", "/orders", 201, created);
        var location = created.headers().firstValue("Location").orElseThrow();
        assertThat(location).matches(API.at("/paths/~1orders/post/responses/201/headers/Location/schema/pattern").asString());
        var id = UUID.fromString(location.substring("/orders/".length()));

        assertThat(getOrder(id).get("status").asString()).isEqualTo("RECEIVED");
        // The same changes kitchen-worker's OrderBook makes
        jdbc.sql("UPDATE orders SET status = 'COOKING', cooking_started_at = now(), cooked_by = 'cook' WHERE id = :id")
                .param("id", id).update();
        assertThat(getOrder(id).get("status").asString()).isEqualTo("COOKING");
        jdbc.sql("UPDATE orders SET status = 'READY', ready_at = now() WHERE id = :id").param("id", id).update();
        assertThat(getOrder(id).get("status").asString()).isEqualTo("READY");
    }

    @Test
    void streamEntry() throws Exception {
        order("{\"item\":\"chivito-vegano\",\"quantity\":1}");

        var entry = redis.opsForStream().range(KitchenQueue.STREAM, Range.unbounded()).getFirst().getValue();
        var schema = SCHEMAS.getSchema(Files.readString(CONTRACTS.resolve("order-queued.schema.json")));
        assertThat(schema.validate(JSON.writeValueAsString(entry), InputFormat.JSON)).isEmpty();
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "{}", "{bad", "null", "[]",
            "{\"item\":\"chivito-vegano\"}",
            "{\"quantity\":1}",
            "{\"item\":\"\",\"quantity\":1}",
            "{\"item\":\"hamburguesa\",\"quantity\":1}",
            "{\"item\":\"chivito-vegano\",\"quantity\":0}",
            "{\"item\":\"chivito-vegano\",\"quantity\":21}",
            "{\"item\":\"chivito-vegano\",\"quantity\":null}"})
    void invalidOrder(String body) throws Exception {
        check("post", "/orders", 400, order(body));
    }

    @Test
    void otherErrors() throws Exception {
        check("post", "/orders", 415, send("POST", "/orders", "text/plain", "x"));
        check("post", "/orders", 405, send("PUT", "/orders", null, null));
        check("get", "/menu", 405, send("DELETE", "/menu", null, null));
        check("get", "/orders/{id}", 400, send("GET", "/orders/not-a-uuid", null, null));
        check("get", "/orders/{id}", 404, send("GET", "/orders/" + UUID.randomUUID(), null, null));
    }

    @Test
    void databaseDown() throws Exception {
        var newOrder = "{\"item\":\"chivito-vegano\",\"quantity\":1}";
        check("post", "/orders", 201, order(newOrder));
        var docker = postgres.getDockerClient();
        docker.pauseContainerCmd(postgres.getContainerId()).exec();
        try {
            var start = Instant.now();
            check("post", "/orders", 503, order(newOrder));
            assertThat(Duration.between(start, Instant.now())).isLessThan(Duration.ofSeconds(8));

            start = Instant.now();
            check("get", "/orders/{id}", 503, send("GET", "/orders/" + UUID.randomUUID(), null, null));
            assertThat(Duration.between(start, Instant.now())).isLessThan(Duration.ofSeconds(8));

            check("get", "/menu", 200, send("GET", "/menu", null, null));
        } finally {
            docker.unpauseContainerCmd(postgres.getContainerId()).exec();
        }
        check("post", "/orders", 201, order(newOrder));
    }

    private JsonNode getOrder(UUID id) throws Exception {
        var response = send("GET", "/orders/" + id, null, null);
        check("get", "/orders/{id}", 200, response);
        return JSON.readTree(response.body());
    }

    private HttpResponse<String> order(String body) throws Exception {
        return send("POST", "/orders", "application/json", body);
    }

    private HttpResponse<String> send(String method, String path, String contentType, String body) throws Exception {
        var request = HttpRequest.newBuilder(URI.create("http://localhost:" + port + path))
                .method(method, body == null
                        ? HttpRequest.BodyPublishers.noBody() : HttpRequest.BodyPublishers.ofString(body));
        if (contentType != null) {
            request.header("Content-Type", contentType);
        }
        return http.send(request.build(), HttpResponse.BodyHandlers.ofString());
    }

    /** Status, content type and body must match what the OpenAPI file documents for this operation. */
    private static void check(String method, String path, int status, HttpResponse<String> response) {
        assertThat(response.statusCode()).isEqualTo(status);
        var operation = API.at("/paths/" + path.replace("/", "~1") + "/" + method);
        var documented = operation.at("/responses/" + status);
        if (documented.has("$ref")) {
            documented = API.at(documented.get("$ref").asString().substring(1));
        }
        assertThat(documented.isMissingNode()).as("%s %s -> %s is documented", method, path, status).isFalse();

        var contentType = response.headers().firstValue("Content-Type").orElse("");
        var media = documented.path("content").path(contentType);
        assertThat(media.isMissingNode()).as("content type %s is documented", contentType).isFalse();

        // The response's schema, with the file's components beside it so that $ref resolves
        var schema = (ObjectNode) media.get("schema").deepCopy();
        schema.set("components", API.get("components"));
        assertThat(SCHEMAS.getSchema(schema).validate(response.body(), InputFormat.JSON,
                context -> context.executionConfig(config -> config.formatAssertionsEnabled(true))))
                .as(response.body()).isEmpty();
    }

    private static JsonNode openApi() {
        try (var file = Files.newBufferedReader(CONTRACTS.resolve("order-api.openapi.yaml"))) {
            return JSON.valueToTree(new Yaml().load(file));
        } catch (java.io.IOException e) {
            throw new java.io.UncheckedIOException(e);
        }
    }
}
