package io.github.apacheborys.keycloak.events.transport.http;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.keycloak.util.JsonSerialization;

class SignatureTest {

    /** The vectors shared with the PHP verifier, computed outside Java. */
    @Test
    @SuppressWarnings("unchecked")
    void matchesTheSharedVectors() throws IOException {
        Map<String, Object> file;
        try (InputStream in = Files.newInputStream(Path.of("../docs/signature-vectors.json"))) {
            file = JsonSerialization.readValue(in, Map.class);
        }
        List<Map<String, Object>> vectors = (List<Map<String, Object>>) file.get("vectors");
        assertFalse(vectors.isEmpty());
        for (Map<String, Object> v : vectors) {
            assertEquals(
                    v.get("header"),
                    Signature.header(
                            (String) v.get("secret"),
                            ((Number) v.get("timestamp")).longValue(),
                            ((String) v.get("body")).getBytes(StandardCharsets.UTF_8)),
                    (String) v.get("name"));
        }
    }
}
