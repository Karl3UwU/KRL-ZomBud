package io.github.karl3uwu.zombud.core;

import static org.junit.jupiter.api.Assertions.*;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Set;
import java.util.stream.Stream;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.networknt.schema.JsonSchema;
import com.networknt.schema.JsonSchemaFactory;
import com.networknt.schema.SchemaValidatorsConfig;
import com.networknt.schema.SpecVersion;
import com.networknt.schema.ValidationMessage;

/**
 * The example files agree with schema/session-v1.schema.json (test-only validator dependency). The agent's Java
 * reader is checked against the same files in SessionFileTest (agent unit tests), so schema and reader can't drift
 * apart unnoticed. Lives in krl-core so CI, which has no game jar, validates the schema and examples too.
 */
class SessionSchemaTest {
    /** The repo's schema/ folder: set by core/build.gradle, falls back to the path seen from java/core. */
    private static final Path SCHEMA_DIR = Path.of(System.getProperty("krl.test.schemaDir", "../../schema"));
    private static final Path SCHEMA = SCHEMA_DIR.resolve("session-v1.schema.json");
    private static final Path EXAMPLES = SCHEMA_DIR.resolve("examples");
    private static final ObjectMapper JSON = new ObjectMapper();

    private static JsonSchema schema() throws IOException {
        SchemaValidatorsConfig config = SchemaValidatorsConfig.builder().formatAssertionsEnabled(true).build();
        return JsonSchemaFactory.getInstance(SpecVersion.VersionFlag.V202012)
            .getSchema(Files.readString(SCHEMA), config);
    }

    static Stream<Path> validExamples() throws IOException {
        return Files.list(EXAMPLES).filter(p -> p.toString().endsWith(".json")).sorted();
    }

    static Stream<Path> invalidExamples() throws IOException {
        // not-json.json can't even be parsed, so there is nothing to validate
        return Files.list(EXAMPLES.resolve("invalid")).sorted()
            .filter(p -> !p.getFileName().toString().equals("not-json.json"));
    }

    @ParameterizedTest
    @MethodSource("validExamples")
    void validExamplesMatchTheSchema(Path file) throws Exception {
        JsonNode node = JSON.readTree(Files.readString(file));
        Set<ValidationMessage> errors = schema().validate(node);
        assertTrue(errors.isEmpty(), file + ": " + errors);
    }

    @ParameterizedTest
    @MethodSource("invalidExamples")
    void invalidExamplesBreakTheSchema(Path file) throws Exception {
        JsonNode node = JSON.readTree(Files.readString(file));
        assertFalse(schema().validate(node).isEmpty(), file + " should not match the schema");
    }
}
