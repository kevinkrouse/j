/*
 * BackupPruneTest.java
 *
 * Copyright (C) 2026 Kevin Krouse
 *
 * This program is free software; you can redistribute it and/or
 * modify it under the terms of the GNU General Public License
 * as published by the Free Software Foundation; either version 2
 * of the License, or (at your option) any later version.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with this program; if not, write to the Free Software
 * Foundation, Inc., 59 Temple Place - Suite 330, Boston, MA  02111-1307, USA.
 */

package org.armedbear.j.util;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.util.Arrays;
import org.armedbear.j.Editor;
import org.armedbear.j.File;
import org.armedbear.j.Preferences;
import org.armedbear.j.Property;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** Utilities.pruneBackups, driven through the backupDirectory and
 *  backupExpirationDays properties. */
public class BackupPruneTest {
    private Path dir;

    @BeforeEach
    public void createBackupDir() throws IOException {
        dir = Files.createTempDirectory("j-backup-prune");
        Editor.preferences().setProperty(Property.BACKUP_DIRECTORY, dir.toString());
    }

    @AfterEach
    public void restoreProperties() {
        Preferences preferences = Editor.preferences();
        preferences.removeProperty(Property.BACKUP_DIRECTORY.key());
        preferences.removeProperty(Property.BACKUP_EXPIRATION_DAYS.key());
        if (dir != null) {
            String[] names = dir.toFile().list();
            if (names != null)
                Arrays.stream(names).map(name -> dir.resolve(name).toFile()).forEach(java.io.File::delete);
            dir.toFile().delete();
        }
    }

    private File backup(String name, int ageDays) throws IOException {
        Path p = dir.resolve(name);
        Files.writeString(p, "contents of " + name);
        Files.setLastModifiedTime(p, FileTime.fromMillis(System.currentTimeMillis() - ageDays * 24 * 60 * 60 * 1000L));
        return File.getInstance(p.toString());
    }

    @Test
    public void backupsOlderThanTheExpirationAreDeleted() throws IOException {
        backup("old.txt", 31);
        backup("fresh.txt", 29);
        Editor.preferences().setProperty(Property.BACKUP_EXPIRATION_DAYS, 30);

        assertEquals(1, Utilities.pruneBackups());

        assertFalse(Files.exists(dir.resolve("old.txt")), "a 31 day old backup is past 30 days");
        assertTrue(Files.exists(dir.resolve("fresh.txt")), "a 29 day old backup is inside 30 days");
    }

    @Test
    public void zeroDaysNeverDeletes() throws IOException {
        backup("ancient.txt", 3650);
        Editor.preferences().setProperty(Property.BACKUP_EXPIRATION_DAYS, 0);

        assertEquals(0, Utilities.pruneBackups());

        assertTrue(Files.exists(dir.resolve("ancient.txt")));
    }

    @Test
    public void thePrunerUsesTheBackupDirectoryProperty() throws IOException {
        // The property points at dir, so a file elsewhere is untouched.
        Path elsewhere = Files.createTempDirectory("j-backup-prune-other");
        Path outside = elsewhere.resolve("outside.txt");
        Files.writeString(outside, "x");
        Files.setLastModifiedTime(outside, FileTime.fromMillis(0));
        Editor.preferences().setProperty(Property.BACKUP_EXPIRATION_DAYS, 1);

        Utilities.pruneBackups();

        assertTrue(Files.exists(outside), "the pruner only cleans the backup directory");
        Files.delete(outside);
        elsewhere.toFile().delete();
    }
}
