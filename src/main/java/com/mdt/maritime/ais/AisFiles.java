package com.mdt.maritime.ais;

import java.io.IOException;
import java.io.InputStream;
import java.util.Locale;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

/** AIS files often come zipped: one CSV inside a ZIP. */
final class AisFiles {

    private AisFiles() {
    }

    static boolean isZip(String filename) {
        return filename != null && filename.toLowerCase(Locale.ROOT).endsWith(".zip");
    }

    /** The first CSV file inside a ZIP, read as it streams in: nothing is unpacked to disk. */
    static InputStream firstCsv(InputStream zipped) throws IOException {
        ZipInputStream zip = new ZipInputStream(zipped);
        for (ZipEntry entry = zip.getNextEntry(); entry != null; entry = zip.getNextEntry()) {
            String name = entry.getName().toLowerCase(Locale.ROOT);
            if (!entry.isDirectory() && (name.endsWith(".csv") || name.endsWith(".txt"))) {
                return zip;
            }
        }
        throw new AisCsv.Unreadable("No CSV file in the ZIP");
    }
}
