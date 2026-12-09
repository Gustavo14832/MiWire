package com.limelight.utils;

import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34)
public class CacheReplacementTest {
    @Rule public TemporaryFolder temp = new TemporaryFolder();

    @Test public void failedReplacementKeepsTheLastCompleteFile() throws IOException {
        File target = temp.newFile("cover");
        byte[] old = {1, 2}, updated = {3, 4, 5};
        Files.write(target.toPath(), old);
        try {
            CacheHelper.replaceCacheFile(target, out -> {
                out.write(42);
                assertArrayEquals(old, Files.readAllBytes(target.toPath()));
                CacheHelper.writeInputStreamToOutputStream(new ByteArrayInputStream(updated), out, 2);
            });
            fail("Expected the size limit to reject the transfer");
        } catch (IOException expected) {
            assertArrayEquals(old, Files.readAllBytes(target.toPath()));
        }
        CacheHelper.replaceCacheFile(target, out ->
                CacheHelper.writeInputStreamToOutputStream(new ByteArrayInputStream(updated), out, updated.length));
        assertArrayEquals(updated, Files.readAllBytes(target.toPath()));
        assertArrayEquals(new String[]{"cover"}, temp.getRoot().list());
    }
}
