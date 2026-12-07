package lk.dolu.docsubmit.imaging;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

/**
 * Persists the Orthanc /changes cursor so that a process restart resumes
 * from where it left off instead of replaying all studies from the beginning.
 *
 * Uses a single-row {@code orthanc_cursor} table (created by JPA ddl-auto on
 * the {@link OrthancCursor} entity). Plain JdbcTemplate keeps this thin —
 * no JPA overhead for one integer written every 30 s.
 *
 * Same pattern as record-locator-b6's OrthancCursorRepository, adapted for
 * the iti65rest adapter's H2 schema.
 */
@Repository
public class OrthancCursorRepository {

    private static final String CURSOR_ID = "default";

    private final JdbcTemplate jdbc;

    public OrthancCursorRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    /**
     * Returns the last persisted sequence number, or 0 if none exists.
     * Narrowing the catch to EmptyResultDataAccessException means programming
     * errors (bad SQL, misconfigured datasource) bubble up normally.
     */
    public long load() {
        try {
            Long seq = jdbc.queryForObject(
                    "SELECT seq FROM orthanc_cursor WHERE id = ?",
                    Long.class, CURSOR_ID);
            return seq != null ? seq : 0L;
        } catch (org.springframework.dao.EmptyResultDataAccessException e) {
            return 0L;
        }
    }

    /**
     * Upserts the cursor. Portable across H2 and PostgreSQL via try-UPDATE-then-INSERT.
     */
    public void save(long seq) {
        int updated = jdbc.update(
                "UPDATE orthanc_cursor SET seq = ?, updated_at = now() WHERE id = ?",
                seq, CURSOR_ID);
        if (updated == 0) {
            try {
                jdbc.update(
                        "INSERT INTO orthanc_cursor (id, seq, updated_at) VALUES (?, ?, now())",
                        CURSOR_ID, seq);
            } catch (org.springframework.dao.DataIntegrityViolationException ignored) {
                // Another thread inserted first; next UPDATE wins.
            }
        }
    }
}
