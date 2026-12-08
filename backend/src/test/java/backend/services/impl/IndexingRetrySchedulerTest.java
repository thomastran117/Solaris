package backend.services.impl;

import backend.kafka.workers.ProductIndexingService;
import backend.kafka.workers.ReviewIndexingService;
import backend.models.core.IndexingFailure;
import backend.models.core.ProductReview;
import backend.models.enums.IndexingFailureStatus;
import backend.repositories.IndexingFailureRepository;
import backend.repositories.ProductReviewRepository;
import backend.repositories.ReviewMediaRepository;
import backend.testutil.TestIds;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class IndexingRetrySchedulerTest {

    private static final UUID DOC_ID     = TestIds.uuid(1);
    private static final UUID COMPANY_ID = TestIds.uuid(2);

    private IndexingFailureRepository failureRepository;
    private ProductReviewRepository   reviewRepository;
    private ReviewMediaRepository     mediaRepository;
    private ProductIndexingService    productIndexingService;
    private ReviewIndexingService     reviewIndexingService;

    private IndexingRetryScheduler scheduler;

    @BeforeEach
    void setUp() {
        failureRepository      = mock(IndexingFailureRepository.class);
        reviewRepository       = mock(ProductReviewRepository.class);
        mediaRepository        = mock(ReviewMediaRepository.class);
        productIndexingService = mock(ProductIndexingService.class);
        reviewIndexingService  = mock(ReviewIndexingService.class);

        scheduler = new IndexingRetryScheduler(failureRepository, reviewRepository, mediaRepository,
                productIndexingService, reviewIndexingService);
    }

    // ─── retryFailedIndexing ──────────────────────────────────────────────────

    @Test
    void retryFailedIndexing_noPendingFailures_noIndexingCalls() {
        when(failureRepository.findAllByStatusAndAttemptsLessThan(any(), anyInt())).thenReturn(List.of());

        scheduler.retryFailedIndexing();

        verifyNoInteractions(productIndexingService);
    }

    @Test
    void productIndex_isSyncedFromTheDatabase_andRecordDeletedOnSuccess() {
        IndexingFailure f = failure("PRODUCT", "INDEX", 0);
        when(failureRepository.findAllByStatusAndAttemptsLessThan(any(), anyInt())).thenReturn(List.of(f));

        scheduler.retryFailedIndexing();

        // State-based: syncProducts indexes the row, or removes the document if the product is gone.
        verify(productIndexingService).syncProducts(List.of(DOC_ID));
        verify(failureRepository).delete(f);
    }

    @Test
    void productRemove_deletesDocument() {
        IndexingFailure f = failure("PRODUCT", "REMOVE", 0);
        when(failureRepository.findAllByStatusAndAttemptsLessThan(any(), anyInt())).thenReturn(List.of(f));

        scheduler.retryFailedIndexing();

        verify(productIndexingService).deleteProducts(List.of(DOC_ID));
        verify(failureRepository).delete(f);
    }

    @Test
    void productIndexFailure_isNotCountedAsSuccess() {
        IndexingFailure f = failure("PRODUCT", "INDEX", 1);
        when(failureRepository.findAllByStatusAndAttemptsLessThan(any(), anyInt())).thenReturn(List.of(f));
        doThrow(new RuntimeException("ES down")).when(productIndexingService).syncProducts(any());

        scheduler.retryFailedIndexing();

        verify(failureRepository, never()).delete(any());
        verify(failureRepository).save(f);
        assertEquals(2, f.getAttempts());
        assertEquals(IndexingFailureStatus.PENDING, f.getStatus());
    }

    @Test
    void failureOnLastAttempt_setsExhausted() {
        IndexingFailure f = failure("PRODUCT", "INDEX", 4); // becomes 5 = MAX_ATTEMPTS
        when(failureRepository.findAllByStatusAndAttemptsLessThan(any(), anyInt())).thenReturn(List.of(f));
        doThrow(new RuntimeException("ES down")).when(productIndexingService).syncProducts(any());

        scheduler.retryFailedIndexing();

        assertEquals(IndexingFailureStatus.EXHAUSTED, f.getStatus());
        verify(failureRepository).save(f);
    }

    @Test
    void bundleIndexAndRemove_useBundleMethods() {
        IndexingFailure index = failure("BUNDLE", "INDEX", 0);
        IndexingFailure remove = failure("BUNDLE", "REMOVE", 0);
        when(failureRepository.findAllByStatusAndAttemptsLessThan(any(), anyInt())).thenReturn(List.of(index, remove));

        scheduler.retryFailedIndexing();

        verify(productIndexingService).syncBundles(List.of(DOC_ID));
        verify(productIndexingService).deleteBundles(List.of(DOC_ID));
        verify(failureRepository).delete(index);
        verify(failureRepository).delete(remove);
    }

    @Test
    void reviewIndexThrows_savesWithIncrementedAttempts() {
        IndexingFailure f = failure("REVIEW", "INDEX", 1);
        when(failureRepository.findAllByStatusAndAttemptsLessThan(any(), anyInt())).thenReturn(List.of(f));
        ProductReview review = new ProductReview();
        review.setId(DOC_ID);
        when(reviewRepository.findById(DOC_ID)).thenReturn(Optional.of(review));
        doThrow(new RuntimeException("ES down")).when(reviewIndexingService).indexReview(any(), any(Boolean.class));

        scheduler.retryFailedIndexing();

        verify(failureRepository, never()).delete(any());
        assertEquals(2, f.getAttempts());
    }

    @Test
    void reviewIndexWithMedia_passesHasMediaTrue() {
        IndexingFailure f = failure("REVIEW", "INDEX", 0);
        when(failureRepository.findAllByStatusAndAttemptsLessThan(any(), anyInt())).thenReturn(List.of(f));
        ProductReview review = new ProductReview();
        review.setId(DOC_ID);
        when(reviewRepository.findById(DOC_ID)).thenReturn(Optional.of(review));
        when(mediaRepository.countByReviewId(DOC_ID)).thenReturn(2L);

        scheduler.retryFailedIndexing();

        verify(reviewIndexingService).indexReview(eq(review), eq(true));
        verify(failureRepository).delete(f);
    }

    @Test
    void reviewDelete_removesReview() {
        IndexingFailure f = failure("REVIEW", "DELETE", 0);
        when(failureRepository.findAllByStatusAndAttemptsLessThan(any(), anyInt())).thenReturn(List.of(f));

        scheduler.retryFailedIndexing();

        verify(reviewIndexingService).removeReview(DOC_ID);
        verify(failureRepository).delete(f);
    }

    @Test
    void unknownDocumentType_savesWithoutDeletion() {
        IndexingFailure f = failure("UNKNOWN", "INDEX", 0);
        when(failureRepository.findAllByStatusAndAttemptsLessThan(any(), anyInt())).thenReturn(List.of(f));

        scheduler.retryFailedIndexing();

        verify(failureRepository, never()).delete(any());
        verify(failureRepository).save(f);
    }

    // ─── redrive (admin) ──────────────────────────────────────────────────────

    @Test
    void redrive_success_deletesRecord() {
        IndexingFailure f = failure("PRODUCT", "INDEX", 5);
        f.setStatus(IndexingFailureStatus.EXHAUSTED);

        assertTrue(scheduler.redrive(f));

        verify(productIndexingService).syncProducts(List.of(DOC_ID));
        verify(failureRepository).delete(f);
    }

    @Test
    void redrive_failure_returnsToPendingWithFreshBudget() {
        IndexingFailure f = failure("PRODUCT", "INDEX", 5);
        f.setStatus(IndexingFailureStatus.EXHAUSTED);
        doThrow(new RuntimeException("ES down")).when(productIndexingService).syncProducts(any());

        assertFalse(scheduler.redrive(f));

        assertEquals(IndexingFailureStatus.PENDING, f.getStatus());
        assertEquals(1, f.getAttempts());
        verify(failureRepository).save(f);
        verify(failureRepository, never()).delete(any());
    }

    // ─── weeklyFullReindex / heartbeat ────────────────────────────────────────

    @Test
    void weeklyFullReindex_callsReindexAll() {
        scheduler.weeklyFullReindex();
        verify(productIndexingService).reindexAll();
    }

    @Test
    void surfaceExhaustedFailures_doesNotThrow() {
        when(failureRepository.countByStatus(IndexingFailureStatus.EXHAUSTED)).thenReturn(0L, 3L);
        scheduler.surfaceExhaustedFailures();
        scheduler.surfaceExhaustedFailures();
    }

    // ─── Helpers ──────────────────────────────────────────────────────────────

    private IndexingFailure failure(String documentType, String operation, int attempts) {
        IndexingFailure f = new IndexingFailure();
        f.setId(TestIds.uuid(99));
        f.setDocumentId(DOC_ID);
        f.setDocumentType(documentType);
        f.setOperation(operation);
        f.setAttempts(attempts);
        f.setCompanyId(COMPANY_ID);
        f.setStatus(IndexingFailureStatus.PENDING);
        return f;
    }
}
