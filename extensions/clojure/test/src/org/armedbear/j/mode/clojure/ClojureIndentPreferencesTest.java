package org.armedbear.j.mode.clojure;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.atomic.AtomicBoolean;
import org.armedbear.j.EditorHarness;
import org.armedbear.j.Preferences;
import org.armedbear.j.Line;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

public class ClojureIndentPreferencesTest {
    private static final String BODY_EDN = "{:extra-indents {my.app/f [[:inner 0]]}}";
    private static final String ALIGN_EDN = "{:extra-indents {my.app/f [[:default]]}}";
    private static final String BLOCK_EDN = "{:extra-indents {my.app/f [[:block 2]]}}";
    private static final String BAD_EDN = "{:extra-indents {f [[:widget]]}}";

    @TempDir
    Path directory;

    private Path specFile(String name, String content) throws Exception {
        Path file = directory.resolve(name);
        Files.writeString(file, content);
        return file;
    }

    private static int indentation(ClojureIndentSpec spec) {
        ClojureMode mode = ClojureMode.create(90012);
        EditorHarness harness = EditorHarness.create("(my.app/f a b\nbody)").mode(mode);
        try {
            int[] result = new int[1];
            harness.buffer().withWriteLock(() -> {
                Line line = harness.buffer().getFirstLine().next();
                try (ClojureIndentation scope = new ClojureIndentation(mode, harness.buffer(), spec, false)) {
                    result[0] = scope.getCorrectIndentation(line, harness.buffer());
                }
            });
            return result[0];
        }
        finally {
            harness.close();
        }
    }

    @Test
    void constructionLoadsTheConfiguredSpec() throws Exception {
        Preferences preferences = new Preferences();
        preferences.setProperty(ClojureIndentPreferences.KEY, specFile("body.edn", BODY_EDN).toString());
        ClojureIndentPreferences holder = new ClojureIndentPreferences(preferences);
        assertEquals(2, indentation(holder.current()));
        assertNull(holder.diagnostic());
    }

    @Test
    void overwrittenFileIsInvisibleUntilPreferencesChange() throws Exception {
        Path file = specFile("spec.edn", BODY_EDN);
        Preferences preferences = new Preferences();
        preferences.setProperty(ClojureIndentPreferences.KEY, file.toString());
        ClojureIndentPreferences holder = new ClojureIndentPreferences(preferences);
        Files.writeString(file, ALIGN_EDN);
        assertEquals(2, indentation(holder.current()));
        preferences.firePreferencesChanged();
        assertEquals(10, indentation(holder.current()));
        assertNull(holder.diagnostic());
    }

    @Test
    void invalidSchemaKeepsLastValidSpec() throws Exception {
        Path file = specFile("spec.edn", ALIGN_EDN);
        Preferences preferences = new Preferences();
        preferences.setProperty(ClojureIndentPreferences.KEY, file.toString());
        ClojureIndentPreferences holder = new ClojureIndentPreferences(preferences);
        Files.writeString(file, BAD_EDN);
        preferences.firePreferencesChanged();
        assertEquals(10, indentation(holder.current()));
        assertNotNull(holder.diagnostic());
    }

    @Test
    void nonexistentPathKeepsLastValidSpec() throws Exception {
        Preferences preferences = new Preferences();
        preferences.setProperty(ClojureIndentPreferences.KEY, specFile("spec.edn", ALIGN_EDN).toString());
        ClojureIndentPreferences holder = new ClojureIndentPreferences(preferences);
        preferences.setProperty(ClojureIndentPreferences.KEY, directory.resolve("gone.edn").toString());
        preferences.firePreferencesChanged();
        assertEquals(10, indentation(holder.current()));
        assertNotNull(holder.diagnostic());
    }

    @Test
    void repairedFileClearsTheDiagnostic() throws Exception {
        Path file = specFile("spec.edn", ALIGN_EDN);
        Preferences preferences = new Preferences();
        preferences.setProperty(ClojureIndentPreferences.KEY, file.toString());
        ClojureIndentPreferences holder = new ClojureIndentPreferences(preferences);
        Files.writeString(file, BAD_EDN);
        preferences.firePreferencesChanged();
        assertNotNull(holder.diagnostic());
        Files.writeString(file, BLOCK_EDN);
        preferences.firePreferencesChanged();
        assertEquals(2, indentation(holder.current()));
        assertNull(holder.diagnostic());
    }

    @Test
    void removedPathResetsToDefaults() throws Exception {
        Preferences preferences = new Preferences();
        preferences.setProperty(ClojureIndentPreferences.KEY, specFile("spec.edn", BODY_EDN).toString());
        ClojureIndentPreferences holder = new ClojureIndentPreferences(preferences);
        preferences.removeProperty(ClojureIndentPreferences.KEY);
        preferences.firePreferencesChanged();
        assertEquals(10, indentation(holder.current()));
        assertNull(holder.diagnostic());
    }

    @Test
    void blankPathResetsToDefaults() throws Exception {
        Preferences preferences = new Preferences();
        preferences.setProperty(ClojureIndentPreferences.KEY, specFile("spec.edn", BODY_EDN).toString());
        ClojureIndentPreferences holder = new ClojureIndentPreferences(preferences);
        preferences.setProperty(ClojureIndentPreferences.KEY, "   ");
        preferences.firePreferencesChanged();
        assertEquals(10, indentation(holder.current()));
        assertNull(holder.diagnostic());
    }

    @Test
    void deepSchemaKeyKeepsLastValidSpecWithoutStackOverflow() throws Exception {
        Path file = specFile("spec.edn", ALIGN_EDN);
        Preferences preferences = new Preferences();
        preferences.setProperty(ClojureIndentPreferences.KEY, file.toString());
        ClojureIndentPreferences holder = new ClojureIndentPreferences(preferences);
        String deep = "[".repeat(6000) + "]".repeat(6000);
        Files.writeString(file, "{" + deep + " 1 :extra-indents {}}");
        preferences.firePreferencesChanged();
        assertEquals(10, indentation(holder.current()));
        assertNotNull(holder.diagnostic());
    }

    @Test
    void deepTaggedSpecKeepsLastValidSpecAndLaterListeners() throws Exception {
        Path file = specFile("spec.edn", BODY_EDN);
        Preferences preferences = new Preferences();
        preferences.setProperty(ClojureIndentPreferences.KEY, file.toString());
        ClojureIndentPreferences holder = new ClojureIndentPreferences(preferences);
        assertEquals(2, indentation(holder.current()));
        String tags = "#uuid ".repeat(12000);
        Files.writeString(file, "{:extra-indents {" + tags + "f [[:default]]}}");
        AtomicBoolean laterListenerRan = new AtomicBoolean();
        preferences.addPreferencesChangeListener(() -> laterListenerRan.set(true));
        preferences.firePreferencesChanged();
        assertEquals(2, indentation(holder.current()));
        assertNotNull(holder.diagnostic());
        assertTrue(laterListenerRan.get());
    }

}
