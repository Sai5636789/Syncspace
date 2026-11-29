package com.syncspace.documents;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.UUID;

public interface DocumentRepository extends JpaRepository<Document, UUID> {

    List<Document> findByWorkspaceIdOrderByUpdatedAtDesc(UUID workspaceId);

    long countByWorkspaceId(UUID workspaceId);

    /** Documents touched in the given window — the "active documents" metric. */
    long countByWorkspaceIdAndUpdatedAtAfter(UUID workspaceId, java.time.Instant since);
}
