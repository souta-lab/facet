package org.soutalab.facet.vulkan;

import org.junit.jupiter.api.Test;

import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The client thread records texture parameters while the full-frame render worker reads them. A reader must only
 * ever get a value that was recorded, and a version it can see must already have its value.
 */
class TextureParameterRecordTwoThreadsTest {

    private static final int MIN_FILTER = 0x2801;
    private static final int LINEAR = 0x2601;
    private static final int LOD_BIAS = 0x8501;
    private static final float BIAS = -0.5f;
    private static final int NAMES = 20_000;
    private static final int ROUNDS = 12;

    /** One reader's check of one name; answers what was wrong, or null. */
    private interface Check {
        String wrong(TextureParameterRecord record, int name);
    }

    @Test
    void aReaderNeverSeesAHalfRecordedIntValue() throws Exception {
        assertNeverWrong((record, name) -> {
            if (!record.isRecorded(name, MIN_FILTER)) {
                return null;
            }
            int value = record.valueOrDefault(name, MIN_FILTER);
            int raw = record.recordedValue(name, MIN_FILTER);
            return value == LINEAR && raw == LINEAR ? null : "min filter " + value + " / " + raw;
        });
    }

    @Test
    void aReaderNeverSeesAHalfRecordedFloatValue() throws Exception {
        assertNeverWrong((record, name) -> {
            float value = record.floatValueOr(name, LOD_BIAS, 9.0f);
            return value == BIAS || value == 9.0f ? null : "lod bias " + value;
        });
    }

    @Test
    void aVersionAReaderSeesAlreadyHasItsValues() throws Exception {
        assertNeverWrong((record, name) -> {
            int version = record.version(name);
            if (version >= 1 && record.recordedValue(name, MIN_FILTER) != LINEAR) {
                return "version " + version + " without its min filter";
            }
            if (version >= 2 && record.floatValueOr(name, LOD_BIAS, 9.0f) != BIAS) {
                return "version " + version + " without its lod bias";
            }
            return version >= 3 && !record.borderColor(name, new float[4])
                    ? "version " + version + " without its border colour" : null;
        });
    }

    private static void assertNeverWrong(Check check) throws Exception {
        AtomicInteger reads = new AtomicInteger();
        for (int round = 0; round < ROUNDS; round++) {
            TextureParameterRecord record = new TextureParameterRecord();
            AtomicInteger newest = new AtomicInteger(1);
            AtomicBoolean running = new AtomicBoolean(true);
            AtomicReference<String> wrong = new AtomicReference<>();
            Thread reader = new Thread(() -> {
                while (running.get() && wrong.get() == null) {
                    int name = newest.get();
                    try {
                        wrong.set(check.wrong(record, name));
                    } catch (RuntimeException error) {
                        wrong.set(error.toString());
                    }
                    reads.incrementAndGet();
                }
            }, "texture-parameter-reader");
            reader.start();
            try {
                for (int name = 1; name <= NAMES && wrong.get() == null; name++) {
                    newest.set(name);
                    record.set(name, MIN_FILTER, LINEAR, "two-threads-test");
                    record.setFloat(name, LOD_BIAS, BIAS, "two-threads-test");
                    record.setBorderColor(name, 1.0f, 1.0f, 1.0f, 1.0f, "two-threads-test");
                }
            } finally {
                running.set(false);
                reader.join();
            }
            assertNull(wrong.get(), "a reader saw a value nobody recorded");
        }
        assertTrue(reads.get() > 0, "the reader ran beside the writer");
    }
}
