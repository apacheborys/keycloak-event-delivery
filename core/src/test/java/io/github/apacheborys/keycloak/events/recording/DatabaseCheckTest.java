package io.github.apacheborys.keycloak.events.recording;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;

class DatabaseCheckTest {

    @Test
    void asksUntilTheDatabaseAnswersThenKeepsTheAnswer() {
        Deque<Optional<Boolean>> answers =
                new ArrayDeque<>(List.of(Optional.empty(), Optional.of(true), Optional.of(false)));
        int[] asked = {0};
        DatabaseCheck check =
                new DatabaseCheck(
                        () -> {
                            asked[0]++;
                            return answers.pop();
                        });
        assertFalse(check.getAsBoolean());
        assertTrue(check.getAsBoolean());
        assertTrue(check.getAsBoolean());
        assertEquals(2, asked[0]);
    }

    @Test
    void keepsANegativeAnswerToo() {
        DatabaseCheck check = new DatabaseCheck(() -> Optional.of(false));
        assertFalse(check.getAsBoolean());
        assertFalse(check.getAsBoolean());
    }
}
