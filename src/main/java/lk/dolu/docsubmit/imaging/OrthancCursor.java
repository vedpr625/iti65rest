package lk.dolu.docsubmit.imaging;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.OffsetDateTime;

/**
 * JPA entity whose sole purpose is to let {@code ddl-auto: update} create the
 * {@code orthanc_cursor} table on first startup. All actual reads and writes go
 * through {@link OrthancCursorRepository} via JdbcTemplate (cheaper than JPA
 * for a single-row counter written every 30 s).
 */
@Entity
@Table(name = "orthanc_cursor")
public class OrthancCursor {

    @Id
    @Column(length = 32, nullable = false)
    private String id;

    @Column(nullable = false)
    private long seq;

    @Column(name = "updated_at")
    private OffsetDateTime updatedAt;

    protected OrthancCursor() {}

    public String getId() { return id; }
    public long getSeq() { return seq; }
    public OffsetDateTime getUpdatedAt() { return updatedAt; }
}
