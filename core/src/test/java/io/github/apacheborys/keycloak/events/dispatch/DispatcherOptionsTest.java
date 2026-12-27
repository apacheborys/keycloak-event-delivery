package io.github.apacheborys.keycloak.events.dispatch;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import org.junit.jupiter.api.Test;
import org.keycloak.Config;

class DispatcherOptionsTest {

    @Test
    void readsOptionsWithDefaults() {
        Config.Scope scope = mock(Config.Scope.class);
        when(scope.getLong(anyString(), anyLong())).thenAnswer(i -> i.getArgument(1));
        when(scope.getInt(anyString(), anyInt())).thenAnswer(i -> i.getArgument(1));
        when(scope.getInt("batch-size", 50)).thenReturn(10);
        DispatcherOptions o = DispatcherOptions.from(scope);
        assertEquals(10, o.batchSize());
        assertEquals(DispatcherOptions.DEFAULTS.leaseMs(), o.leaseMs());
        assertEquals(8, DispatcherOptions.metadata().size());
    }

    @Test
    void refusesNonsense() {
        assertThrows(
                IllegalArgumentException.class,
                () -> new DispatcherOptions(0, 50, 4, 60_000, 10_000, 20, 7, 100));
        assertThrows(
                IllegalArgumentException.class,
                () -> new DispatcherOptions(2_000, 50, 4, 20_000, 10_000, 20, 7, 100));
    }
}
