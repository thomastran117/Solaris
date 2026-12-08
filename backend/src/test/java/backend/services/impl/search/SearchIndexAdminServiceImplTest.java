package backend.services.impl.search;

import backend.dtos.responses.general.PagedResponse;
import backend.dtos.responses.search.IndexingFailureResponse;
import backend.exceptions.http.ResourceNotFoundException;
import backend.models.core.IndexingFailure;
import backend.models.enums.IndexingFailureStatus;
import backend.repositories.IndexingFailureRepository;
import backend.services.impl.IndexingRetryScheduler;
import backend.testutil.TestIds;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class SearchIndexAdminServiceImplTest {

    private static final UUID FAILURE_ID = TestIds.uuid(1);

    private IndexingFailureRepository repository;
    private IndexingRetryScheduler scheduler;
    private SearchIndexAdminServiceImpl service;

    @BeforeEach
    void setUp() {
        repository = mock(IndexingFailureRepository.class);
        scheduler = mock(IndexingRetryScheduler.class);
        service = new SearchIndexAdminServiceImpl(repository, scheduler);
    }

    @Test
    void listFailures_withStatus_filtersAndSortsNewestFirst() {
        IndexingFailure f = failure();
        when(repository.findAllByStatus(eq(IndexingFailureStatus.EXHAUSTED), any(Pageable.class)))
                .thenReturn(new PageImpl<>(List.of(f)));

        PagedResponse<IndexingFailureResponse> page = service.listFailures(IndexingFailureStatus.EXHAUSTED, 0, 20);

        assertThat(page.getItems()).extracting(IndexingFailureResponse::id).containsExactly(FAILURE_ID);
        ArgumentCaptor<Pageable> pageable = ArgumentCaptor.forClass(Pageable.class);
        verify(repository).findAllByStatus(eq(IndexingFailureStatus.EXHAUSTED), pageable.capture());
        assertThat(pageable.getValue().getSort().getOrderFor("createdAt").getDirection()).isEqualTo(Sort.Direction.DESC);
    }

    @Test
    void listFailures_withoutStatus_listsAll() {
        when(repository.findAll(any(Pageable.class))).thenReturn(new PageImpl<>(List.of()));

        assertThat(service.listFailures(null, 0, 20).getItems()).isEmpty();
    }

    @Test
    void retryFailure_delegatesToScheduler() {
        IndexingFailure f = failure();
        when(repository.findById(FAILURE_ID)).thenReturn(Optional.of(f));
        when(scheduler.redrive(f)).thenReturn(true);

        assertThat(service.retryFailure(FAILURE_ID).resolved()).isTrue();
    }

    @Test
    void retryFailure_unknownId_throwsNotFound() {
        when(repository.findById(FAILURE_ID)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.retryFailure(FAILURE_ID)).isInstanceOf(ResourceNotFoundException.class);
    }

    private IndexingFailure failure() {
        IndexingFailure f = new IndexingFailure();
        f.setId(FAILURE_ID);
        f.setDocumentType("PRODUCT");
        f.setDocumentId(TestIds.uuid(2));
        f.setOperation("INDEX");
        f.setStatus(IndexingFailureStatus.EXHAUSTED);
        return f;
    }
}
