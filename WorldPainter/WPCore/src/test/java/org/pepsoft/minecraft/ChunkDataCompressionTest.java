package org.pepsoft.minecraft;

import org.junit.Test;

import java.io.BufferedOutputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.util.Random;
import java.util.zip.DeflaterOutputStream;

import static org.junit.Assert.assertArrayEquals;

/**
 * Checks that chunk data is compressed to exactly the bytes a buffered deflating stream produces, whatever is written
 * and however much of it.
 */
public class ChunkDataCompressionTest {
    @Test
    public void compressesToTheSameBytesAsADeflatingStream() throws IOException {
        final Random random = new Random(20261125L);
        for (int round = 0; round < 40; round++) {
            final long seed = random.nextLong();
            // From nothing to several times the size of the buffers involved
            final int values = (round < 4) ? round : random.nextInt(200_000);
            final RegionFile.ChunkDataWriter writer = out -> {
                final Random content = new Random(seed);
                for (int i = 0; i < values; i++) {
                    switch (content.nextInt(5)) {
                        case 0 -> out.writeLong(content.nextInt(4));
                        case 1 -> out.writeInt(content.nextInt());
                        case 2 -> out.writeUTF("minecraft:stone");
                        case 3 -> out.write(content.nextInt(256));
                        default -> {
                            final byte[] bytes = new byte[content.nextInt(5000)];
                            out.write(bytes, 0, bytes.length);
                        }
                    }
                }
            };
            final ByteArrayOutputStream expected = new ByteArrayOutputStream();
            try (DataOutputStream out = new DataOutputStream(new BufferedOutputStream(new DeflaterOutputStream(expected), 16384))) {
                writer.write(out);
            }
            assertArrayEquals("round " + round, expected.toByteArray(), RegionFile.compressChunkData(writer));
        }
    }
}
