package backend.kafka.workers;

import backend.configurations.search.SearchIndexSettings;
import backend.documents.BundleDocument;
import backend.documents.ProductDocument;
import backend.models.core.IndexVersion;
import backend.repositories.IndexVersionRepository;
import co.elastic.clients.elasticsearch.ElasticsearchClient;
import co.elastic.clients.elasticsearch.indices.UpdateAliasesRequest;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.elasticsearch.core.ElasticsearchOperations;
import org.springframework.data.elasticsearch.core.IndexOperations;
import org.springframework.data.elasticsearch.core.document.Document;
import org.springframework.data.elasticsearch.core.mapping.IndexCoordinates;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Manages versioned Elasticsearch index aliases.
 *
 * Each logical index (e.g. "products") maps to a physical index ("products_v1", "products_v2", …)
 * via an ES alias. This enables zero-downtime mapping changes: create a new versioned index,
 * reindex data into it, then atomically swap the alias.
 *
 * The current version is tracked in the {@code index_versions} DB table so the application
 * can validate that ES and DB state are consistent on startup.
 *
 * Every physical index this class creates gets the field mapping generated from its document class
 * before any document is written, so a rollover produces correctly typed fields (keyword, date,
 * multi-fields such as {@code name.sort}) rather than whatever dynamic mapping infers.
 */
@Component
public class IndexVersionManager {

    private static final Logger log = LoggerFactory.getLogger(IndexVersionManager.class);

    @Value("${app.elasticsearch.versioning.enabled:true}")
    private boolean enabled;

    /** Logical index (alias) → the document class whose annotations define its field mapping. */
    private static final Map<String, Class<?>> DOCUMENT_TYPES = Map.of(
            "products", ProductDocument.class,
            "bundles",  BundleDocument.class);

    /** alias → physical index currently being rebuilt by a rollover on this instance. */
    private final Map<String, String> pendingIndices = new ConcurrentHashMap<>();

    private final ElasticsearchClient esClient;
    private final IndexVersionRepository versionRepository;
    private final SearchIndexSettings searchIndexSettings;
    private final ElasticsearchOperations elasticsearchOperations;

    public IndexVersionManager(ElasticsearchClient esClient, IndexVersionRepository versionRepository,
                                SearchIndexSettings searchIndexSettings,
                                ElasticsearchOperations elasticsearchOperations) {
        this.esClient = esClient;
        this.versionRepository = versionRepository;
        this.searchIndexSettings = searchIndexSettings;
        this.elasticsearchOperations = elasticsearchOperations;
    }

    /**
     * Called on startup: adds what the current document mapping has and the live index (alias or
     * concrete index) lacks — new top-level fields, and new multi-fields on existing fields such as
     * {@code name.sort}. Existing documents gain values for them when they are next written, e.g. by
     * {@code POST /admin/search/reindex}.
     *
     * <p>Only the delta is sent, one field per request. Re-sending the whole document mapping would
     * also restate every existing field, and Elasticsearch rejects the entire request if any one of
     * them differs from the live definition (a date {@code format}, a dynamically inferred type), so
     * a single legacy field would block every addition. A field that still conflicts is skipped with
     * a warning; the reindex endpoint's rollover migrates to a freshly mapped index.
     */
    public void applyCurrentMapping(String alias) {
        Class<?> documentType = DOCUMENT_TYPES.get(alias);
        if (documentType == null) return;
        Map<String, Object> missing;
        IndexOperations live;
        try {
            live = elasticsearchOperations.indexOps(IndexCoordinates.of(alias));
            if (!live.exists()) return;
            missing = missingProperties(
                    properties(live.getMapping()),
                    properties(elasticsearchOperations.indexOps(documentType).createMapping()));
        } catch (Exception e) {
            log.warn("[INDEX VERSION] Could not read the mapping of '{}': {}", alias, e.getMessage());
            return;
        }
        for (Map.Entry<String, Object> field : missing.entrySet()) {
            try {
                Document delta = Document.create();
                delta.put("properties", Map.of(field.getKey(), field.getValue()));
                live.putMapping(delta);
                log.info("[INDEX VERSION] Added mapping for '{}' to '{}'", field.getKey(), alias);
            } catch (Exception e) {
                log.warn("[INDEX VERSION] Could not add mapping for '{}' to '{}' — run POST /admin/search/reindex "
                        + "to roll over to a correctly mapped index: {}", field.getKey(), alias, e.getMessage());
            }
        }
    }

    /**
     * Fields of {@code wanted} absent from {@code current}, plus fields present in both whose wanted
     * definition declares multi-fields ({@code fields}) the current one lacks. For the latter the
     * wanted definition is returned; Elasticsearch merges the new sub-fields into the existing field.
     */
    static Map<String, Object> missingProperties(Map<String, Object> current, Map<String, Object> wanted) {
        Map<String, Object> missing = new LinkedHashMap<>();
        wanted.forEach((name, definition) -> {
            Object existing = current.get(name);
            if (existing == null) {
                missing.put(name, definition);
            } else if (!asMap(existing).isEmpty()
                    && !asMap(asMap(existing).get("fields")).keySet()
                            .containsAll(asMap(asMap(definition).get("fields")).keySet())) {
                missing.put(name, definition);
            }
        });
        return missing;
    }

    private static Map<String, Object> properties(Map<String, Object> mapping) {
        return mapping == null ? Map.of() : asMap(mapping.get("properties"));
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> asMap(Object value) {
        return value instanceof Map<?, ?> map ? (Map<String, Object>) map : Map.of();
    }

    private void putMapping(String indexName, Class<?> documentType) {
        var mapping = elasticsearchOperations.indexOps(documentType).createMapping();
        elasticsearchOperations.indexOps(IndexCoordinates.of(indexName)).putMapping(mapping);
    }

    /** Applies the alias's document mapping to a newly created, still empty, physical index. */
    private void mapNewIndex(String alias, String indexName) {
        Class<?> documentType = DOCUMENT_TYPES.get(alias);
        if (documentType != null) putMapping(indexName, documentType);
    }

    /**
     * Called on startup: ensures the physical index and alias exist.
     * If neither exists, creates {@code {alias}_v1} and points the alias to it.
     * If the alias already exists in ES, verifies the DB record is consistent.
     */
    @Transactional
    public void ensureIndexExists(String alias) {
        if (!enabled) return;
        try {
            boolean aliasExists = esClient.indices().existsAlias(a -> a.name(alias)).value();
            if (!aliasExists) {
                String indexName = alias + "_v1";
                esClient.indices().create(c -> c
                        .index(indexName)
                        .settings(searchIndexSettings.buildSettings()));
                mapNewIndex(alias, indexName);
                esClient.indices().putAlias(a -> a.index(indexName).name(alias));
                saveVersion(alias, 1, indexName);
                log.info("[INDEX VERSION] Created index '{}' with alias '{}'", indexName, alias);
            } else {
                versionRepository.findById(alias).ifPresentOrElse(
                        v -> log.info("[INDEX VERSION] Alias '{}' → '{}' (v{})", alias, v.getIndexName(), v.getVersion()),
                        () -> log.warn("[INDEX VERSION] Alias '{}' exists in ES but has no DB record — run rolloverIndex to reconcile", alias)
                );
            }
        } catch (Exception e) {
            log.warn("[INDEX VERSION] ensureIndexExists for '{}' failed: {}", alias, e.getMessage());
        }
    }

    public boolean isEnabled() {
        return enabled;
    }

    /**
     * Copy-based rollover for indexes that have no PostgreSQL rebuild path ({@code reviews},
     * {@code reports}): creates the next versioned index, copies the current one with
     * {@code _reindex}, swaps the alias and deletes the old index. Products and bundles use the
     * rebuild flow ({@link #beginRollover}) instead, which drops stale documents and keeps writes
     * made during the rollover.
     */
    @Transactional
    public void rolloverIndex(String alias) {
        if (!enabled) {
            log.warn("[INDEX VERSION] Versioning is disabled — rolloverIndex skipped for '{}'", alias);
            return;
        }
        try {
            IndexVersion current = versionRepository.findById(alias).orElse(null);
            int newVersion = current != null ? current.getVersion() + 1 : 2;
            String oldIndexName = current != null ? current.getIndexName() : (alias + "_v1");
            String newIndexName = alias + "_v" + newVersion;

            log.info("[INDEX VERSION] Rolling over '{}': {} → {}", alias, oldIndexName, newIndexName);

            esClient.indices().create(c -> c
                    .index(newIndexName)
                    .settings(searchIndexSettings.buildSettings()));
            // Map before copying documents in, so reindexed fields get the declared types.
            mapNewIndex(alias, newIndexName);

            esClient.reindex(r -> r
                    .source(s -> s.index(oldIndexName))
                    .dest(d -> d.index(newIndexName)));

            esClient.indices().updateAliases(UpdateAliasesRequest.of(u -> u
                    .actions(a -> a.remove(rem -> rem.index(oldIndexName).alias(alias)))
                    .actions(a -> a.add(add -> add.index(newIndexName).alias(alias)))));

            esClient.indices().delete(d -> d.index(oldIndexName));

            saveVersion(alias, newVersion, newIndexName);
            log.info("[INDEX VERSION] Rollover complete for '{}' — now on {}", alias, newIndexName);
        } catch (Exception e) {
            log.error("[INDEX VERSION] Rollover failed for '{}': {}", alias, e.getMessage());
            throw new RuntimeException("Index rollover failed for alias '" + alias + "'", e);
        }
    }

    /** A rollover in progress: documents are being rebuilt into {@code newIndex}. */
    public record Rollover(String alias, String oldIndex, String newIndex, int newVersion) {}

    /**
     * Step 1 of a rollover: creates the next versioned index (settings + mapping, still empty) and
     * registers it as the alias's <em>pending</em> index, so every incremental write from now on is
     * mirrored into it ({@link #mirrorSave}/{@link #mirrorDelete}). The caller then rebuilds the
     * documents from PostgreSQL and calls {@link #completeRollover} or {@link #abandonRollover}.
     *
     * <p>Unlike a copy of the old index ({@code _reindex}), rebuilding from PostgreSQL drops
     * documents for rows that no longer exist, so stale entries never carry forward.
     */
    public Rollover beginRollover(String alias) {
        if (!enabled) throw new IllegalStateException("Index versioning is disabled");
        if (pendingIndices.containsKey(alias)) {
            throw new IllegalStateException("A rollover of '" + alias + "' is already in progress");
        }
        try {
            IndexVersion current = versionRepository.findById(alias).orElse(null);
            int newVersion = current != null ? current.getVersion() + 1 : 2;
            String oldIndexName = current != null ? current.getIndexName() : (alias + "_v1");
            String newIndexName = alias + "_v" + newVersion;

            esClient.indices().create(c -> c
                    .index(newIndexName)
                    .settings(searchIndexSettings.buildSettings()));
            // Map before any document is written, so every field gets its declared type.
            mapNewIndex(alias, newIndexName);
            pendingIndices.put(alias, newIndexName);
            log.info("[INDEX VERSION] Rollover of '{}' started: {} → {}", alias, oldIndexName, newIndexName);
            return new Rollover(alias, oldIndexName, newIndexName, newVersion);
        } catch (Exception e) {
            throw new RuntimeException("Could not create the next index for alias '" + alias + "'", e);
        }
    }

    /**
     * Thrown by {@link #completeRollover} once the alias may already serve the new index. The new
     * index must then be kept: deleting it would leave the alias without a target and take search
     * down. Every other exception from {@code completeRollover} leaves the old index serving, so the
     * caller can safely {@link #abandonRollover abandon} the rollover.
     */
    public static class AliasSwappedException extends RuntimeException {
        public AliasSwappedException(String message, Throwable cause) {
            super(message, cause);
        }
    }

    /**
     * Step 2: atomically points the alias at the rebuilt index, records the new version, then drops
     * the old index. If the version cannot be recorded, the alias is pointed back at the old index;
     * if that also fails, {@link AliasSwappedException} reports that the new index is live.
     *
     * <p>Deliberately not {@code @Transactional}: the version row must be committed (or known to
     * have failed) before the old index is deleted.
     */
    public void completeRollover(Rollover rollover) {
        String alias = rollover.alias();
        try {
            esClient.indices().refresh(r -> r.index(rollover.newIndex()));
        } catch (Exception e) {
            throw new RuntimeException("Could not refresh '" + rollover.newIndex() + "' before the alias swap", e);
        }
        try {
            moveAlias(alias, rollover.oldIndex(), rollover.newIndex());
        } catch (Exception e) {
            // An error can still mean Elasticsearch applied the swap (e.g. a timeout after commit).
            if (!Boolean.FALSE.equals(aliasPointsTo(alias, rollover.newIndex()))) {
                pendingIndices.remove(alias, rollover.newIndex());
                throw new AliasSwappedException("Alias swap for '" + alias + "' may have been applied; keeping "
                        + rollover.newIndex() + " and " + rollover.oldIndex(), e);
            }
            throw new RuntimeException("Alias swap failed for '" + alias + "'", e);
        }
        pendingIndices.remove(alias, rollover.newIndex());
        try {
            saveVersion(alias, rollover.newVersion(), rollover.newIndex());
        } catch (Exception e) {
            try {
                moveAlias(alias, rollover.newIndex(), rollover.oldIndex());
            } catch (Exception restore) {
                e.addSuppressed(restore);
                log.error("[INDEX VERSION] '{}' now serves {} but its version could not be recorded; kept {}",
                        alias, rollover.newIndex(), rollover.oldIndex());
                throw new AliasSwappedException("Alias '" + alias + "' serves " + rollover.newIndex()
                        + " but the version row could not be saved", e);
            }
            throw new RuntimeException("Could not record version " + rollover.newVersion() + " of '" + alias
                    + "'; alias restored to " + rollover.oldIndex(), e);
        }
        try {
            esClient.indices().delete(d -> d.index(rollover.oldIndex()));
        } catch (Exception e) {
            // The alias already serves the new index; a leftover old index is only wasted space.
            log.warn("[INDEX VERSION] Could not delete old index '{}': {}", rollover.oldIndex(), e.getMessage());
        }
        log.info("[INDEX VERSION] Rollover complete for '{}' — now on {}", alias, rollover.newIndex());
    }

    private void moveAlias(String alias, String from, String to) throws java.io.IOException {
        esClient.indices().updateAliases(UpdateAliasesRequest.of(u -> u
                .actions(a -> a.remove(rem -> rem.index(from).alias(alias)))
                .actions(a -> a.add(add -> add.index(to).alias(alias)))));
    }

    /** Whether {@code alias} currently points at {@code index}; {@code null} when that can't be determined. */
    Boolean aliasPointsTo(String alias, String index) {
        try {
            return esClient.indices().getAlias(g -> g.name(alias)).result().containsKey(index);
        } catch (Exception e) {
            log.warn("[INDEX VERSION] Could not read alias '{}': {}", alias, e.getMessage());
            return null;
        }
    }

    /** Failure path: stops mirroring and deletes the half-built index. The alias is untouched. */
    public void abandonRollover(Rollover rollover) {
        pendingIndices.remove(rollover.alias(), rollover.newIndex());
        try {
            esClient.indices().delete(d -> d.index(rollover.newIndex()));
        } catch (Exception e) {
            log.warn("[INDEX VERSION] Could not delete abandoned index '{}': {}", rollover.newIndex(), e.getMessage());
        }
        log.warn("[INDEX VERSION] Rollover of '{}' abandoned; still serving {}", rollover.alias(), rollover.oldIndex());
    }

    /** Writes documents straight into a physical index (used to rebuild a pending index). */
    public void writeTo(String indexName, List<?> documents) {
        if (!documents.isEmpty()) {
            elasticsearchOperations.save(documents, IndexCoordinates.of(indexName));
        }
    }

    /**
     * Mirrors an incremental write into the alias's pending index, if a rollover is building one,
     * so changes made during the rebuild are not lost when the alias swaps. Best effort: the
     * post-swap outbox replay re-syncs anything a failed mirror missed.
     */
    public void mirrorSave(String alias, List<?> documents) {
        String pending = pendingIndices.get(alias);
        if (pending == null || documents.isEmpty()) return;
        try {
            elasticsearchOperations.save(documents, IndexCoordinates.of(pending));
        } catch (Exception e) {
            log.warn("[INDEX VERSION] Mirror write to '{}' failed (replay will repair): {}", pending, e.getMessage());
        }
    }

    /** Delete counterpart of {@link #mirrorSave}. */
    public void mirrorDelete(String alias, Collection<UUID> ids) {
        String pending = pendingIndices.get(alias);
        if (pending == null || ids.isEmpty()) return;
        try {
            for (UUID id : ids) {
                elasticsearchOperations.delete(id.toString(), IndexCoordinates.of(pending));
            }
        } catch (Exception e) {
            log.warn("[INDEX VERSION] Mirror delete in '{}' failed (replay will repair): {}", pending, e.getMessage());
        }
    }

    private void saveVersion(String alias, int version, String indexName) {
        IndexVersion v = versionRepository.findById(alias).orElse(new IndexVersion());
        v.setAlias(alias);
        v.setVersion(version);
        v.setIndexName(indexName);
        v.setUpdatedAt(Instant.now());
        versionRepository.save(v);
    }
}
