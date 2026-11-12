package jmri.jmrit.railops.fields;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.List;

import jmri.jmrit.operations.rollingstock.RollingStock;
import jmri.jmrit.railops.api.model.SyncRequests;

/**
 * A SHA-256 over an item's synced JMRI values, used to pair a renumber made while the add-on
 * was off (one item gone, one new item with the same fingerprint).
 * <p>
 * Road and number are left out because a renumber changes them; the comment is left out
 * because whether it syncs is a setting. Values are the normalized JMRI values in field order,
 * one {@code name=value} line each.
 */
public final class Fingerprint {

    private Fingerprint() {
    }

    /**
     * @param <J>    the JMRI item type
     * @param item   a JMRI car or engine
     * @param fields the item's field specs
     * @return 64 lower-case hex digits
     */
    public static <J extends RollingStock> String of(J item, List<? extends FieldSpec<J, ?, ? extends SyncRequests.UpsertRow>> fields) {
        StringBuilder sb = new StringBuilder();
        for (FieldSpec<J, ?, ?> f : fields) {
            if (f.isIdentity() || f.isComment()) {
                continue;
            }
            String v = f.readJmri(item);
            sb.append(f.getName()).append('=').append(v == null ? "" : v).append('\n');
        }
        return sha256(sb.toString());
    }

    static String sha256(String s) {
        try {
            byte[] hash = MessageDigest.getInstance("SHA-256").digest(s.getBytes(StandardCharsets.UTF_8)); // NOI18N
            StringBuilder hex = new StringBuilder(hash.length * 2);
            for (byte b : hash) {
                hex.append(String.format("%02x", b)); // NOI18N
            }
            return hex.toString();
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 is required by every Java runtime", e);
        }
    }
}
