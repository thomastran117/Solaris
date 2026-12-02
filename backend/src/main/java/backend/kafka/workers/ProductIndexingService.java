package backend.kafka.workers;

import backend.configurations.environment.EnvironmentSetting;
import backend.documents.BundleDocument;
import backend.documents.ProductDocument;
import backend.models.core.IndexingFailure;
import backend.models.core.MarketplaceVendor;
import backend.models.core.Product;
import backend.models.core.ProductBundle;
import backend.models.core.ProductVariant;
import backend.models.core.PromotionRule;
import backend.models.enums.PromotionRuleType;
import backend.models.enums.VendorStatus;
import backend.repositories.BundleRepository;
import backend.repositories.CollectionProductRepository;
import backend.repositories.IndexingFailureRepository;
import backend.repositories.MarketplaceVendorRepository;
import backend.repositories.ProductRepository;
import backend.repositories.PromotionRuleRepository;
import backend.repositories.search.BundleSearchRepository;
import backend.repositories.search.ProductSearchRepository;
import backend.services.pricing.config.FixedOffConfig;
import backend.services.pricing.config.PercentageOffConfig;
import backend.services.pricing.config.PromotionConfigValidator;
import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BiFunction;
import java.util.function.Consumer;

/**
 * Builds and writes the Elasticsearch product/bundle projection.
 *
 * <p>Two entry points:
 * <ul>
 *   <li><b>Synchronous</b> ({@link #syncProducts}, {@link #deleteProducts}, …) — used by the Kafka
 *       indexing consumer and the retry scheduler. They re-read PostgreSQL, write to Elasticsearch
 *       and <em>throw</em> on failure, so the caller (Kafka error handler / retry bookkeeping)
 *       decides what happens next. Ids that no longer exist in PostgreSQL are removed from the
 *       index, which makes every call idempotent and order-independent.</li>
 *   <li><b>Bulk</b> ({@link #reindexAll}, {@link #reindexCompany}, startup backfill) — pages ids
 *       into a bounded queue drained by worker threads. Enqueueing blocks when the queue is full
 *       (back-pressure) and a task that still cannot be queued, or whose write fails, is recorded
 *       in {@code indexing_failures} for the retry scheduler — never silently dropped.</li>
 * </ul>
 */
@Component
public class ProductIndexingService implements ApplicationRunner {

    private static final Logger log = LoggerFactory.getLogger(ProductIndexingService.class);

    /** Smallest UUID — the keyset cursor's starting point. */
    private static final UUID FIRST_ID = new UUID(0L, 0L);
    private static final int ID_PAGE_SIZE = 500;
    public static final String PRODUCTS_ALIAS = "products";
    public static final String BUNDLES_ALIAS = "bundles";
    /** How long a bulk enqueue waits for queue space before recording the task as a failure. */
    static final long ENQUEUE_TIMEOUT_SECONDS = 30;

    private final ProductSearchRepository productSearchRepository;
    private final BundleSearchRepository bundleSearchRepository;
    private final ProductRepository productRepository;
    private final BundleRepository bundleRepository;
    private final PromotionRuleRepository promotionRuleRepository;
    private final CollectionProductRepository collectionProductRepository;
    private final MarketplaceVendorRepository marketplaceVendorRepository;
    private final PromotionConfigValidator configValidator;
    private final IndexingFailureRepository failureRepository;
    private final IndexVersionManager indexVersionManager;
    private final EnvironmentSetting env;
    private final TransactionTemplate readOnlyTx;

    private volatile LinkedBlockingQueue<IndexingTask> taskQueue;
    private volatile ExecutorService workerPool;

    public ProductIndexingService(
            ProductSearchRepository productSearchRepository,
            BundleSearchRepository bundleSearchRepository,
            ProductRepository productRepository,
            BundleRepository bundleRepository,
            PromotionRuleRepository promotionRuleRepository,
            CollectionProductRepository collectionProductRepository,
            MarketplaceVendorRepository marketplaceVendorRepository,
            PromotionConfigValidator configValidator,
            IndexingFailureRepository failureRepository,
            IndexVersionManager indexVersionManager,
            EnvironmentSetting env,
            PlatformTransactionManager transactionManager) {
        this.productSearchRepository = productSearchRepository;
        this.bundleSearchRepository = bundleSearchRepository;
        this.productRepository = productRepository;
        this.bundleRepository = bundleRepository;
        this.promotionRuleRepository = promotionRuleRepository;
        this.collectionProductRepository = collectionProductRepository;
        this.marketplaceVendorRepository = marketplaceVendorRepository;
        this.configValidator = configValidator;
        this.failureRepository = failureRepository;
        this.indexVersionManager = indexVersionManager;
        this.env = env;
        this.readOnlyTx = new TransactionTemplate(transactionManager);
        this.readOnlyTx.setReadOnly(true);
    }

    @PostConstruct
    void startWorkers() {
        EnvironmentSetting.Elasticsearch.Indexing cfg = env.getElasticsearch().getIndexing();
        taskQueue = new LinkedBlockingQueue<>(cfg.getQueueCapacity());
        AtomicInteger idx = new AtomicInteger(0);
        workerPool = Executors.newFixedThreadPool(cfg.getWorkerCount(), r -> {
            Thread t = new Thread(r, "search-worker-" + idx.getAndIncrement());
            t.setDaemon(true);
            return t;
        });
        for (int i = 0; i < cfg.getWorkerCount(); i++) {
            workerPool.submit(this::workerLoop);
        }
        log.info("[SEARCH INDEX] Started {} worker(s), queue={}, batch={}",
                cfg.getWorkerCount(), cfg.getQueueCapacity(), cfg.getBatchSize());
    }

    @PreDestroy
    void shutdown() {
        log.info("[SEARCH INDEX] Shutting down — pending tasks: {}", taskQueue.size());
        workerPool.shutdownNow();
        try {
            if (!workerPool.awaitTermination(5, TimeUnit.SECONDS)) {
                log.warn("[SEARCH INDEX] Workers did not terminate within 5s");
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    // -------------------------------------------------------------------------
    // Synchronous API — Kafka consumer and retry scheduler. Throws on failure.
    // -------------------------------------------------------------------------

    /**
     * Rebuilds the documents for {@code productIds} from PostgreSQL and writes them; ids with no
     * product row are deleted from the index instead.
     */
    public void syncProducts(Collection<UUID> productIds) {
        Set<UUID> ids = new LinkedHashSet<>(productIds);
        if (ids.isEmpty()) return;
        List<ProductDocument> docs = buildProductDocuments(ids);
        Set<UUID> missing = new LinkedHashSet<>(ids);
        docs.forEach(d -> missing.remove(d.getId()));
        if (!docs.isEmpty()) {
            productSearchRepository.saveAll(docs);
            indexVersionManager.mirrorSave(PRODUCTS_ALIAS, docs);
        }
        if (!missing.isEmpty()) {
            productSearchRepository.deleteAllById(missing);
            indexVersionManager.mirrorDelete(PRODUCTS_ALIAS, missing);
        }
    }

    public void deleteProducts(Collection<UUID> productIds) {
        if (productIds.isEmpty()) return;
        Set<UUID> ids = new LinkedHashSet<>(productIds);
        productSearchRepository.deleteAllById(ids);
        indexVersionManager.mirrorDelete(PRODUCTS_ALIAS, ids);
    }

    /** Builds the documents of the given products from PostgreSQL (missing ids are skipped). */
    public List<ProductDocument> buildProductDocuments(Collection<UUID> productIds) {
        if (productIds.isEmpty()) return List.of();
        List<ProductDocument> docs = readOnlyTx.execute(status ->
                productRepository.findAllByIdInWithCompany(productIds).stream()
                        .map(p -> toProductDocument(p, p.getCompany().getId()))
                        .toList());
        return docs != null ? docs : List.of();
    }

    /** Builds the documents of the given bundles from PostgreSQL (missing ids are skipped). */
    public List<BundleDocument> buildBundleDocuments(Collection<UUID> bundleIds) {
        if (bundleIds.isEmpty()) return List.of();
        List<BundleDocument> docs = readOnlyTx.execute(status ->
                bundleRepository.findAllById(bundleIds).stream().map(this::toBundleDocument).toList());
        return docs != null ? docs : List.of();
    }

    /** Walks every product id in pages of {@link #ID_PAGE_SIZE}. */
    public void forEachProductIdPage(Consumer<List<UUID>> pageConsumer) {
        forEachIdPage(productRepository::findIdsAfter, pageConsumer);
    }

    /** Walks every bundle id in pages of {@link #ID_PAGE_SIZE}. */
    public void forEachBundleIdPage(Consumer<List<UUID>> pageConsumer) {
        forEachIdPage(bundleRepository::findIdsAfter, pageConsumer);
    }

    /** Bundle counterpart of {@link #syncProducts}. */
    public void syncBundles(Collection<UUID> bundleIds) {
        Set<UUID> ids = new LinkedHashSet<>(bundleIds);
        if (ids.isEmpty()) return;
        List<BundleDocument> docs = buildBundleDocuments(ids);
        Set<UUID> missing = new LinkedHashSet<>(ids);
        docs.forEach(d -> missing.remove(d.getId()));
        if (!docs.isEmpty()) {
            bundleSearchRepository.saveAll(docs);
            indexVersionManager.mirrorSave(BUNDLES_ALIAS, docs);
        }
        if (!missing.isEmpty()) {
            bundleSearchRepository.deleteAllById(missing);
            indexVersionManager.mirrorDelete(BUNDLES_ALIAS, missing);
        }
    }

    public void deleteBundles(Collection<UUID> bundleIds) {
        if (bundleIds.isEmpty()) return;
        Set<UUID> ids = new LinkedHashSet<>(bundleIds);
        bundleSearchRepository.deleteAllById(ids);
        indexVersionManager.mirrorDelete(BUNDLES_ALIAS, ids);
    }

    // -------------------------------------------------------------------------
    // Bulk reindex — pages ids into the worker queue
    // -------------------------------------------------------------------------

    /**
     * Re-indexes every product and bundle of one company, and removes the company's orphaned
     * product documents (indexed, but the row no longer exists). Orphans are re-submitted as
     * IndexProduct tasks: the state-based sync deletes a document whose row is gone.
     */
    public void reindexCompany(UUID companyId) {
        Set<UUID> queued = new java.util.HashSet<>();
        int products = enqueueAll((after, page) -> productRepository.findIdsByCompanyAfter(companyId, after, page),
                id -> { queued.add(id); submit(new IndexingTask.IndexProduct(id)); });
        int orphans = 0;
        try (java.util.stream.Stream<ProductDocument> indexed = productSearchRepository.streamByCompanyId(companyId)) {
            for (UUID id : (Iterable<UUID>) indexed.map(ProductDocument::getId)::iterator) {
                if (queued.add(id)) {
                    submit(new IndexingTask.IndexProduct(id));
                    orphans++;
                }
            }
        } catch (Exception e) {
            log.warn("[SEARCH INDEX] Orphan scan for company {} skipped: {}", companyId, e.getMessage());
        }
        int bundles = enqueueAll((after, page) -> bundleRepository.findIdsByCompanyAfter(companyId, after, page),
                id -> submit(new IndexingTask.IndexBundle(id)));
        log.info("[SEARCH INDEX] Reindex queued for company {}: {} product(s), {} orphan(s), {} bundle(s)",
                companyId, products, orphans, bundles);
    }

    public void reindexAll() {
        int products = enqueueAllProducts();
        int bundles = enqueueAllBundles();
        log.info("[SEARCH INDEX] Global reindex queued: {} product(s), {} bundle(s)", products, bundles);
    }

    private int enqueueAllProducts() {
        return enqueueAll(productRepository::findIdsAfter, id -> submit(new IndexingTask.IndexProduct(id)));
    }

    private int enqueueAllBundles() {
        return enqueueAll(bundleRepository::findIdsAfter, id -> submit(new IndexingTask.IndexBundle(id)));
    }

    /** Walks an id keyset in pages of {@link #ID_PAGE_SIZE}, handing each id to {@code sink}. */
    private int enqueueAll(BiFunction<UUID, PageRequest, List<UUID>> pageFetcher, Consumer<UUID> sink) {
        int[] total = {0};
        forEachIdPage(pageFetcher, page -> {
            page.forEach(sink);
            total[0] += page.size();
        });
        return total[0];
    }

    private void forEachIdPage(BiFunction<UUID, PageRequest, List<UUID>> pageFetcher, Consumer<List<UUID>> pageConsumer) {
        UUID after = FIRST_ID;
        while (true) {
            List<UUID> page = pageFetcher.apply(after, PageRequest.ofSize(ID_PAGE_SIZE));
            if (page == null || page.isEmpty()) return;
            pageConsumer.accept(page);
            if (page.size() < ID_PAGE_SIZE) return;
            after = page.get(page.size() - 1);
        }
    }

    /**
     * Blocks for up to {@link #ENQUEUE_TIMEOUT_SECONDS} while the queue is full (back-pressure on
     * the bulk caller); if space still doesn't free up the task is recorded for the retry
     * scheduler rather than dropped.
     */
    void submit(IndexingTask task) {
        try {
            if (taskQueue.offer(task, ENQUEUE_TIMEOUT_SECONDS, TimeUnit.SECONDS)) return;
            log.warn("[SEARCH INDEX] Queue still full after {}s — recording {} for retry", ENQUEUE_TIMEOUT_SECONDS, task);
            recordFailures(List.of(task), "indexing queue full");
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            recordFailures(List.of(task), "interrupted while enqueueing");
        }
    }

    // -------------------------------------------------------------------------
    // Startup backfill — non-blocking for an empty index
    // -------------------------------------------------------------------------

    @Override
    public void run(ApplicationArguments args) {
        indexVersionManager.ensureIndexExists("products");
        indexVersionManager.ensureIndexExists("bundles");
        // Bring an index that predates new document fields (e.g. createdAt, stock, name.sort,
        // inStock, vendorActive) up to the current mapping before any document is written to it.
        indexVersionManager.applyCurrentMapping("products");
        indexVersionManager.applyCurrentMapping("bundles");

        try {
            if (productSearchRepository.count() == 0) {
                log.info("[SEARCH INDEX] Queued {} existing product(s) for initial indexing", enqueueAllProducts());
            }
        } catch (Exception e) {
            log.warn("[SEARCH INDEX] Product startup reindex skipped: {}", e.getMessage());
        }

        try {
            if (bundleSearchRepository.count() == 0) {
                log.info("[SEARCH INDEX] Queued {} existing bundle(s) for initial indexing", enqueueAllBundles());
            }
        } catch (Exception e) {
            log.warn("[SEARCH INDEX] Bundle startup reindex skipped: {}", e.getMessage());
        }
    }

    // -------------------------------------------------------------------------
    // Worker internals
    // -------------------------------------------------------------------------

    private void workerLoop() {
        int batchSize = env.getElasticsearch().getIndexing().getBatchSize();
        while (!Thread.currentThread().isInterrupted()) {
            try {
                IndexingTask first = taskQueue.poll(200, TimeUnit.MILLISECONDS);
                if (first == null) continue;
                List<IndexingTask> batch = new ArrayList<>(batchSize);
                batch.add(first);
                taskQueue.drainTo(batch, batchSize - 1);
                processBatch(batch);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            } catch (Exception e) {
                log.warn("[SEARCH INDEX] Worker error: {}", e.getMessage());
            }
        }
        // Whatever is still queued at shutdown is recorded for the retry scheduler, not written:
        // the database may already be closing, and the record survives a restart.
        List<IndexingTask> remaining = new ArrayList<>();
        taskQueue.drainTo(remaining);
        if (!remaining.isEmpty()) {
            recordFailures(remaining, "application shutdown before indexing");
        }
    }

    void processBatch(List<IndexingTask> batch) {
        runRecordingFailures(batch, IndexingTask.IndexProduct.class, this::syncProducts);
        runRecordingFailures(batch, IndexingTask.RemoveProduct.class, this::deleteProducts);
        runRecordingFailures(batch, IndexingTask.IndexBundle.class, this::syncBundles);
        runRecordingFailures(batch, IndexingTask.RemoveBundle.class, this::deleteBundles);
    }

    /**
     * Like {@link #syncProducts} but never throws: on failure the ids become {@code indexing_failures}
     * rows that {@link backend.services.impl.IndexingRetryScheduler} retries. Used by the post-swap
     * replay, whose outbox rows were already published and so would otherwise never be re-sent.
     *
     * @return how many ids were deferred to the retry scheduler (0 on success)
     */
    public int syncProductsOrDefer(Collection<UUID> productIds) {
        return runOrDefer(productIds, IndexingTask.IndexProduct::new, this::syncProducts);
    }

    /** Bundle counterpart of {@link #syncProductsOrDefer}. */
    public int syncBundlesOrDefer(Collection<UUID> bundleIds) {
        return runOrDefer(bundleIds, IndexingTask.IndexBundle::new, this::syncBundles);
    }

    private int runOrDefer(Collection<UUID> ids, java.util.function.Function<UUID, IndexingTask> toTask,
                           Consumer<Collection<UUID>> action) {
        if (ids.isEmpty()) return 0;
        try {
            action.accept(ids);
            return 0;
        } catch (Exception e) {
            log.warn("[SEARCH INDEX] Sync of {} id(s) failed, deferring to retry: {}", ids.size(), e.getMessage());
            recordFailures(ids.stream().map(toTask).toList(), e.getMessage());
            return ids.size();
        }
    }

    private void runRecordingFailures(List<IndexingTask> batch, Class<? extends IndexingTask> type,
                                      Consumer<Collection<UUID>> action) {
        List<IndexingTask> tasks = batch.stream().filter(type::isInstance).toList();
        if (tasks.isEmpty()) return;
        try {
            action.accept(tasks.stream().map(IndexingTask::id).toList());
        } catch (Exception e) {
            log.warn("[SEARCH INDEX] {} batch of {} failed: {}", type.getSimpleName(), tasks.size(), e.getMessage());
            recordFailures(tasks, e.getMessage());
        }
    }

    /** Persists {@code indexing_failures} rows so the retry scheduler picks the tasks up. Never throws. */
    void recordFailures(List<IndexingTask> tasks, String errorMessage) {
        try {
            for (IndexingTask task : tasks) {
                IndexingFailure f = new IndexingFailure();
                f.setDocumentType(task instanceof IndexingTask.IndexBundle || task instanceof IndexingTask.RemoveBundle
                        ? "BUNDLE" : "PRODUCT");
                f.setOperation(task instanceof IndexingTask.RemoveProduct || task instanceof IndexingTask.RemoveBundle
                        ? "REMOVE" : "INDEX");
                f.setDocumentId(task.id());
                f.setErrorMessage(truncate(errorMessage, 500));
                failureRepository.save(f);
            }
        } catch (Exception ex) {
            log.error("[SEARCH INDEX] Failed to persist indexing failure record(s): {}", ex.getMessage());
        }
    }

    private static String truncate(String s, int max) {
        return s != null && s.length() > max ? s.substring(0, max) : s;
    }

    // -------------------------------------------------------------------------
    // Document builders — must run inside a (read-only) transaction so lazy
    // associations (variants, attributes, company) resolve.
    // -------------------------------------------------------------------------

    ProductDocument toProductDocument(Product p, UUID companyId) {
        Instant now = Instant.now();
        List<PromotionRule> rules = promotionRuleRepository.findActiveRulesForProduct(companyId, p.getId(), now);

        List<String> discountCategories = rules.stream()
                .map(PromotionRule::getDescription)
                .filter(Objects::nonNull)
                .map(String::toLowerCase)
                .distinct()
                .toList();

        BigDecimal bestSaving = rules.stream()
                .map(r -> computeSaving(r, p.getPrice()))
                .max(BigDecimal::compareTo)
                .orElse(BigDecimal.ZERO);

        boolean hasActiveDiscount = bestSaving.compareTo(BigDecimal.ZERO) > 0;
        BigDecimal discountedPrice = hasActiveDiscount ? p.getPrice().subtract(bestSaving) : null;

        String vendorName = null;
        try { vendorName = p.getCompany().getName(); } catch (Exception ignored) {}

        // Resolve the MarketplaceVendor for marketplace products: its id is what the public catalog
        // API exposes and filters on (NOT the owning company id), and its status decides whether
        // the listing is visible. No vendor row = first-party listing, always active.
        UUID marketplaceVendorId = null;
        boolean vendorActive = true;
        if (p.getMarketplaceId() != null) {
            try {
                Optional<MarketplaceVendor> vendor = marketplaceVendorRepository
                        .findByMarketplaceIdAndVendorCompanyId(p.getMarketplaceId(), companyId);
                if (vendor.isPresent()) {
                    marketplaceVendorId = vendor.get().getId();
                    vendorActive = vendor.get().getStatus() == VendorStatus.APPROVED;
                }
            } catch (Exception e) {
                log.warn("[SEARCH INDEX] Failed to resolve marketplace vendor for product {}: {}", p.getId(), e.getMessage());
            }
        }

        String nameCompletion = p.getName() != null
                ? p.getName() + (p.getBrand() != null ? " " + p.getBrand() : "")
                : null;

        // Active collection ids. Empty when the product isn't a member of any collection; null when
        // the lookup fails (don't propagate — the document is still worth writing).
        List<UUID> collectionIds = null;
        try {
            collectionIds = collectionProductRepository.findProductCollectionPairs(List.of(p.getId()))
                    .stream()
                    .map(row -> (UUID) row[1])
                    .distinct()
                    .toList();
            if (collectionIds.isEmpty()) collectionIds = null;
        } catch (Exception e) {
            log.warn("[SEARCH INDEX] Failed to load collection memberships for product {}: {}",
                    p.getId(), e.getMessage());
        }

        // Pin: only carry forward when still in window. ES will treat the absent date as "no pin".
        // pinnedRank is dropped alongside the date so that "sort by pinnedRank asc, missing last"
        // correctly buckets expired pins with the rest of the catalog.
        Instant pinnedUntil = p.getPinnedUntil();
        Integer pinnedRank = p.getPinnedRank();
        if (pinnedUntil == null || !pinnedUntil.isAfter(now)) {
            pinnedUntil = null;
            pinnedRank = null;
        }

        String attributeText = null;
        try {
            if (p.getAttributes() != null && !p.getAttributes().isEmpty()) {
                attributeText = p.getAttributes().stream()
                        .filter(a -> a.getName() != null && a.getValue() != null)
                        .map(a -> a.getName() + ":" + a.getValue())
                        .collect(java.util.stream.Collectors.joining(" "));
            }
        } catch (Exception e) {
            log.warn("[SEARCH INDEX] Failed to load attributes for product {}: {}", p.getId(), e.getMessage());
        }

        return new ProductDocument(
                p.getId(),
                companyId,
                p.getMarketplaceId(),
                marketplaceVendorId,   // vendorId = MarketplaceVendor.id (matches catalog API/DTO)
                companyId,             // vendorCompanyId = owning company id
                vendorName,
                p.isMarketplaceListed(),
                p.getName(),
                p.getDescription(),
                p.getSku(),
                p.getCategory(),
                p.getBrand(),
                p.getTags(),
                nameCompletion,
                p.getStatus() != null ? p.getStatus().name() : null,
                p.getScheduledPublishAt(),
                p.getPublishedAt(),
                p.isFeatured(),
                p.isListed(),
                p.getThumbnailUrl(),
                p.getPrice(),
                discountCategories.isEmpty() ? null : discountCategories,
                hasActiveDiscount,
                discountedPrice,
                p.getBoostWeight(),
                pinnedUntil,
                pinnedRank,
                collectionIds,
                attributeText,
                p.getCreatedAt(),
                p.getStock(),
                isInStock(p),
                vendorActive
        );
    }

    /**
     * Whether the product can be bought right now. Mirrors the checks at order creation: the
     * product must be purchasable; with variants, at least one purchasable variant must be
     * available; without, the product's own stock decides. Null stock means "not tracked".
     */
    static boolean isInStock(Product p) {
        if (!p.isPurchasable()) return false;
        List<ProductVariant> variants = p.getVariants();
        if (variants != null && !variants.isEmpty()) {
            return variants.stream().anyMatch(v ->
                    v.isPurchasable() && isAvailable(v.getStock(), v.isBackorderEnabled()));
        }
        return isAvailable(p.getStock(), p.isBackorderEnabled());
    }

    private static boolean isAvailable(Integer stock, boolean backorderEnabled) {
        return stock == null || stock > 0 || backorderEnabled;
    }

    /**
     * Quick per-unit saving for indexing. Only PERCENTAGE_OFF and FIXED_OFF contribute —
     * BOGO/TIERED/FREE_SHIPPING depend on quantity or apply to shipping, so they don't
     * produce a stable per-unit discounted price for search results.
     */
    private BigDecimal computeSaving(PromotionRule rule, BigDecimal price) {
        if (rule.getRuleType() == PromotionRuleType.PERCENTAGE_OFF) {
            PercentageOffConfig cfg = (PercentageOffConfig)
                    configValidator.parseStored(rule.getRuleType(), rule.getConfigJson());
            BigDecimal saving = price.multiply(cfg.percent())
                    .divide(new BigDecimal("100"), 2, RoundingMode.HALF_UP);
            if (cfg.maxDiscount() != null) {
                saving = saving.min(cfg.maxDiscount());
            }
            return saving.min(price);
        }
        if (rule.getRuleType() == PromotionRuleType.FIXED_OFF) {
            FixedOffConfig cfg = (FixedOffConfig)
                    configValidator.parseStored(rule.getRuleType(), rule.getConfigJson());
            return cfg.amount().min(price);
        }
        return BigDecimal.ZERO;
    }

    BundleDocument toBundleDocument(ProductBundle b) {
        return new BundleDocument(
                b.getId(),
                b.getCompany().getId(),
                b.getName(),
                b.getDescription(),
                b.getStatus() != null ? b.getStatus().name() : null,
                b.isListed(),
                b.getPrice()
        );
    }
}
