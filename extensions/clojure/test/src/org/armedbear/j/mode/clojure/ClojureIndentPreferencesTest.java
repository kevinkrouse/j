package org.armedbear.j.mode.clojure;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.atomic.AtomicBoolean;
import org.armedbear.j.Preferences;
import org.armedbear.j.mode.clojure.ClojureIndentSpec.Kind;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

public class ClojureIndentPreferencesTest {
    private static final String BODY_EDN = "{:version 1 :rules {my.app/f {:kind :body}}}";
    private static final String ALIGN_EDN = "{:version 1 :rules {my.app/f {:kind :align}}}";
    private static final String BLOCK_EDN = "{:version 1 :rules {my.app/f {:kind :block :leading 2}}}";
    private static final String BAD_EDN = "{:version 1 :rules {f {:kind :widget}}}";

    @TempDir
    Path directory;

    private Path specFile(String name, String content) throws Exception {
        Path file = directory.resolve(name);
        Files.writeString(file, content);
        return file;
    }

    private static Kind kindOf(ClojureIndentSpec spec) {
        return spec.resolve("my.app/f", null, false).kind();
    }

    @Test
    void constructionLoadsTheConfiguredSpec() throws Exception {
        Preferences preferences = new Preferences();
        preferences.setProperty(ClojureIndentPreferences.KEY, specFile("body.edn", BODY_EDN).toString());
        ClojureIndentPreferences holder = new ClojureIndentPreferences(preferences);
        assertEquals(Kind.BODY, kindOf(holder.current()));
        assertNull(holder.diagnostic());
    }

    @Test
    void overwrittenFileIsInvisibleUntilPreferencesChange() throws Exception {
        Path file = specFile("spec.edn", BODY_EDN);
        Preferences preferences = new Preferences();
        preferences.setProperty(ClojureIndentPreferences.KEY, file.toString());
        ClojureIndentPreferences holder = new ClojureIndentPreferences(preferences);
        Files.writeString(file, ALIGN_EDN);
        assertEquals(Kind.BODY, kindOf(holder.current()));
        preferences.firePreferencesChanged();
        assertEquals(Kind.ALIGN, kindOf(holder.current()));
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
        assertEquals(Kind.ALIGN, kindOf(holder.current()));
        assertNotNull(holder.diagnostic());
    }

    @Test
    void nonexistentPathKeepsLastValidSpec() throws Exception {
        Preferences preferences = new Preferences();
        preferences.setProperty(ClojureIndentPreferences.KEY, specFile("spec.edn", ALIGN_EDN).toString());
        ClojureIndentPreferences holder = new ClojureIndentPreferences(preferences);
        preferences.setProperty(ClojureIndentPreferences.KEY, directory.resolve("gone.edn").toString());
        preferences.firePreferencesChanged();
        assertEquals(Kind.ALIGN, kindOf(holder.current()));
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
        assertEquals(Kind.BLOCK, kindOf(holder.current()));
        assertEquals(2, holder.current().resolve("my.app/f", null, false).leading());
        assertNull(holder.diagnostic());
    }

    @Test
    void removedPathResetsToDefaults() throws Exception {
        Preferences preferences = new Preferences();
        preferences.setProperty(ClojureIndentPreferences.KEY, specFile("spec.edn", BODY_EDN).toString());
        ClojureIndentPreferences holder = new ClojureIndentPreferences(preferences);
        preferences.removeProperty(ClojureIndentPreferences.KEY);
        preferences.firePreferencesChanged();
        assertEquals(Kind.ALIGN, kindOf(holder.current()));
        assertEquals(Kind.BLOCK, holder.current().resolve("when", null, true).kind());
        assertNull(holder.diagnostic());
    }

    @Test
    void blankPathResetsToDefaults() throws Exception {
        Preferences preferences = new Preferences();
        preferences.setProperty(ClojureIndentPreferences.KEY, specFile("spec.edn", BODY_EDN).toString());
        ClojureIndentPreferences holder = new ClojureIndentPreferences(preferences);
        preferences.setProperty(ClojureIndentPreferences.KEY, "   ");
        preferences.firePreferencesChanged();
        assertEquals(Kind.ALIGN, kindOf(holder.current()));
        assertNull(holder.diagnostic());
    }

    @Test
    void deepSchemaKeyKeepsLastValidSpecWithoutStackOverflow() throws Exception {
        Path file = specFile("spec.edn", ALIGN_EDN);
        Preferences preferences = new Preferences();
        preferences.setProperty(ClojureIndentPreferences.KEY, file.toString());
        ClojureIndentPreferences holder = new ClojureIndentPreferences(preferences);
        String deep = "[".repeat(6000) + "]".repeat(6000);
        Files.writeString(file, "{" + deep + " 1 :version 1 :rules {}}");
        preferences.firePreferencesChanged();
        assertEquals(Kind.ALIGN, kindOf(holder.current()));
        assertNotNull(holder.diagnostic());
    }

    @Test
    void deepTaggedSpecKeepsLastValidSpecAndLaterListeners() throws Exception {
        Path file = specFile("spec.edn", BODY_EDN);
        Preferences preferences = new Preferences();
        preferences.setProperty(ClojureIndentPreferences.KEY, file.toString());
        ClojureIndentPreferences holder = new ClojureIndentPreferences(preferences);
        assertEquals(Kind.BODY, kindOf(holder.current()));
        String tags = "#uuid ".repeat(12000);
        Files.writeString(file, "{:version 1 :rules {" + tags + "f {:kind :align}}}");
        AtomicBoolean laterListenerRan = new AtomicBoolean();
        preferences.addPreferencesChangeListener(() -> laterListenerRan.set(true));
        preferences.firePreferencesChanged();
        assertEquals(Kind.BODY, kindOf(holder.current()));
        assertNotNull(holder.diagnostic());
        assertTrue(laterListenerRan.get());
    }

}
