package io.github.choinchan.logtailpager;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;

class CursorTest {

    @Test
    void encodeAndParseRoundTrip() {
        Cursor cursor = new Cursor(2, 5231, 256, 0x9ac1f0d2L);
        assertThat(cursor.encode()).isEqualTo("2.5231.256.9ac1f0d2");
        assertThat(Cursor.parse(cursor.encode())).isEqualTo(cursor);
        Cursor end = new Cursor(1, Cursor.END, 0, 0);
        assertThat(Cursor.parse(end.encode())).isEqualTo(end);
    }

    /** The length says how many bytes to read into memory, and the cursor comes from a URL. */
    @Test
    void aCheckLengthWeWouldNeverWriteIsRefusedBeforeAnyMemoryIsTaken() {
        for (String bad : new String[] {"0.10.2147483647.0", "0.5000000000.2147483647.0", "0.-1.257.0", "0.10.0.0", "0.9000.10.0"}) {
            assertThatThrownBy(() -> Cursor.parse(bad)).as(bad).isInstanceOf(IllegalArgumentException.class);
        }
    }

    @Test
    void garbageIsRefused() {
        for (String bad : new String[] {"", "1", "a.b.c.d", "1.2.3", "1.2.3.4.5", "-1.5.0.0", "0.-5.0.0", "0.5.-1.0", "../x"}) {
            assertThatThrownBy(() -> Cursor.parse(bad)).as(bad).isInstanceOf(IllegalArgumentException.class);
        }
    }
}
