/*
 * SPDX-License-Identifier: GPL-3.0-only
 * Copyright (C) ImKani. FocusRestore https://github.com/ImKani/FocusRestore
 */
package io.github.imkani.focusrestore;

import org.junit.Test;

import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.charset.StandardCharsets;
import java.util.stream.Stream;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

public class LibXposedMetadataTest {
    @Test public void modernEntryAndStaticSystemUiScopeArePackaged() throws Exception {
        String entry = readResource("META-INF/xposed/java_init.list").trim();
        assertEquals("io.github.imkani.focusrestore.FocusRestoreHook", entry);
        assertEquals(FocusRestoreHook.class, Class.forName(entry));
        assertEquals("com.android.systemui",
                readResource("META-INF/xposed/scope.list").trim());
        String module = readResource("META-INF/xposed/module.prop");
        assertTrue(module.contains("minApiVersion=102"));
        assertTrue(module.contains("targetApiVersion=102"));
        assertTrue(module.contains("staticScope=true"));
    }

    @Test public void productionSourcesDoNotDependOnLegacyXposedPackages() throws Exception {
        Path sourceRoot = Paths.get("app/src/main/java");
        try (Stream<Path> files = Files.walk(sourceRoot)) {
            files.filter(path -> path.toString().endsWith(".java"))
                    .forEach(path -> {
                        try {
                            String source = new String(Files.readAllBytes(path), StandardCharsets.UTF_8);
                            assertTrue(path + " still references the legacy Xposed API",
                                    !source.contains("de.robv.android.xposed"));
                        } catch (Exception failure) {
                            throw new IllegalStateException("cannot inspect " + path, failure);
                        }
                    });
        }
        String build = new String(Files.readAllBytes(Paths.get("app/build.gradle")), StandardCharsets.UTF_8);
        assertTrue(build.contains("io.github.libxposed:api:102.0.0"));
        assertTrue(!build.contains("de.robv.android.xposed:api"));
    }

    private static String readResource(String name) throws Exception {
        try (InputStream input = LibXposedMetadataTest.class.getClassLoader()
                .getResourceAsStream(name)) {
            if (input == null) throw new AssertionError("missing resource " + name);
            return new String(input.readAllBytes(), StandardCharsets.UTF_8);
        }
    }
}
