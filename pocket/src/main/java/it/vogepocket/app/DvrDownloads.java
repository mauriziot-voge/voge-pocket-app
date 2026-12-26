// SPDX-License-Identifier: AGPL-3.0-or-later
package it.vogepocket.app;

import android.content.ContentResolver;
import android.content.ContentValues;
import android.net.Uri;
import android.os.Environment;
import android.provider.MediaStore;

import java.io.IOException;
import java.io.OutputStream;

final class DvrDownloads {
    interface Writer {
        void write(OutputStream output) throws IOException;
    }

    static Uri save(ContentResolver resolver, String name, Writer writer) throws IOException {
        return save(resolver, name, "video/mp4", "", writer);
    }

    /** [folder] inside Download/Plancia, or "". */
    static Uri save(ContentResolver resolver, String name, String mime, String folder, Writer writer) throws IOException {
        ContentValues metadata = new ContentValues();
        metadata.put(MediaStore.MediaColumns.DISPLAY_NAME, name);
        metadata.put(MediaStore.MediaColumns.MIME_TYPE, mime);
        metadata.put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/Plancia" + (folder.isEmpty() ? "" : "/" + folder));
        metadata.put(MediaStore.MediaColumns.IS_PENDING, 1);
        Uri file = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, metadata);
        if (file == null) throw new IOException("Android non riesce a preparare il salvataggio.");
        boolean saved = false;
        try {
            try (OutputStream output = resolver.openOutputStream(file, "w")) {
                if (output == null) throw new IOException("Impossibile scrivere il filmato.");
                writer.write(output);
            }
            CameraDvr.checkCancelled();
            ContentValues ready = new ContentValues();
            ready.put(MediaStore.MediaColumns.IS_PENDING, 0);
            if (resolver.update(file, ready, null, null) != 1) throw new IOException("Salvataggio non confermato.");
            saved = true;
            return file;
        } finally {
            if (!saved) resolver.delete(file, null, null);
        }
    }
}
