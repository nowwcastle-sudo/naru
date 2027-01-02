package io.github.nowwcastle.naru;

import android.content.ContentResolver;
import android.content.Context;
import android.content.UriPermission;
import android.database.Cursor;
import android.net.Uri;
import android.provider.DocumentsContract;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Pure SAF (Storage Access Framework) audio collector.
 * Recursively enumerates a user-selected document tree without MANAGE_EXTERNAL_STORAGE,
 * registering new files (mtime >= audio_since_ms and stable across 2 scans >= 60s) into OutboxStore.
 */
public final class SafAudioCollector {

    private static final int MAX_DEPTH = 8;
    private static final int MAX_DIRS = 200;
    private static final int MAX_ENTRIES = 512;
    private static final int MAX_STABLE_CACHE = 512;
    private static final long SECOND_SCAN_DELAY_MS = 10_000L;
    private static final ConcurrentHashMap<String, long[]> SEEN_SNAPSHOT =
            new ConcurrentHashMap<String, long[]>();

    private static final String[] CHILD_PROJECTION = new String[]{
            DocumentsContract.Document.COLUMN_DOCUMENT_ID,
            DocumentsContract.Document.COLUMN_DISPLAY_NAME,
            DocumentsContract.Document.COLUMN_MIME_TYPE,
            DocumentsContract.Document.COLUMN_SIZE,
            DocumentsContract.Document.COLUMN_LAST_MODIFIED
    };

    private static final String[] DOC_PROJECTION = new String[]{
            DocumentsContract.Document.COLUMN_DISPLAY_NAME,
            DocumentsContract.Document.COLUMN_SIZE,
            DocumentsContract.Document.COLUMN_LAST_MODIFIED
    };

    private SafAudioCollector() {}

    public static final class DocMeta {
        public final String displayName;
        public final long size;
        public final long mtimeMs;

        public DocMeta(String displayName, long size, long mtimeMs) {
            this.displayName = displayName;
            this.size = size;
            this.mtimeMs = mtimeMs;
        }
    }

    public static final class ScanResult {
        public final int registered;
        public final long nextStableAtMs;

        public ScanResult(int registered, long nextStableAtMs) {
            this.registered = registered;
            this.nextStableAtMs = nextStableAtMs;
        }
    }

    private static final class DirNode {
        final String docId;
        final String relDir;
        final int depth;

        DirNode(String docId, String relDir, int depth) {
            this.docId = docId;
            this.relDir = relDir;
            this.depth = depth;
        }
    }

    public static boolean hasPersistedSafPermission(Context c) {
        return c != null && hasPersistedSafPermission(c, Config.safTreeUri(c));
    }

    public static boolean hasPersistedSafPermission(Context c, String treeUriStr) {
        if (c == null || treeUriStr == null || treeUriStr.trim().isEmpty()) {
            return false;
        }
        try {
            List<UriPermission> perms =
                    c.getApplicationContext().getContentResolver().getPersistedUriPermissions();
            if (perms == null) {
                return false;
            }
            String target = treeUriStr.trim();
            for (UriPermission p : perms) {
                if (p != null && p.isReadPermission() && p.getUri() != null
                        && target.equals(p.getUri().toString())) {
                    return true;
                }
            }
        } catch (Exception ignored) {
            return false;
        }
        return false;
    }

    public static ScanResult scan(Context c) {
        if (!Config.enabled(c) || !Config.audioEnabled(c)) {
            return new ScanResult(0, -1L);
        }
        String treeStr = Config.safTreeUri(c);
        if (treeStr == null || treeStr.isEmpty() || !hasPersistedSafPermission(c, treeStr)) {
            return new ScanResult(0, -1L);
        }

        Uri treeUri;
        String rootDocId;
        try {
            treeUri = Uri.parse(treeStr);
            rootDocId = DocumentsContract.getTreeDocumentId(treeUri);
        } catch (Exception e) {
            return new ScanResult(0, -1L);
        }

        ContentResolver cr = c.getApplicationContext().getContentResolver();
        long audioSinceMs = Config.audioSinceMs(c);
        long now = System.currentTimeMillis();

        List<OutboxStore.AudioCandidate> candidates = new ArrayList<OutboxStore.AudioCandidate>();
        long nextStableAtMs = -1L;

        ArrayDeque<DirNode> queue = new ArrayDeque<DirNode>();
        queue.add(new DirNode(rootDocId, "", 0));
        int visitedDirs = 0;
        int visitedEntries = 0;

        while (!queue.isEmpty() && visitedDirs < MAX_DIRS && visitedEntries < MAX_ENTRIES) {
            DirNode dir = queue.removeFirst();
            visitedDirs++;
            Uri childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, dir.docId);
            Cursor cursor = null;
            try {
                cursor = cr.query(childrenUri, CHILD_PROJECTION, null, null, null);
                if (cursor == null) {
                    continue;
                }
                while (cursor.moveToNext() && visitedEntries < MAX_ENTRIES) {
                    visitedEntries++;
                    String childId = cursor.getString(0);
                    String name = cursor.getString(1);
                    String mime = cursor.getString(2);
                    long size = cursor.isNull(3) ? 0L : cursor.getLong(3);
                    long rawMtime = cursor.isNull(4) ? 0L : cursor.getLong(4);
                    long mtimeMs = rawMtime > 0L ? EventRules.timestamp(rawMtime, 0L) : 0L;

                    if (childId == null || name == null || name.isEmpty() || name.startsWith(".")) {
                        continue;
                    }
                    String relPath = dir.relDir.isEmpty() ? name : dir.relDir + "/" + name;
                    if (DocumentsContract.Document.MIME_TYPE_DIR.equals(mime)) {
                        if (dir.depth + 1 < MAX_DEPTH) {
                            queue.add(new DirNode(childId, relPath, dir.depth + 1));
                        }
                        continue;
                    }

                    if (!DriveRules.isEligibleAudio(relPath, size)) {
                        continue;
                    }
                    if (audioSinceMs > 0L && mtimeMs > 0L && mtimeMs < audioSinceMs) {
                        continue;
                    }
                    long ageMs = now - mtimeMs;
                    if (mtimeMs <= 0L || ageMs < EventRules.STABLE_AGE_MS) {
                        if (mtimeMs > 0L) {
                            long readyAt = mtimeMs + EventRules.STABLE_AGE_MS;
                            if (nextStableAtMs < 0L || readyAt < nextStableAtMs) {
                                nextStableAtMs = readyAt;
                            }
                        }
                        continue;
                    }

                    Uri docUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, childId);
                    String uriStr = docUri.toString();
                    long[] prev = SEEN_SNAPSHOT.get(uriStr);
                    if (prev == null || prev[0] != size || prev[1] != mtimeMs) {
                        if (SEEN_SNAPSHOT.size() >= MAX_STABLE_CACHE) {
                            SEEN_SNAPSHOT.clear();
                        }
                        SEEN_SNAPSHOT.put(uriStr, new long[]{size, mtimeMs});
                        long recheckAt = now + SECOND_SCAN_DELAY_MS;
                        if (nextStableAtMs < 0L || recheckAt < nextStableAtMs) {
                            nextStableAtMs = recheckAt;
                        }
                        continue;
                    }
                    String month = DriveRules.monthKey(mtimeMs);
                    candidates.add(new OutboxStore.AudioCandidate(
                            uriStr, relPath, size, mtimeMs, month));
                }
            } catch (SecurityException ignored) {
                break;
            } catch (Exception ignored) {
                // Continue scanning remaining directories.
            } finally {
                if (cursor != null) {
                    cursor.close();
                }
            }
        }

        int added = candidates.isEmpty() ? 0 : OutboxStore.get(c).registerAudioUploads(candidates);
        return new ScanResult(added, nextStableAtMs);
    }

    public static DocMeta queryDocMeta(Context c, Uri docUri) {
        if (docUri == null) {
            return null;
        }
        Cursor cursor = null;
        try {
            cursor = c.getApplicationContext().getContentResolver()
                    .query(docUri, DOC_PROJECTION, null, null, null);
            if (cursor != null && cursor.moveToFirst()) {
                String name = cursor.getString(0);
                long size = cursor.isNull(1) ? 0L : cursor.getLong(1);
                long rawMtime = cursor.isNull(2) ? 0L : cursor.getLong(2);
                long mtimeMs = rawMtime > 0L ? EventRules.timestamp(rawMtime, 0L) : 0L;
                return new DocMeta(name == null ? "" : name, size, mtimeMs);
            }
        } catch (Exception ignored) {
            return null;
        } finally {
            if (cursor != null) {
                cursor.close();
            }
        }
        return null;
    }

    public static String extractTreeLabel(Context c, Uri treeUri) {
        if (treeUri == null) {
            return "";
        }
        try {
            String docId = DocumentsContract.getTreeDocumentId(treeUri);
            Uri rootDocUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, docId);
            DocMeta meta = queryDocMeta(c, rootDocUri);
            if (meta != null && meta.displayName != null && !meta.displayName.isEmpty()) {
                return meta.displayName;
            }
            return docId != null ? docId : treeUri.toString();
        } catch (Exception e) {
            return treeUri.toString();
        }
    }
}
