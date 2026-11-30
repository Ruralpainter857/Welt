package org.pepsoft.minecraft;

import org.junit.Test;

import java.util.zip.Deflater;

import static org.junit.Assert.assertEquals;

/** Checks how the compression level of chunks is read from its system property. */
public class RegionFileCompressionLevelTest {
    @Test
    public void validLevelsAreTakenAndOthersIgnored() {
        assertEquals(Deflater.DEFAULT_COMPRESSION, RegionFile.compressionLevel(null));
        assertEquals(4, RegionFile.compressionLevel("4"));
        assertEquals(0, RegionFile.compressionLevel(" 0 "));
        assertEquals(9, RegionFile.compressionLevel("9"));
        assertEquals(Deflater.DEFAULT_COMPRESSION, RegionFile.compressionLevel("10"));
        assertEquals(Deflater.DEFAULT_COMPRESSION, RegionFile.compressionLevel("-1"));
        assertEquals(Deflater.DEFAULT_COMPRESSION, RegionFile.compressionLevel("fast"));
    }
}
